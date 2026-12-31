# MiHubX — Repository Audit & Technical Report

**Audit date:** 2026-12-21 (UTC) · **Branch:** `arena/1c8cf8dd-mihubx`

**Scope:** Establish the current repository state, validate the requested technology direction and public protocol claims, and define safe boundaries for an MVP. No application implementation was started.

## 1. Executive assessment

MiHubX is an empty repository baseline, not an established Android project yet. It contains only a short README. There is no Gradle project, Kotlin source, Android manifest, test suite, wrapper, or configured CI. This is a clean opportunity to define a deliberate Android TV application rather than retrofit an unrelated implementation.

The proposed stack is technically coherent:

- **Native Android:** Kotlin, one Android TV application.
- **UI:** Jetpack Compose with Compose for TV (`androidx.tv` / TV Material), not a web shell or mobile-first screen layout. Design for D-pad navigation, focus restoration, readable 10-foot layouts, and the TV launcher.
- **Playback:** AndroidX Media3 ExoPlayer (`androidx.media3`), including only the protocol modules the MVP actually needs.
- **Persistence:** Room for provider registrations and durable app-owned state.
- **Networking:** Retrofit APIs backed by OkHttp; separate API clients/configuration for provider manifests, TMDB, and any future OpenSubtitles REST integration.
- **Architecture:** Gradle modules with UI/data boundaries and repositories; optional use cases only where business rules are shared or complex.
- **Version control:** Continue on the supplied GitHub-backed working branch; use a Gradle version catalog and CI checks once the project exists.

The protocol research supports a **Stremio add-on manifest/resource client** as a narrow, practical provider foundation. It does **not** mean every Stremio add-on can be played by an Android app: manifests declare capabilities, while returned stream types and device codecs determine actual playback support. Torrent-based `infoHash` results require a torrent transport that Media3 does not provide by itself. MVP playback should therefore be limited to direct HTTP(S) media sources and supported adaptive/progressive formats, unless a separate, lawful torrent/debrid design is explicitly approved.

## 2. Workspace and build-environment audit

### Repository findings

- Current branch is the active Arena branch `arena/1c8cf8dd-mihubx`.
- HEAD is the initial commit `a1b4375`.
- At initial repository inspection, the only tracked project file was `README.md`; no Android app, Gradle files, wrapper, Kotlin sources, manifest, tests, or CI existed.
- Mark I & II implementation has since added the Android project, Gradle wrapper, source modules, manifest, and protocol tests (see [implementation status](mark-i-ii-implementation-status.md)).
- The working tree was clean before the original audit.

### Toolchain verification

The following were checked in the workspace:

| Requirement | Result |
|---|---|
| Java / `javac` | Not installed or not on PATH |
| Gradle | Not installed or not on PATH |
| Gradle wrapper | Added: Gradle 8.11.1; cannot start until Java is installed |
| Android SDK variables (`ANDROID_HOME`, `ANDROID_SDK_ROOT`) | Not set |
| Android SDK at common paths | Not found |
| `adb` / `sdkmanager` | Not installed or not on PATH |
| Kotlin compiler | Not installed or not on PATH |

**Conclusion:** Android build environment is **not ready**. No APK build, lint, unit test, emulator test, or device verification can be claimed. Install a supported JDK, Android Studio/Android SDK command-line tools and required platform/build-tools, accept applicable SDK licenses, and create/use the Gradle wrapper before the first build. Keep all SDK/credential configuration outside Git. Once toolchain setup is available, record exact JDK, Gradle wrapper, Android Gradle Plugin, Kotlin, compile/target/min SDK versions and `./gradlew` results in CI.

## 3. Proposed architecture

### Dependency direction

```text
:app-tv
  ├── feature:catalog ───────┐
  ├── feature:providers      │
  ├── feature:player         ├── core:model
  └── core:ui                ├── data:stremio ── core:network
                             ├── data:tmdb ───── core:network
                             └── data:local ──── core:database
                                                   └── Room
```

This is a boundary proposal, not a mandate to create every module on day one. Keep the initial module set small enough to build and test. A suitable first cut is `:app-tv`, `:core:model`, `:core:network`, `:core:database`, `:feature:providers`, `:feature:catalog`, `:feature:player`, `:data:stremio`, and `:data:tmdb`; add a separate `:core:ui` only when shared components justify it. Do not create one module per screen or introduce a domain module without demonstrated value.

