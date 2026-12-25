package com.mihubx.app.data

import android.content.Context
import android.util.Log
import org.libtorrent4j.AddTorrentParams
import org.libtorrent4j.Priority
import org.libtorrent4j.SessionHandle
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.Sha1Hash
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentHandle
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLEncoder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.min

/**
 * On-device BitTorrent-to-HTTP bridge for Stremio-compatible infoHash streams.
 * The player consumes a loopback HTTP range stream while libtorrent fetches and verifies pieces
 * from peers. This is genuine P2P; it does not proxy traffic through a third-party server.
 */
internal object TorrentPlayback {
    private const val TAG = "MiHubXTorrent"
    private const val METADATA_TIMEOUT_MS = 20_000L
    private const val FIRST_PIECE_TIMEOUT_MS = 30_000L
    private const val PIECE_TIMEOUT_MS = 25_000L
    private const val READ_AHEAD_BYTES = 64L * 1024 * 1024
    private const val MAX_READ_AHEAD_PIECES = 96
    const val STARTUP_PREFETCH_BYTES = 2L * 1024 * 1024
    private val lock = Any()
    private val torrentAcquisitionLocks = mutableMapOf<String, Any>()
    private val requests = Executors.newCachedThreadPool { task ->
        Thread(task, "mihubx-torrent-http").apply { isDaemon = true }
    }
    @Volatile private var app: Context? = null
    @Volatile private var manager: SessionManager? = null
    @Volatile private var listener: ServerSocket? = null
    @Volatile private var active: ActiveTorrent? = null
    private val activeTorrents = linkedMapOf<String, ActiveTorrent>()
    @Volatile private var alive = false
    @Volatile private var prefetchCancelRequested = false
    @Volatile private var prefetchGeneration = 0L

    private data class ActiveTorrent(
        val hash: String,
        val handle: TorrentHandle,
        val fileIndex: Int,
        val file: File,
        val fileOffset: Long,
        val fileSize: Long,
        val pieceLength: Long,
        val token: String,
    )

    data class PeerProgress(val connectedPeers: Int, val elapsedMs: Long, val timeoutMs: Long, val phase: String)

    fun initialize(context: Context) { app = context.applicationContext }

    /** Reuses any buffered pieces, then exposes this torrent to Media3 through the local range server. */
    fun prepare(
        infoHash: String,
        sources: List<String>,
        fileIndexHint: Int?,
        preserveBackgroundPrefetch: Boolean = false,
        onPeerProgress: (PeerProgress) -> Unit = {},
    ): String {
        // Invalidate unrelated background workers before touching the playback selection.
        if (!preserveBackgroundPrefetch) cancelPrefetch()
        val torrent = acquireTorrent(infoHash, sources, fileIndexHint, onPeerProgress)
        synchronized(lock) {
            active?.takeIf { it.hash != torrent.hash }?.let { runCatching { it.handle.pause() } }
            active = torrent
            torrent.handle.resume()
        }
        val firstPiece = (torrent.fileOffset / torrent.pieceLength).toInt()
        awaitPieces(torrent, firstPiece, firstPiece, FIRST_PIECE_TIMEOUT_MS, onPeerProgress)
        check(torrent.file.isFile) { "The first torrent piece arrived, but the selected media file was not created." }
        return streamUrl(torrent)
    }

    /**
     * Keep a small sequential startup window for an item. The torrent handle is paused after
     * buffering so idle background work does not keep consuming bandwidth; the verified pieces
     * remain in the app cache and prepare() resumes the same handle when playback begins.
     */
    fun prefetchStartupBuffer(
        infoHash: String,
        sources: List<String>,
        fileIndexHint: Int?,
        startupBytes: Long = STARTUP_PREFETCH_BYTES,
        onPeerProgress: (PeerProgress) -> Unit = {},
        generation: Long? = null,
    ): Boolean {
        val expectedGeneration = generation ?: prefetchGeneration
        check(!isPrefetchCancelled(expectedGeneration)) { "Background startup buffering was cancelled." }
        val torrent = acquireTorrent(infoHash, sources, fileIndexHint, onPeerProgress, expectedGeneration)
        val start = (torrent.fileOffset / torrent.pieceLength).toInt()
        val bytes = startupBytes.coerceIn(1L, torrent.fileSize)
        val end = ((torrent.fileOffset + bytes - 1L) / torrent.pieceLength).toInt()
        if (active?.hash == torrent.hash) return (start..end).all(torrent.handle::havePiece)
        torrent.handle.resume()
        return try {
            awaitPieces(torrent, start, end, FIRST_PIECE_TIMEOUT_MS, onPeerProgress, expectedGeneration)
            check(torrent.file.isFile) { "The startup buffer arrived, but the media file was not created." }
            true
        } finally {
            if (active?.hash != torrent.hash) runCatching { torrent.handle.pause() }
        }
    }

