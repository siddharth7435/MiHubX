# MiHubX — Mark I & II implementation status

**Date:** 2026-12-21 · **Branch:** `arena/1c8cf8dd-mihubx`

## Implemented in this workspace

- Native Android application Gradle project: Kotlin, AndroidX, min SDK 23, compile/target SDK 35, Gradle 8.11.1 wrapper configuration.
- `:app` and platform-independent `:core:protocol` modules.
- Android TV and phone launcher support. The UI keeps D-pad-focused navigation on TV and uses a compact touch-friendly bottom navigation on phones, with responsive browse grids, search/filter controls and vertical title details in portrait.
- TMDB Retrofit integration for trending movie/series rows, movie/TV search, discovery filters (genre/year), pagination, details with credits/external IDs, genres, and TV season/episode metadata. No API token is embedded; Settings accepts a Read Access Token and stores it with Android Keystore-backed AES/GCM encryption.
- Room persistence for add-ons, local library and expiring metadata cache. Add-on manifest/config URLs are encrypted before storage; the stable provider key is a SHA-256 digest of the canonical URL.
- Universal manifest parsing and capability checks for string and object-form resources, types, ID prefixes, catalogs and configurable hints. Resource and catalog route builders preserve provider path prefixes; response parsing covers catalog/meta/stream/subtitle payloads.
- Runtime provider URL validation, installation/removal, enable/disable, refresh, configuration-page launch, status and three user-selected suggestions: the live Torrentio manifest, the live PlavioHD manifest, and official OpenSubtitles v3. No provider response JSON is bundled.
- Runtime catalog aggregation from TMDB and any declared enabled add-on catalogs. Duplicate merging uses IMDb ID where present and normalized title/type/year otherwise.
- Detail screen with metadata, year, genre, runtime, TMDB rating label, cast/crew, available seasons/episodes, and live stream candidates from enabled add-ons. IMDb IDs are preferred; TMDB-prefixed IDs are sent only to manifests that declare that prefix.
- Media3 ExoPlayer playback for direct HTTPS stream URLs plus supported external SRT/VTT/ASS/TTML subtitles from stream objects or compatible subtitle add-ons. Torrent infoHash/magnet results remain visible as unsupported rather than being handed to the player.
- Network calls are asynchronous (Retrofit suspend functions or IO-dispatched OkHttp), response size/time limits exist for add-ons, cleartext app traffic is disabled, and provider URLs/credentials are not included in HTTP logs.
- Core protocol unit tests were added for Torrentio/Plavio-shaped manifests, resource-specific ID prefix rules, configured path prefixes, catalog argument routing and invalid manifests.

## Current build/test outcome

A GitHub Actions build completed successfully for the phone-compatible app (run `50758665046`): `:core:protocol:test`, `:app:lintDebug`, and `:app:assembleDebug` all passed on JDK 17 with Android SDK 35. The installable debug APK was published as a GitHub Release asset:

- Download: https://github.com/siddharth7435/MiHubX/releases/latest/download/app-debug.apk
- Build artifact size at publication: 15,194,690 bytes.

The local sandbox still has no JDK or Android SDK, so Gradle cannot be run locally. Compilation, protocol tests, lint, and APK packaging are CI-verified; UI/instrumentation tests, emulator tests, and physical TV playback are not. No hardware/device validation is claimed.

## Known functional limitations

- TMDB access requires a user-entered key/token. The token is encrypted at rest but a client-side bearer credential is still extractable from a rooted/decompiled client at runtime; public distribution needs an approved credential model and policy review.
- Add-on configuration currently launches a preset or user-supplied configure page externally. Arbitrary dynamic Stremio `manifest.config` form generation is not implemented.
- The client consumes add-on catalogs when declared but most stream providers are stream-only; TMDB drives the primary browse/search experience.
- Torrent transport, debrid integrations, cookies, user-supplied add-on auth headers, subtitle REST authentication, offline downloads and playback progress sync are out of scope.
- Add-on subtitle and stream response variants beyond the commonly used shapes need more fixtures and device tests. HTTP provider manifest/resource endpoints are intentionally rejected; current policy is HTTPS-only.
- Media3 behavior, codecs, HDR, focus, TV IME and subtitle rendering remain unverified on hardware.