### Responsibilities

- **`:app-tv`:** TV launcher activity, navigation host, dependency graph and application configuration.
- **`feature:*`:** Compose for TV screens, ViewModels, UI state and user intents. Screens do not call Retrofit, OkHttp or Room directly.
- **`data:stremio`:** Manifest/resource parsing, capability checks, Stremio route construction, response validation, stream/subtitle mapping.
- **`data:tmdb`:** TMDB DTOs, Retrofit service, API-to-domain mapping and TMDB repository implementation.
- **`data:local` / `core:database`:** Room entities, DAOs, migrations and repository implementation for app-owned data.
- **`core:network`:** OkHttp configuration, Retrofit converters, timeouts, safe logging policy and shared HTTP primitives. Do not share credentials across hosts.
- **`core:model`:** Provider, catalog item, stream candidate, subtitle and playback models independent of transport and Compose.

Use repositories as the boundary between UI state holders and sources. Keep catalog and player state in observable, lifecycle-aware flows. Use a single source of truth for persisted provider configuration and user library/progress.

### Persistence scope

Room is appropriate for:

- User-added add-on manifest URL and enabled/disabled state.
- Parsed manifest identity/capabilities and last validation result/time (cache, not source of truth).
- Favorites/watchlist and playback progress if included in the MVP.
- Optional short-lived metadata cache with explicit expiry.

Do not persist passwords, third-party API tokens, raw subtitle files, or media content in Room. Credentials, if a later approved integration requires them, need a dedicated secure-storage design and must never be written to logs or source control.

## 4. Stremio manifest/resource protocol