    /** Ask the active buffer wait to return, then pause retained handles without deleting pieces. */
    fun beginPrefetchQueue(): Long = synchronized(lock) {
        prefetchCancelRequested = active != null
        ++prefetchGeneration
    }

    fun isPrefetchCancelled(generation: Long? = null): Boolean =
        prefetchCancelRequested || (generation != null && generation != prefetchGeneration)

    fun cancelPrefetch(expectedGeneration: Long? = null) = synchronized(lock) {
        if (expectedGeneration == null || expectedGeneration == prefetchGeneration) {
            prefetchCancelRequested = true
            ++prefetchGeneration
        }
    }

    fun pausePrefetched() = synchronized(lock) {
        activeTorrents.values.filter { it.hash != active?.hash }.forEach { torrent ->
            runCatching { torrent.handle.pause() }
        }
    }

    /** Remove old partial buffers, preserving anything currently being played. */
    fun retainPrefetchedHashes(hashes: Set<String>) = synchronized(lock) {
        val session = manager ?: return@synchronized
        val canonicalHashes = hashes.mapNotNull { raw ->
            normalizeInfoHash(raw)?.let { normalized ->
                runCatching { AddTorrentParams.parseMagnetUri(buildMagnet(normalized, emptyList())).infoHashes.best.toHex().lowercase(Locale.US) }.getOrNull()
            }
        }.toSet()
        activeTorrents.entries.toList().filter { (hash, torrent) -> hash !in canonicalHashes && hash != active?.hash }.forEach { (hash, torrent) ->
            runCatching { session.remove(torrent.handle, SessionHandle.DELETE_FILES) }
            activeTorrents.remove(hash)
        }
    }

    /** Release the current player selection while keeping buffered pieces for the next open. */
    fun stop() = synchronized(lock) {
        active?.let { runCatching { it.handle.pause() } }
        active = null
    }

