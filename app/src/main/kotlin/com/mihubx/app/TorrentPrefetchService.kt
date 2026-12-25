package com.mihubx.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.mihubx.app.data.AddonEntity
import com.mihubx.app.data.ContinueWatchingEntry
import com.mihubx.app.data.ContinueWatchingStore
import com.mihubx.app.data.StreamChoice
import com.mihubx.app.data.TorrentPlayback
import com.mihubx.protocol.ManifestParseResult
import com.mihubx.protocol.ManifestParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope

/** Keeps only a small, verified startup window for the five most recently updated resume entries. */
class TorrentPrefetchService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var prefetchJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!isPrefetchEnabled(this) || !hasNotificationPermission(this)) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (prefetchJob?.isActive == true) return START_STICKY
        startForeground(NOTIFICATION_ID, notification("Preparing startup buffers · peer traffic may expose your IP"))
        val powerManager = getSystemService(PowerManager::class.java)
        wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:startup-buffer").apply {
            setReferenceCounted(false)
            acquire(MAX_PREFETCH_WAKELOCK_MS)
        }
        prefetchJob = serviceScope.launch {
            try {
                runPrefetchQueue()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                notifyStatus("Background startup buffering paused · open MiHubX to retry")
                stopForeground(true)
                stopSelf()
            } finally {
                releaseWakeLock()
            }
        }
        return START_STICKY
    }

    private suspend fun runPrefetchQueue() {
        TorrentPlayback.beginPrefetchQueue()
        if (TorrentPlayback.isPrefetchCancelled()) {
            stopForeground(true)
            stopSelf()
            return
        }
        val entries = ContinueWatchingStore(this).all().take(PREFETCH_ITEM_LIMIT)
        if (entries.isEmpty()) {
            stopForeground(true)
            stopSelf()
            return
        }
        val graph = (application as MiHubXApplication).graph
        val providers = graph.database.addons().enabled()
            .filter(graph.addonRepository::isApprovedTorrentProvider)
        if (providers.isEmpty()) {
            notifyStatus("No enabled Torrentio/TorrentsDB manifests · buffering idle")
            stopForeground(true)
            stopSelf()
            return
        }

        val candidates = mutableListOf<Pair<ContinueWatchingEntry, StreamChoice>>()
        entries.forEachIndexed { index, entry ->
            notifyStatus("Checking Continue Watching ${index + 1}/${entries.size} · Hindi seeders-sorted sources")
            findTorrentCandidate(entry, providers, graph.addonRepository)?.let { candidates += entry to it }
        }
        if (TorrentPlayback.isPrefetchCancelled()) {
            stopForeground(true)
            stopSelf()
            return
        }
        val hashesToKeep = candidates.mapNotNull { (_, choice) -> choice.torrentInfoHash?.lowercase() }.toSet()
        TorrentPlayback.retainPrefetchedHashes(hashesToKeep)
        if (candidates.isEmpty()) {
            notifyStatus("No torrent results for the top Continue Watching items")
            stopForeground(true)
            stopSelf()
            return
        }

        var ready = 0
        candidates.forEachIndexed { index, (_, choice) ->
            if (TorrentPlayback.isPrefetchCancelled() || !isPrefetchEnabled(this)) {
                stopForeground(true)
                stopSelf()
                return
            }
            val hash = choice.torrentInfoHash ?: return@forEachIndexed
            notifyStatus("Buffering startup media ${index + 1}/${candidates.size} · $ready ready")
            val fileIndex = runCatching { choice.stream.behaviorHints?.get("fileIdx")?.asInt?.takeIf { it >= 0 } }.getOrNull()
            val buffered = try {
                TorrentPlayback.prefetchStartupBuffer(
                    infoHash = hash,
                    sources = choice.torrentTrackers,
                    fileIndexHint = fileIndex,
                    startupBytes = TorrentPlayback.STARTUP_PREFETCH_BYTES,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            if (buffered) ready++
        }
        if (ready > 0) {
            notifyStatus("Startup buffers ready for $ready/${candidates.size} Continue Watching item(s)")
            stopForeground(true)
            stopSelf()
        } else {
            notifyStatus("No startup buffers arrived · peers or network may be unavailable")
            stopForeground(true)
            stopSelf()
        }
    }

    private suspend fun findTorrentCandidate(
        entry: ContinueWatchingEntry,
        providers: List<AddonEntity>,
        addonRepository: com.mihubx.app.data.AddonRepository,
    ): StreamChoice? {
        val mediaType = when (entry.mediaType.lowercase()) {
            "tv", "series" -> "series"
            "movie" -> "movie"
            else -> return null
        }
        val imdb = entry.imdbId?.takeIf { it.startsWith("tt", true) }
            ?: entry.progressId.substringAfter(':').substringBefore(':').takeIf { it.startsWith("tt", true) }
            ?: return null
        val id = if (mediaType == "series") {
            "$imdb:${entry.seasonNumber ?: 1}:${entry.episodeNumber ?: 1}"
        } else imdb
        val compatible = providers.mapNotNull { entity ->
            val manifest = (ManifestParser.parse(entity.manifestJson) as? ManifestParseResult.Valid)?.manifest ?: return@mapNotNull null
            if (!manifest.supports("stream", mediaType, id)) return@mapNotNull null
            entity to mediaType
        }
        if (compatible.isEmpty()) return null
        val lists = supervisorScope {
            compatible.map { (entity, type) -> async(Dispatchers.IO) {
                try {
                    addonRepository.getStreams(entity, type, id)
                        .map { StreamChoice(entity.providerKey, entity.name, it, id, type) }
                        .filter(StreamChoice::torrentPlayable)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    emptyList()
                }
            } }.awaitAll()
        }
        val maxSize = lists.maxOfOrNull { it.size } ?: 0
        return (0 until maxSize).asSequence()
            .flatMap { offset -> lists.mapNotNull { it.getOrNull(offset) }.asSequence() }
            .firstOrNull()
    }

    private fun releaseWakeLock() {
        wakeLock?.let { lock -> if (lock.isHeld) runCatching { lock.release() } }
        wakeLock = null
    }

    private fun notifyStatus(message: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, notification(message))
    }

    private fun notification(message: String): Notification = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(android.R.drawable.stat_sys_download)
        .setContentTitle("MiHubX background startup buffer")
        .setContentText(message)
        .setStyle(NotificationCompat.BigTextStyle().bigText(message))
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .setOnlyAlertOnce(true)
        .setOngoing(true)
        .build()

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "Background startup buffering", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shows when MiHubX is preparing small torrent startup buffers for Continue Watching."
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        TorrentPlayback.cancelPrefetch()
        prefetchJob?.cancel()
        releaseWakeLock()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_ID = "mihubx_startup_buffer"
        private const val NOTIFICATION_ID = 7314
        private const val PREFETCH_ITEM_LIMIT = 5
        private const val MAX_PREFETCH_WAKELOCK_MS = 15 * 60 * 1000L
        private const val PREFS = "mihubx_playback"
        private const val PREFETCH_ENABLED = "background_torrent_prefetch"

        fun isPrefetchEnabled(context: Context): Boolean =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(PREFETCH_ENABLED, true)

        fun setPrefetchEnabled(context: Context, enabled: Boolean) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(PREFETCH_ENABLED, enabled).apply()
        }

        fun hasNotificationPermission(context: Context): Boolean =
            Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

        fun start(context: Context) {
            if (!isPrefetchEnabled(context) || !hasNotificationPermission(context)) return
            val intent = Intent(context, TorrentPrefetchService::class.java)
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun stop(context: Context) {
            setPrefetchEnabled(context, false)
            TorrentPlayback.cancelPrefetch()
            context.stopService(Intent(context, TorrentPrefetchService::class.java))
        }
    }
}