The Stremio add-on SDK protocol describes an add-on through `GET /manifest.json` and resource responses using routes shaped like `/{resource}/{type}/{id}.json`; optional resource arguments can be encoded in the route/query as specified by the protocol. Core resources include `catalog`, `meta`, `stream`, and `subtitles`. The manifest declares resource types and, optionally, ID-prefix constraints. A client should inspect those declarations before issuing resource calls and validate all response JSON against the expected schema. See the [Stremio protocol documentation](https://github.com/Stremio/stremio-addon-sdk/blob/master/docs/protocol.md) and [manifest documentation](https://github.com/Stremio/stremio-addon-sdk/blob/master/docs/api/responses/manifest.md).

### Compatibility conclusions

- Manifest compatibility is a **capability contract**, not a guarantee of catalog completeness, source availability, authorization, or playability.
- Resources are independent: an add-on may provide streams but no catalog or metadata, or subtitles only.
- Stremio manifests can express supported content types and ID prefixes. The app must use a compatible ID when making a resource request; the fact that TMDB and Stremio both describe a movie does not make their numeric IDs interchangeable.
- Resource requests are HTTP requests to third-party servers. Treat manifests, URLs, titles, stream names and subtitle fields as untrusted input.
- Do not execute add-on code or auto-open an add-on's configure page. A configurable URL registry is sufficient for the MVP.
- A valid manifest can advertise torrent info hashes or other transport methods. MiHubX must explicitly report unsupported transport candidates instead of pretending Media3 can open them.

## 5. Requested provider and API validation

### Torrentio — manifest protocol: validated; playback: conditional

A live retrieval of the reported public manifest at [`https://torrentio.strem.fun/manifest.json`](https://torrentio.strem.fun/manifest.json) succeeded during this audit (2026-12-21). The returned manifest identifies `com.stremio.torrentio.addon`, version `0.0.15`, advertises a `stream` resource for `movie`, `series`, and `anime`, and declares ID prefixes `tt` and `kitsu`. It has no catalog entries and advertises `configurable: true` with `configurationRequired: false`.

**Assessment:** It is compatible with the Stremio manifest/stream request model. That validates the manifest/resource contract at audit time only. It does not promise the service is available indefinitely or that every title returns results. The app can add the manifest and request streams for compatible IDs, but should only pass through returned **HTTP(S)** URLs to Media3 in the MVP. `infoHash`/magnet results are not direct Media3 sources and are out of MVP scope unless a separate transport is approved. Torrentio’s own manifest advertises configuration; that does not mean MiHubX should collect or handle debrid credentials in the first release.

### Plavio HD — compatibility not yet proven

During the initial audit, a community issue cited the older `plaviohd.vercel.app` manifest and the endpoint could not be retrieved. A subsequent direct retrieval on 2026-12-21 of the current public manifest [`https://hd.plavio.site/manifest.json`](https://hd.plavio.site/manifest.json) succeeded. It returned ID `community.plaviohd`, version `1.9.325`, resources `stream` and resource-specific `subtitles` for `movie`/`series`, global ID prefixes `tmdb:` and `tt`, no catalogs, and `behaviorHints.p2p=false` / `configurable=true`. The configure page also identifies `https://hd.plavio.site/configure` as the configuration page. This validates manifest-level Stremio protocol compatibility at audit time; it does not validate every third-party stream URL, playback, source availability, authorization, or legal status.

**Assessment:** MiHubX offers the exact current public manifest as an optional suggested URL, never as a hardcoded response or auto-installed provider. Its returned `stream` URLs are evaluated at runtime and only HTTPS direct media URLs are passed to Media3. Stream links and provider availability require live/device verification.

### OpenSubtitles — distinguish the Stremio add-on from the REST API

Stremio's official add-on registry source identifies **OpenSubtitles v3** with the transport URL [`https://opensubtitles-v3.strem.io/manifest.json`](https://opensubtitles-v3.strem.io/manifest.json), ID `org.stremio.opensubtitlesv3`, version `1.0.0`, and subtitle resource support. Stremio's [2023 announcement](https://blog.stremio.com/opensubtitles-addon-fixed/) says the official add-on moved to the newer OpenSubtitles.com API after changes affected the older integration. The current official add-on is therefore a protocol-compatible **subtitle provider**, not a video stream/catalog provider. It should be added through the same configurable manifest registry and called through its declared `subtitles` resource; it does not itself integrate video playback.

OpenSubtitles.com separately documents a REST API under `https://api.opensubtitles.com/api/v1/`. Its API docs specify an application `Api-Key` and a required identifying `User-Agent`; authenticated operations use a user JWT. The docs say unauthenticated downloads are limited (currently documented as five per IP per 24 hours), advise that an application developer obtain an application key rather than asking each user for one, and explicitly warn against shipping the developer's own account credentials. See the [official API getting-started documentation](https://opensubtitles.stoplight.io/docs/opensubtitles-api/e3750fd63a100-getting-started).

**Assessment:** For MVP, consume the official Stremio-compatible OpenSubtitles v3 add-on by manifest. Do not independently call the REST API until there is an approved key/terms/credential strategy, authenticated download requirements are understood, and subtitle matching is tested. A raw OpenSubtitles API endpoint is not a Stremio add-on manifest.

### TMDB — metadata API, not a Stremio add-on

TMDB's official [authentication guide](https://developer.themoviedb.org/docs/authentication-application) documents application-level authentication using an API key or Read Access Token; its recommended default is the Bearer Read Access Token in the `Authorization` header. Its [search/detail guide](https://developer.themoviedb.org/docs/search-and-query-for-details) demonstrates the movie search method `GET https://api.themoviedb.org/3/search/movie?query=...`, then uses the returned TMDB ID with the corresponding details method. TMDB describes search for movies, TV shows and people, plus discovery and lookup by external ID in its [finding data guide](https://developer.themoviedb.org/docs/finding-data).

**Assessment:** TMDB can supply title discovery/metadata, but it is not a stream source or Stremio add-on. MiHubX will need a deliberate ID crosswalk between TMDB objects and the IDs expected by a given add-on (for example, a Stremio `tt...` IMDb identifier when the provider advertises that prefix). Never assume TMDB numeric IDs are valid Stremio IDs. No API key/token was found in the repository or supplied for this audit. Choose an authorized credential delivery approach before implementation; anything packaged in a client APK can be extracted and must not be represented as a secret. Do not commit credentials.

### Media3 ExoPlayer — protocol and codec limits

Android's [Media3 supported-formats documentation](https://developer.android.com/media/media3/exoplayer/supported-formats) distinguishes adaptive streaming protocols, containers, sample codecs and subtitles:

- **HLS:** documented support includes MPEG-TS, fMP4/CMAF, ADTS (AAC), MP3, WebVTT, CEA-608/708, and AES-128; codec samples still need to be supported by the device.
- **DASH:** documented support uses demuxed fMP4, WebM or Matroska; MPEG-TS DASH is not supported in the published matrix. WebVTT and TTML are supported in documented arrangements.
- **Progressive containers:** documented examples include MP4/M4A, fMP4, WebM, Matroska, Ogg, WAV, MPEG-TS and others, with individual seeking limitations for some formats.
- **Platform codecs:** by default ExoPlayer uses Android platform decoders. Actual sample-format support depends on the particular TV/device and may differ by codec profile, level, resolution, bit depth, frame rate and hardware. The format table is not a promise that every Android TV decodes every stream.
- **Audio extensions:** optional software decoder modules exist for formats such as AV1, VP9, FLAC, Opus and FFmpeg; each adds build size, maintenance and licensing review. Do not add them pre-emptively. Add only after a reproducible target-device requirement.
- **Subtitles:** documented side-loaded formats include WebVTT, TTML/SMPTE-TT, SubRip/SRT and SSA/ASS. Embedded captions and styling behavior depend on the container, renderer and device.
- **HDR:** extraction support does not guarantee decode/display; Android platform and TV capabilities matter.

For an MVP, use Media3's track selection and report playback failures clearly. Probe capabilities on-device where needed and test representative sources on physical Android TV hardware. Never infer codec support from a provider label such as “4K” or “HEVC”.

## 6. Configurable provider registry — initial contract

The registry is a user-operated feature, not a bundled directory of guessed providers. In the app, a user enters or pastes a complete manifest URL, chooses **Validate**, reviews the returned add-on name/resources/types, then explicitly saves/enables it. The app persists the URL and parsed manifest identity/capabilities. See [`provider-registry.md`](provider-registry.md) for detailed storage, validation and security requirements.

MVP transport policy: accept HTTPS manifest URLs only. No bundled provider URL is required. A provider registration must not imply endorsement, availability, legality, or playback compatibility. The user may disable/remove registrations; no add-on URL should be fetched in the background unless the user invokes a feature that needs it.

## 7. Risks and decisions to close before implementation

1. **Build baseline:** No Android toolchain is installed. Restore the build environment and record versions before generating project files.
2. **Direct HTTP vs torrent transport:** MVP recommendation is direct HTTPS/HTTP playback only, with no torrent client. Decide this explicitly; Torrentio manifest support does not decide it for us.
3. **Plavio HD:** Current manifest/schema remain unverified; require a repeatable validation before listing it as compatible.
4. **TMDB credentials and policy:** No credentials supplied. Select a compliant key distribution approach and review TMDB attribution/usage terms before release.
5. **OpenSubtitles REST credentials:** Prefer the official add-on for MVP. A direct REST client needs approved application credentials, user authentication/download flow decisions and privacy treatment.
6. **Identity mapping:** Define the canonical content ID model and tests that map TMDB results to add-on-supported IDs; do not guess prefixes.
7. **Provider trust/privacy:** Add-on servers receive resource identifiers and request metadata. Explain this to users; avoid attaching app account tokens, TMDB tokens, or arbitrary headers to provider requests.
8. **TV target matrix:** Identify the Android TV versions and hardware to support, then test D-pad navigation, network edge cases, subtitle rendering and codecs on those devices.

## 8. Sources

All provider claims above are qualified by source and validation status. The main primary sources are:

- [Stremio add-on protocol](https://github.com/Stremio/stremio-addon-sdk/blob/master/docs/protocol.md)
- [Stremio manifest specification](https://github.com/Stremio/stremio-addon-sdk/blob/master/docs/api/responses/manifest.md)
- [Torrentio live manifest](https://torrentio.strem.fun/manifest.json)
- [OpenSubtitles v3 in Stremio's official add-on registry](https://github.com/Stremio/stremio-official-addons/blob/master/index.json)
- [Stremio OpenSubtitles v3 migration note](https://blog.stremio.com/opensubtitles-addon-fixed/)
- [OpenSubtitles.com API docs](https://opensubtitles.stoplight.io/docs/opensubtitles-api/e3750fd63a100-getting-started)
- [TMDB authentication](https://developer.themoviedb.org/docs/authentication-application), [search/details](https://developer.themoviedb.org/docs/search-and-query-for-details), and [finding data](https://developer.themoviedb.org/docs/finding-data)
- [Android TV Compose guidance](https://developer.android.com/training/tv/playback/compose)
- [Media3 supported formats](https://developer.android.com/media/media3/exoplayer/supported-formats)
- [Plavio HD public compatibility claim (unverified)](https://github.com/Viren070/AIOStreams/issues/1512)