    private fun acquireTorrent(
        infoHash: String,
        sources: List<String>,
        fileIndexHint: Int?,
        onPeerProgress: (PeerProgress) -> Unit,
        backgroundGeneration: Long? = null,
    ): ActiveTorrent {
        val rawHash = normalizeInfoHash(infoHash) ?: error("This torrent result has an invalid infoHash.")
        val ctx = app ?: error("Torrent engine is not initialized.")
        val magnet = buildMagnet(rawHash, sources)
        val wantedHash = AddTorrentParams.parseMagnetUri(magnet).infoHashes.best
        val hash = wantedHash.toHex().lowercase(Locale.US)
        val perTorrentLock = synchronized(torrentAcquisitionLocks) {
            torrentAcquisitionLocks.getOrPut(hash) { Any() }
        }

        return synchronized(perTorrentLock) {
            check(backgroundGeneration == null || !isPrefetchCancelled(backgroundGeneration)) {
                "Background startup buffering was cancelled."
            }
            val session = synchronized(lock) {
                ensureServer()
                checkNotNull(manager)
            }
            val retained = synchronized(lock) {
                val found = activeTorrents[hash]
                if (found != null && (fileIndexHint == null || found.fileIndex == fileIndexHint)) found
                else {
                    if (found != null) {
                        runCatching { session.remove(found.handle, SessionHandle.DELETE_FILES) }
                        activeTorrents.remove(hash)
                    }
                    null
                }
            }
            if (retained != null) return@synchronized retained

            if (backgroundGeneration == null) {
                synchronized(lock) {
                    active?.takeIf { it.hash != hash }?.let { runCatching { it.handle.pause() } }
                }
            }
            synchronized(lock) {
                check(backgroundGeneration == null || !isPrefetchCancelled(backgroundGeneration)) {
                    "Background startup buffering was cancelled."
                }
                session.download(magnet, File(ctx.cacheDir, "torrent-stream"), TorrentFlags.SEQUENTIAL_DOWNLOAD)
            }
            try {
                val handle = awaitMetadata(session, wantedHash, METADATA_TIMEOUT_MS, onPeerProgress, backgroundGeneration) ?: run {
                    check(backgroundGeneration == null || !isPrefetchCancelled(backgroundGeneration)) {
                        "Background startup buffering was cancelled."
                    }
                    val peers = runCatching { session.find(wantedHash)?.takeIf { it.isValid }?.status()?.numPeers() ?: 0 }.getOrDefault(0)
                    error(if (peers > 0) "Connected to $peers peer(s), but no torrent metadata arrived within ${METADATA_TIMEOUT_MS / 1_000}s." else "No torrent peers connected within ${METADATA_TIMEOUT_MS / 1_000}s.")
                }
                check(backgroundGeneration == null || !isPrefetchCancelled(backgroundGeneration)) {
                    "Background startup buffering was cancelled."
                }
                val ti = handle.torrentFile() ?: error("Torrent metadata is unavailable.")
                val files = ti.files()
                if (files.numFiles() <= 0) error("This torrent contains no files.")
                val selected = fileIndexHint?.takeIf { it in 0 until files.numFiles() }
                    ?: (0 until files.numFiles()).filter { isVideo(files.fileName(it)) }.maxByOrNull { files.fileSize(it) }
                    ?: (0 until files.numFiles()).maxByOrNull { files.fileSize(it) }
                    ?: error("No playable file was found in this torrent.")
                val priorities = Array(files.numFiles()) { Priority.IGNORE }
                priorities[selected] = Priority.DEFAULT
                handle.prioritizeFiles(priorities)
                handle.setFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD)
                handle.resume()
                val size = files.fileSize(selected)
                if (size <= 0L) error("Selected torrent file is empty.")
                val torrent = ActiveTorrent(
                    hash = hash,
                    handle = handle,
                    fileIndex = selected,
                    file = File(files.filePath(selected, handle.savePath())),
                    fileOffset = files.fileOffset(selected),
                    fileSize = size,
                    pieceLength = ti.pieceLength().toLong().coerceAtLeast(1L),
                    token = UUID.randomUUID().toString().replace("-", ""),
                )
                synchronized(lock) {
                    check(backgroundGeneration == null || !isPrefetchCancelled(backgroundGeneration)) {
                        "Background startup buffering was cancelled."
                    }
                    activeTorrents[hash] = torrent
                }
                torrent
            } catch (failure: Throwable) {
                runCatching { session.find(wantedHash)?.takeIf { it.isValid }?.let { session.remove(it, SessionHandle.DELETE_FILES) } }
                synchronized(lock) { activeTorrents.remove(hash) }
                throw failure
            }
        }
    }

    private fun awaitPieces(
        torrent: ActiveTorrent,
        firstPiece: Int,
        lastPiece: Int,
        timeoutMs: Long,
        onProgress: (PeerProgress) -> Unit,
        backgroundGeneration: Long? = null,
    ) {
        val handle = torrent.handle
        val wanted = (firstPiece..lastPiece).toList()
        wanted.forEachIndexed { index, piece ->
            if (!handle.havePiece(piece)) runCatching { handle.setPieceDeadline(piece, (index * 200).coerceAtMost(15_000)) }
        }
        val started = System.currentTimeMillis()
        val deadline = started + timeoutMs
        var lastReport = 0L
        while ((backgroundGeneration == null || !isPrefetchCancelled(backgroundGeneration)) && alive && handle.isValid && System.currentTimeMillis() < deadline) {
            val ready = wanted.count(handle::havePiece)
            val now = System.currentTimeMillis()
            val peers = runCatching { handle.status().numPeers() }.getOrDefault(0)
            if (ready == wanted.size) {
                onProgress(PeerProgress(peers, now - started, timeoutMs, "startup buffer"))
                return
            }
            if (now - lastReport >= 1_000L) {
                onProgress(PeerProgress(peers, now - started, timeoutMs, "startup buffer"))
                lastReport = now
            }
            Thread.sleep(200)
        }
        check((backgroundGeneration == null || !isPrefetchCancelled(backgroundGeneration)) && handle.isValid && wanted.all(handle::havePiece)) {
            "Only ${wanted.count(handle::havePiece)} of ${wanted.size} startup pieces arrived before timeout."
        }
    }

    private fun ensureServer() {
        if (manager == null) {
            val settings = SettingsPack().connectionsLimit(128).activeDownloads(6)
            settings.setEnableDht(true)
            // Also discover peers already on the user's LAN; DHT/trackers still cover internet peers.
            settings.setEnableLsd(true)
            manager = SessionManager(false).also { it.start(SessionParams(settings)) }
        }
        if (listener == null) {
            val socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
            listener = socket
            alive = true
            requests.execute { acceptLoop(socket) }
        }
    }

    private fun awaitMetadata(
        session: SessionManager,
        hash: Sha1Hash,
        timeoutMs: Long,
        onProgress: (PeerProgress) -> Unit,
        backgroundGeneration: Long? = null,
    ): TorrentHandle? {
        val startedAt = System.currentTimeMillis()
        val deadline = startedAt + timeoutMs
        var lastReportAt = 0L
        while ((backgroundGeneration == null || !isPrefetchCancelled(backgroundGeneration)) && alive && System.currentTimeMillis() < deadline) {
            val now = System.currentTimeMillis()
            val handle = runCatching { session.find(hash) }.getOrNull()
            if (handle != null && handle.isValid && handle.status().hasMetadata()) {
                val peers = runCatching { handle.status().numPeers() }.getOrDefault(0)
                onProgress(PeerProgress(peers, now - startedAt, timeoutMs, "torrent metadata"))
                return handle
            }
            if (now - lastReportAt >= 1_000L) {
                val peers = runCatching { handle?.takeIf { it.isValid }?.status()?.numPeers() ?: 0 }.getOrDefault(0)
                onProgress(PeerProgress(peers, now - startedAt, timeoutMs, "torrent metadata"))
                lastReportAt = now
            }
            Thread.sleep(250)
        }
        return null
    }

    private fun streamUrl(torrent: ActiveTorrent): String {
        val port = checkNotNull(listener).localPort
        return "http://127.0.0.1:$port/stream/${torrent.token}"
    }

    private fun acceptLoop(server: ServerSocket) {
        while (alive && !server.isClosed) {
            val socket = runCatching { server.accept() }.getOrNull() ?: break
            requests.execute { runCatching { socket.use(::handleRequest) }.onFailure { Log.w(TAG, "Local stream request ended", it) } }
        }
    }

    private fun handleRequest(socket: Socket) {
        socket.soTimeout = 60_000
        val input = BufferedInputStream(socket.getInputStream())
        val output = BufferedOutputStream(socket.getOutputStream(), 64 * 1024)
        val request = readLine(input)?.split(' ') ?: return
        if (request.size < 2 || request[0] !in setOf("GET", "HEAD")) return response(output, 405, "text/plain", "Method not allowed")
        val torrent = active ?: return response(output, 404, "text/plain", "No active torrent")
        if (request[1].substringBefore('?') != "/stream/${torrent.token}") return response(output, 404, "text/plain", "Not found")
        var range: String? = null
        while (true) {
            val line = readLine(input) ?: break
            if (line.isEmpty()) break
            if (line.startsWith("Range:", true)) range = line.substringAfter(':').trim()
        }
        streamFile(output, socket, torrent, range, request[0] == "HEAD")
    }

    private fun streamFile(output: BufferedOutputStream, socket: Socket, torrent: ActiveTorrent, range: String?, headOnly: Boolean) {
        var start = 0L
        var end = torrent.fileSize - 1
        val parsedRange = range?.let { Regex("bytes=(\\d*)-(\\d*)", RegexOption.IGNORE_CASE).find(it) }
        if (range != null && parsedRange == null) return response(output, 416, "text/plain", "Invalid range")
        parsedRange?.let { match ->
            val from = match.groupValues[1]
            val to = match.groupValues[2]
            if (from.isBlank() && to.isNotBlank()) start = (torrent.fileSize - to.toLongOrNull().orZero()).coerceAtLeast(0L)
            else {
                start = from.toLongOrNull() ?: 0L
                if (to.isNotBlank()) end = min(to.toLongOrNull() ?: end, end)
            }
        }
        if (start >= torrent.fileSize || start > end) {
            writeHead(output, 416, mapOf("Content-Range" to "bytes */${torrent.fileSize}", "Content-Length" to "0"))
            output.flush()
            return
        }
        val handle = torrent.handle
        val lastPiece = ((torrent.fileOffset + torrent.fileSize - 1) / torrent.pieceLength).toInt()
        val readAheadPieces = (READ_AHEAD_BYTES / torrent.pieceLength).toInt().coerceIn(8, MAX_READ_AHEAD_PIECES)
        if (!headOnly) {
            val firstPiece = ((torrent.fileOffset + start) / torrent.pieceLength).toInt()
            for (piece in firstPiece..min(lastPiece, firstPiece + readAheadPieces)) {
                if (!handle.havePiece(piece)) runCatching { handle.setPieceDeadline(piece, ((piece - firstPiece) * 150).coerceAtMost(15_000)) }
            }
            val firstPieceDeadline = System.currentTimeMillis() + PIECE_TIMEOUT_MS
            while (alive && !socket.isClosed && handle.isValid && !handle.havePiece(firstPiece) && System.currentTimeMillis() < firstPieceDeadline) Thread.sleep(75)
            if (!alive || socket.isClosed || !handle.isValid || !handle.havePiece(firstPiece)) {
                val peers = runCatching { handle.status().numPeers() }.getOrDefault(0)
                return response(output, 503, "text/plain", "No torrent piece arrived within ${PIECE_TIMEOUT_MS / 1_000}s ($peers peer(s) connected). Try another source or network.")
            }
        }
        val headers = linkedMapOf(
            "Content-Type" to mimeType(torrent.file.name),
            "Accept-Ranges" to "bytes",
            "Content-Length" to (end - start + 1).toString(),
            "Cache-Control" to "no-store",
        )
        if (parsedRange != null) headers["Content-Range"] = "bytes $start-$end/${torrent.fileSize}"
        writeHead(output, if (parsedRange == null) 200 else 206, headers)
        if (headOnly) { output.flush(); return }
        val buffer = ByteArray(64 * 1024)
        var raf: RandomAccessFile? = null
        try {
            var pos = start
            while (pos <= end && alive && !socket.isClosed) {
                val piece = ((torrent.fileOffset + pos) / torrent.pieceLength).toInt()
                for (p in piece..min(lastPiece, piece + readAheadPieces)) {
                    if (!handle.havePiece(p)) runCatching { handle.setPieceDeadline(p, ((p - piece) * 150).coerceAtMost(15_000)) }
                }
                val pieceDeadline = System.currentTimeMillis() + PIECE_TIMEOUT_MS
                while (alive && !socket.isClosed && handle.isValid && !handle.havePiece(piece) && System.currentTimeMillis() < pieceDeadline) Thread.sleep(75)
                if (!alive || socket.isClosed || !handle.isValid || !handle.havePiece(piece)) return
                val pieceEndInFile = (piece + 1L) * torrent.pieceLength - torrent.fileOffset
                val chunkEnd = min(end + 1L, pieceEndInFile)
                val file = torrent.file
                val reader = raf ?: run {
                    val fileReadyUntil = System.currentTimeMillis() + 5_000
                    while (!file.exists() && alive && System.currentTimeMillis() < fileReadyUntil) Thread.sleep(50)
                    RandomAccessFile(file, "r").also { raf = it }
                }
                reader.seek(pos)
                while (pos < chunkEnd) {
                    val count = reader.read(buffer, 0, min(buffer.size.toLong(), chunkEnd - pos).toInt())
                    if (count <= 0) return
                    output.write(buffer, 0, count)
                    pos += count
                }
            }
            output.flush()
        } finally { runCatching { raf?.close() } }
    }

    private fun normalizeInfoHash(raw: String): String? {
        val value = raw.trim().removePrefix("urn:btih:").removePrefix("btih:")
        return value.takeIf { it.matches(Regex("(?i)([0-9a-f]{40}|[a-z2-7]{32})")) }
    }

    private fun buildMagnet(hash: String, sources: List<String>): String = buildString {
        append("magnet:?xt=urn:btih:").append(URLEncoder.encode(hash, Charsets.UTF_8.name()))
        sources.asSequence().map { it.trim().replaceFirst(Regex("(?i)^tracker:"), "") }
            .filter(::isSafeTracker)
            .distinct().take(30).forEach { append("&tr=").append(URLEncoder.encode(it, Charsets.UTF_8.name())) }
    }

    private fun isSafeTracker(value: String): Boolean = runCatching {
        val uri = java.net.URI(value)
        val host = uri.host?.lowercase(Locale.US) ?: return@runCatching false
        if (uri.scheme?.lowercase(Locale.US) !in setOf("udp", "http", "https") || uri.userInfo != null) return@runCatching false
        if (host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local") || host.endsWith(".internal") || host.endsWith(".lan")) return@runCatching false
        if (host.matches(Regex("[0-9.]+"))) {
            val octets = host.split('.').map { it.toIntOrNull() }
            if (octets.size != 4 || octets.any { it == null || it !in 0..255 }) return@runCatching false
            val (a, b) = octets[0]!! to octets[1]!!
            if (a == 0 || a == 10 || a == 127 || a >= 224 || (a == 169 && b == 254) || (a == 172 && b in 16..31) || (a == 192 && b == 168)) return@runCatching false
        }
        true
    }.getOrDefault(false)

    private fun isVideo(path: String): Boolean = path.substringAfterLast('.', "").lowercase(Locale.US) in
        setOf("mkv", "mp4", "m4v", "webm", "avi", "mov", "ts", "m2ts", "mpg", "mpeg", "wmv", "flv")

    private fun mimeType(name: String): String = when (name.substringAfterLast('.', "").lowercase(Locale.US)) {
        "mp4", "m4v" -> "video/mp4"
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "avi" -> "video/x-msvideo"
        "mov" -> "video/quicktime"
        "ts", "m2ts" -> "video/mp2t"
        "mpg", "mpeg" -> "video/mpeg"
        else -> "application/octet-stream"
    }

    private fun readLine(input: InputStream): String? {
        val text = StringBuilder()
        while (text.length < 8192) {
            val char = input.read()
            if (char < 0) return if (text.isEmpty()) null else text.toString()
            if (char == '\n'.code) return text.toString().trimEnd('\r')
            text.append(char.toChar())
        }
        return null
    }

    private fun response(out: BufferedOutputStream, status: Int, type: String, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        writeHead(out, status, mapOf("Content-Type" to type, "Content-Length" to bytes.size.toString()))
        out.write(bytes)
        out.flush()
    }

    private fun writeHead(out: BufferedOutputStream, status: Int, headers: Map<String, String>) {
        val reason = when (status) { 200 -> "OK"; 206 -> "Partial Content"; 404 -> "Not Found"; 405 -> "Method Not Allowed"; 416 -> "Range Not Satisfiable"; 503 -> "Service Unavailable"; else -> "Error" }
        val head = buildString {
            append("HTTP/1.1 $status $reason\r\n")
            headers.forEach { (name, value) -> append(name).append(": ").append(value).append("\r\n") }
            append("Connection: close\r\n\r\n")
        }
        out.write(head.toByteArray(Charsets.ISO_8859_1))
    }

    private fun Long?.orZero(): Long = this ?: 0L
}
