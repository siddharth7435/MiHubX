# MiHubX

MiHubX is a native Kotlin app for Android TV and Android phones. It keeps the remote-first cinematic interface on TVs and switches to a touch-friendly, compact navigation layout on phones. The first functional vertical slice includes home/browse/search, TMDB metadata, a configurable Stremio manifest registry, Room-backed providers and library, native FlixVision sources, including the un-numbered FVSTREAM service and partial FVSTREAM 2–8 flows, and Media3 playback for direct HTTPS streams with supported side-loaded subtitles.

## Build

Requirements: JDK 17, Android SDK Platform 35 and Build Tools, plus accepted Android SDK licenses. The repository includes the Gradle 8.11.1 wrapper.

```bash
./gradlew :app:assembleDebug
```

Install the resulting APK on an Android phone or Android TV emulator/device with `adb install -r app/build/outputs/apk/debug/app-debug.apk`. Or download the current debug APK from [GitHub Releases](https://github.com/siddharth7435/MiHubX/releases/latest/download/app-debug.apk). The app has a standard phone launcher entry, supports portrait/landscape resizing, and keeps TV launcher support. No TMDB credential is embedded. Open **Settings** in the app and enter an authorized TMDB Read Access Token; it is encrypted with an Android Keystore key. Add-ons are installed only when selected from **Add-ons** or by entering a manifest URL; the app does not contact suggested providers automatically at startup. Manifest and resource responses are fetched live and parsed at runtime. Cinemeta is included as a metadata/catalog source, not a video-stream provider; install a separate compatible stream add-on for playback.

## Project structure

- `:app` — Compose for TV screens, ViewModel, TMDB/Room data layer and Media3 playback.
- `:core:protocol` — platform-independent Stremio manifest parser, capability checks, resource route builder and response models.

## Mark III player

The fullscreen Media3 player provides transport/seek controls, audio and subtitle track selection, subtitle delay, playback speed, aspect-ratio modes, resume position, next-episode handling, buffering/error recovery, and a track-information panel that separates add-on-advertised claims from player-reported formats. OpenSubtitles-compatible resources are queried for the selected movie/episode when playback starts. See the [Mark III player QA report](docs/mark-iii-player-qa-report.md) for verified checks and explicit runtime-test gaps.

## Current limitations

- GitHub Actions has passed protocol tests, Android lint, Android test-source compilation, and debug APK packaging. Hosted Android emulator attempts timed out before boot, so navigation instrumentation and physical phone/TV playback are not runtime-verified.
- TMDB requires a user-provided Read Access Token. Since a token in a client app is extractable, this is suitable for development/personal use and must be reviewed before public distribution.
- Direct HTTPS streams are supported; torrent `infoHash`/magnet playback is intentionally not implemented.
- Native FlixVision support covers the un-numbered FVSTREAM AllMovieLand `/play`/`playlist` flow at the inspected default host and partially covers FVSTREAM 2/3/4/5/6/7/8. Embed-only routes open in an HTTPS WebView and are not presented as Media3 direct files. FVSTREAM 2 iframe automation and FVSTREAM 7 JavaScript/AES-GCM extraction/full playlist traversal are not ported. Provider-advertised quality/language is not treated as verified playback metadata; this integration has not been tested against live services or on Android TV hardware.
- Add-on configuration opens the supplied/provider configure page in an external browser. Generic dynamic form generation for arbitrary Stremio `config` schemas is not implemented.
- Real target TV hardware is required to verify device-specific codecs, HDR, remote focus behavior and subtitle rendering.

## Project notes

- [Architecture and technical report](docs/architecture-and-technical-report.md)
- [Mark I & II implementation status](docs/mark-i-ii-implementation-status.md)
- [Provider registry requirements](docs/provider-registry.md)
- [First working MVP plan](docs/mvp-plan.md)
