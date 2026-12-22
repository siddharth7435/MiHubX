# MiHubX Mark III — Player and Device QA Report

**Build:** `0.1.0` debug APK, commit `3f3026f`
**CI:** [GitHub Actions run 50766640049](https://github.com/siddharth7435/MiHubX/actions/runs/50766640049)
**APK:** [Download from GitHub Releases](https://github.com/siddharth7435/MiHubX/releases/download/mihubx-debug-3f3026f/app-debug.apk)
**Artifact size:** 15,244,112 bytes

## Implemented

- Full-screen Media3/ExoPlayer playback with play/pause, seek bar, ±10/30 second seeks, silent buffering (no on-screen buffering overlay), retry after a playback error, playback-speed control, and fit/zoom/stretch sizing.
- Audio track selection; embedded and externally supplied subtitle track selection; language preference persistence; subtitle on/off; item-scoped subtitle delay adjustment (±500 ms steps, bounded to ±30 s).
- Subtitle delay is applied at the Media3 text renderer, so it affects decoded embedded and side-loaded tracks without replacing the media item.
- Playback position is saved locally under a hash of the title and source URL and restored when that same source is played again. Playback speed, aspect preference and subtitle delay are also remembered; playback pauses when the app backgrounds and the player releases on exit.
- Next-episode control advances to the next listed episode/season and automatically starts the first returned direct HTTPS source. If none is available, the details screen shows available choices instead.
- OpenSubtitles-compatible Stremio subtitle resources are queried for the selected movie/episode when playback is requested. Returned HTTPS SRT/VTT/ASS/SSA/TTML sidecar tracks are attached to Media3; embedded tracks are exposed through the same selector.
- Decoder fallback is enabled. Playback errors display Media3's error code/message and offer a retry.
- Stream-card text supplied by add-ons is explicitly marked **provider-advertised / unverified**. The player information panel separately shows Media3-parsed tracks, selected/supported status, resolution when reported, codec/sample MIME, HDR transfer metadata, audio channel count/sample rate, bitrate and container MIME when the player reports them. No stream capabilities are inferred from filenames. Dolby Atmos is not asserted from codec names.
- Playback remains limited to authorised direct HTTPS URLs. Torrent-only responses are not played; no DRM circumvention or torrent retrieval was added.

## Automated verification

| Check | Result | Evidence / scope |
|---|---|---|
| Stremio protocol unit tests | **Passed** | `:core:protocol:test` in CI run 50766640049 |
| Android lint | **Passed** | `:app:lintDebug` in CI run 50766640049 |
| Android/Kotlin compile and debug APK packaging | **Passed** | `:app:assembleDebug` in CI run 50766640049 |
| Navigation instrumentation test compilation | **Passed** | `:app:compileDebugAndroidTestKotlin` in CI run 50766640049 |
| Navigation destination instrumentation execution | **Not run** | Two hosted-emulator attempts (runs 50762814884 and 50764705868) timed out waiting for the emulator to boot. The instrumentation smoke test is checked in at `app/src/androidTest/kotlin/com/mihubx/app/NavigationSmokeTest.kt`; run `./gradlew :app:connectedDebugAndroidTest` on a booted API 30+ emulator/device. |

## Manual/device QA still required

No Android phone, Android TV, or booted emulator was available for runtime verification. Therefore the following are **not claimed as tested**: D-pad focus movement, live catalogue/search accuracy (no TMDB credential was supplied), add-on/metadata failure behavior under real network conditions, decoder and audio output compatibility, HDR rendering, track switching, external/embedded subtitle rendering and sync, resume after process death, next-episode handoff on a real source, memory use, or long-duration playback. The APK is a debug build intended for sideloaded testing. Use only media sources you are authorised to access.
