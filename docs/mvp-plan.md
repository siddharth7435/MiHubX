# MiHubX — first working MVP plan

> **Progress update (2026-12-21):** Source-level implementation now covers the planned registry/discovery/detail/direct-playback vertical slice. APK build, tests and TV hardware verification remain blocked until the Android toolchain is available. See [implementation status](mark-i-ii-implementation-status.md).

## Outcome

Deliver a buildable, installable native Android TV APK that demonstrates the complete safe vertical slice: TV remote UI → user-added Stremio manifest → catalog/detail/stream discovery where declared → direct supported HTTP(S) playback in Media3 → Room persistence. TMDB supplies search/metadata; an official subtitle add-on can be added via the same registry. The first release does not attempt to recreate the entire Stremio client.

## MVP scope and explicit non-goals

### In scope

- Kotlin Android TV app and Compose for TV UI, with D-pad navigation and launcher visibility.
- Provider registry with URL entry/paste, manifest validation/review, Room persistence and provider management.
- Stremio protocol support only for declared `catalog`, `meta`, `stream`, and `subtitles` resources the app needs.
- TMDB search/metadata integration after selecting a credential/configuration plan.
- Media3 playback for supported direct HTTP(S) progressive, HLS and DASH sources, based on actual returned media and decoder availability.
- Track selection, side-loaded supported subtitle formats, loading/error/empty states, and basic playback progress persistence.
- Unit tests for URL/manifest/resource parsing, repositories and mapping; instrumentation/UI tests for remote navigation and playback integration; CI build/lint/test jobs.

### Explicit non-goals for the first MVP

- A bundled or centrally curated provider directory.
- Torrent engine, magnet/`infoHash` playback, scraping, debrid services or collecting debrid credentials.
- Re-implementing OpenSubtitles REST download/auth unless separately approved; use a manifest-configured compatible subtitle add-on first.
- Provider configuration webviews, executing JavaScript from providers, browser cookies or arbitrary provider auth-header injection.
- Offline video downloads, transcoding, casting, recommendations, social features, parental controls or multi-profile support.
- Promise of 4K/HDR/codec support on all Android TV devices.

## Work sequence / acceptance gates

### Gate 0 — Toolchain and decisions

- Install a supported JDK, Android Studio or command-line SDK, platform/build tools, emulator image and required SDK licenses.
- Confirm `java -version`, `./gradlew --version`, `sdkmanager --list`, and `adb devices` work; record versions in the report/CI.
- Decide target Android TV device/OS matrix, MVP `minSdk`, TMDB credential delivery, and direct-URL-only playback boundary.
- Define repo CI secrets and branch protection expectations; never commit tokens or local SDK paths.

**Exit:** Android project can be generated and a sample TV APK can be built and installed in an emulator/device.

### Gate 1 — Smallest buildable TV shell

- Add Gradle wrapper, settings/root build files, version catalog, `:app-tv` and the minimum AndroidX libraries.
- Use Kotlin and Compose for TV/TV Material. Declare the TV launcher category and appropriate TV hardware features; check Android TV app visibility.
- Create a home shell, providers/settings screen, empty catalog state, focus behavior, back handling and error/empty/loading components.
- Add baseline CI for assemble, lint and unit tests.

**Exit:** APK launches from Android TV launcher and every primary screen is operable via D-pad without touch.

### Gate 2 — Provider registry vertical slice

- Add Room schema/DAO/migration tests for provider registrations.
- Build the add URL → validate → review capability summary → save flow.
- Enforce HTTPS release policy, timeouts, redirect/body limits, manifest schema checks, redacted logging and capability-gated calls.
- Add fake HTTP fixtures for valid, malformed, oversized, unsupported and failing manifests.

**Exit:** Registry acceptance criteria in [`provider-registry.md`](provider-registry.md) pass; registrations persist across process restart. No provider defaults required.

### Gate 3 — Discovery and identity mapping

- Implement `data:tmdb` Retrofit service after credential plan is decided; search movies and TV, display results and cache only allowed data with deliberate expiry.
- Define stable domain IDs and explicit external-ID mapping (do not interchange TMDB numeric IDs and Stremio IDs).
- Implement Stremio catalog/meta/stream/subtitle route generation and JSON DTO parsing, honoring each manifest's resource/type/ID-prefix declarations.
- Test providers using protocol fixtures first. Re-fetch Torrentio's manifest at implementation time; test only with legal test media and without embedded user credentials. Keep Plavio HD unapproved until its manifest is fetched and verified.

**Exit:** Users can browse/search metadata and view provider results; unsupported or empty responses are clearly distinguished.

### Gate 4 — Playback and subtitle slice

- Add Media3 ExoPlayer and only the required playback dependencies (HLS/DASH modules as justified); use Media3 UI/Compose integration or a controlled PlayerView host.
- Restrict initial playback to supported direct HTTP(S) stream URL forms. Do not attempt torrent `infoHash` or magnet results.
- Implement start/pause/seek/back, buffering/error states, audio/subtitle track selection, side-loaded subtitle URL validation and basic progress persistence.
- Test representative H.264/AAC baseline, HLS, DASH, external SRT/VTT and failure cases on emulator plus at least one real Android TV device. Expand codec matrix only from observed device needs.

**Exit:** User can select a supported stream and play/pause/seek with a TV remote; failures are explained rather than crashing. Device compatibility is recorded, not generalized.

### Gate 5 — Hardening and release candidate

- Validate Room migrations, provider privacy text, deep links and process recreation.
- Review TMDB/OpenSubtitles/provider terms and attribution/branding requirements.
- Run CI: unit tests, lint, debug/release assembly, dependency/security review and a clean checkout build.
- Run TV usability passes for focus order, focus restoration, text scaling, overscan-safe padding, IME/paste, Back behavior and network-offline states.
- Produce an APK only after release signing/storage is configured outside the repository.

**Exit:** Reproducible build from clean checkout, test evidence, tested device matrix, no committed secrets, clear privacy/legal caveats and a scoped release note.

## Suggested initial module layout

```text
app-tv/
core/model/
core/network/
core/database/
data/stremio/
data/tmdb/
feature/providers/
feature/catalog/
feature/player/
```

Start with the smallest useful set. `core/ui`, a separate domain module, DI framework and further features may be introduced if code reuse or complexity justifies them. Prefer constructor injection and clear repository boundaries; avoid premature infrastructure.

## Main delivery risks

| Risk | MVP mitigation |
|---|---|
| Missing Android build toolchain | Gate 0; no APK/build claims until verified |
| Provider instability or manifest change | Revalidation, cached capabilities, timeout/error states, protocol fixtures |
| Third-party add-on privacy and trust | Explicit user-entered URLs, privacy explanation, no shared secrets, URL redaction |
| Torrentio results may be torrent-only | MVP supports direct HTTP(S) only; show unsupported transport gracefully |
| Plavio HD's live manifest could not be verified | Do not ship as a default or claim compatibility until direct validation |
| TMDB key in client APK is extractable | Decide credential policy before implementation; never call it a secret once packaged |
| Codec/HDR variation across TVs | Runtime support and physical-device matrix; no universal 4K promise |
| ID mismatch across catalogs and stream addons | Canonical content model plus explicit external-ID crosswalk and tests |
