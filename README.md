# MiHubX

MiHubX is a native Kotlin app for Android TV and Android phones. It keeps the remote-first cinematic interface on TVs and switches to a touch-friendly, compact navigation layout on phones. The first functional vertical slice includes home/browse/search, TMDB metadata, a configurable Stremio manifest registry, Room-backed providers and library, and Media3 playback for direct HTTPS streams with supported side-loaded subtitles.

## Build

Requirements: JDK 17, Android SDK Platform 35 and Build Tools, plus accepted Android SDK licenses. The repository includes the Gradle 8.11.1 wrapper.

```bash
./gradlew :app:assembleDebug
```

Install the resulting APK on an Android phone or Android TV emulator/device with `adb install -r app/build/outputs/apk/debug/app-debug.apk`. Or download the current debug APK from [GitHub Releases](https://github.com/siddharth7435/MiHubX/releases/latest/download/app-debug.apk). The app has a standard phone launcher entry, supports portrait/landscape resizing, and keeps TV launcher support. No TMDB credential is embedded. Open **Settings** in the app and enter an authorized TMDB Read Access Token; it is encrypted with an Android Keystore key. Add-ons are installed from the **Add-ons** screen or by entering a manifest URL. Suggested Torrentio, PlavioHD and OpenSubtitles v3 entries are URLs only: manifests and resource responses are fetched live and parsed at runtime.

## Project structure

- `:app` — Compose for TV screens, ViewModel, TMDB/Room data layer and Media3 playback.
- `:core:protocol` — platform-independent Stremio manifest parser, capability checks, resource route builder and response models.

## Current limitations

- GitHub Actions has successfully run protocol tests, Android lint, and assembled/published a debug APK. The sandbox itself has no local JDK/Android SDK, and phone/emulator/physical TV runtime testing has not yet been performed.
- TMDB requires a user-provided Read Access Token. Since a token in a client app is extractable, this is suitable for development/personal use and must be reviewed before public distribution.
- Direct HTTPS streams are supported; torrent `infoHash`/magnet playback is intentionally not implemented.
- Add-on configuration opens the supplied/provider configure page in an external browser. Generic dynamic form generation for arbitrary Stremio `config` schemas is not implemented.
- Real target TV hardware is required to verify device-specific codecs, HDR, remote focus behavior and subtitle rendering.

## Project notes

- [Architecture and technical report](docs/architecture-and-technical-report.md)
- [Mark I & II implementation status](docs/mark-i-ii-implementation-status.md)
- [Provider registry requirements](docs/provider-registry.md)
- [First working MVP plan](docs/mvp-plan.md)
