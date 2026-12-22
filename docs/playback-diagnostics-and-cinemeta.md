# Playback diagnostics and Cinemeta

## Why the playback list was empty

Stream requests are made only to **enabled** installed add-ons whose validated manifest advertises the `stream` resource for the selected content type and content ID. IDs are generally IMDb IDs (with a TMDB-prefixed fallback); series IDs also include season and episode. A manifest that supports only catalogs/metadata is not queried for streams. Previously, request exceptions were silently converted to empty lists, and the UI displayed a torrent-only explanation even when no result had been received.

The details screen now differentiates: no enabled add-ons; no usable content ID; no enabled add-on manifest compatible with the type/ID; all compatible requests failing; compatible providers returning no results; results present but only unsupported non-direct sources; and playable direct HTTPS results. This is a diagnosis based on declared manifest support and request outcomes, not proof that a remote service is available or that a returned media URL will play.

## Cinemeta

Suggested add-ons are installed only after the user selects Install; MiHubX does not make provider-manifest requests during startup. This avoids background provider requests on first launch and leaves installation failures visible on the Add-ons screen.

MiHubX offers the official `https://v3-cinemeta.strem.io/manifest.json` as an installable preset. Its manifest declares catalog and metadata-related resources (including `addon_catalog`) for movie/series discovery; it does **not** declare `stream`. Installing Cinemeta can populate metadata/catalog discovery when its live manifest and catalog endpoints respond, but cannot supply playback. Use an independent, trusted stream add-on for playback. The app does not synthesize provider responses or infer stream support from names or filenames.

Catalog requests continue to use the catalog identifiers advertised by each installed manifest. Cinemeta metadata lookups use its advertised `meta` resource for items discovered from that provider. Remote add-ons remain untrusted; only HTTPS manifest URLs are accepted.

## UI and safety

The details screen's playback area is a distinct, high-contrast source panel showing result and direct-URL counts, an explanation of provider capability/verification boundaries, and actionable diagnostics. Provider-advertised labels/descriptions remain explicitly marked unverified. The MVP offers only direct HTTPS URLs to Media3; it does not retrieve torrents or bypass DRM.

The player controls use icon-led, D-pad-focusable buttons with text labels for accessibility. Buffering runs silently without an on-screen spinner/message; the transport controls auto-hide after a short delay during startup/rebuffering and remain available via the remote. Stream candidates are ranked using only provider-advertised `name`, `title`, and `description` fields: advertised video resolution first, then advertised audio format, language hints (Hindi, then English, then original/multi/other), and finally provider preference (PlavioHD before Torrentio). URLs and filenames are never used to infer quality. The top-ranked direct HTTPS candidate is presented as the best match; these tags are recommendations, not verified media properties. Media3-reported tracks after opening are the only observed format evidence. Media3 uses a heap-aware 16–48 MiB target buffer (10% of the app heap class, clamped) and attempts to load up to 360 seconds ahead where the source and bitrate permit; the byte budget takes priority, so this is not a guarantee of six minutes of prebuffering. It starts playback after about 2.5 seconds and waits for up to 15 seconds of media before resuming after a rebuffer, where available, and HTTPS connection/read timeouts are explicit. Buffering cannot outrun the provider/network or device decoder. The TV player maps OK/Enter/Space to play-pause, left/right to −10/+30 seconds when the player surface has focus, and recognizes hardware play/pause/rewind/fast-forward keys; directional movement is left available for navigating focused controls. These mappings are implemented but still need validation on physical TV remotes. MiHubX no longer changes sources automatically: playback errors remain visible with a manual retry/back option, and the viewer chooses any alternate source. Buffering may continue as long as Media3 is waiting for data; a slow/overloaded source, insufficient bandwidth, device decoder limits, or a non-seekable endpoint can still cause buffering or prevent seeking. The seek bar and skip controls respect Media3's seekable flag and clamp seeks to the known duration. No client can process data before the server/network delivers it.

Playback position is saved by media/episode ID rather than source URL, so choosing another source for the same item can resume at the saved position after the current player is closed. The resume timestamp is local on the device.

## Verification status

`git diff --check` passes. A local Gradle build could not start in this sandbox because neither a Java executable nor `JAVA_HOME` is available. Therefore this change has **not** been compiled, tested, or packaged here. No runtime Cinemeta response, provider stream, or playback was tested during this turn. Earlier Mark III CI results are documented separately and do not validate these latest changes.
