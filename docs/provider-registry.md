# Provider registry — product and data contract

## Objective

Allow a user to add a Stremio-compatible provider by entering/pasting its complete manifest URL in the Android TV app. Validate the manifest, show what it declares, and persist the registration. The current app shows three source-verified suggested manifest URLs as optional install actions; none is auto-installed or enabled. Users may also enter any other manifest URL. This does not execute provider code.

## TV flow

1. **Providers → Add provider.** Provide an editable URL field that works with both Android TV IME and clipboard paste. Use a clear D-pad focus order and visible focus indication.
2. **Validate.** Fetch only the submitted manifest URL. Show loading, timeout, HTTP failure, malformed JSON, invalid-manifest and success states distinctly.
3. **Review.** Display manifest `name`, `description`, `id`, `version`, supported resources, types, ID prefixes when declared, and any configurable hint. These are untrusted remote claims. Clearly state that a manifest does not prove that streams exist or will play.
4. **Save/enable.** Persist after explicit user confirmation. Validation must not silently install/enable a provider.
5. **Manage.** List registrations with enabled state and last validation status/time; allow revalidation, disable, and remove. Preserve a registration after a temporary provider outage; do not treat network failure as permanent invalidity.

## Minimum persisted model

Persist these fields using Room (schema names can be refined during implementation):

| Field | Purpose |
|---|---|
| `providerId` | App-generated stable primary key; do not rely on remote manifest ID as unique |
| `manifestUrl` | Full user-supplied URL, including configured path/query if present |
| `manifestId`, `name`, `description`, `version` | Last successfully parsed manifest identity |
| `resources`, `types`, `idPrefixes` | Parsed capability snapshot used to gate requests |
| `enabled` | User's current on/off selection |
| `lastValidatedAt` | Timestamp of most recent success/failure |
| `validationStatus` | `unknown`, `valid`, `network_error`, `http_error`, or `invalid_manifest` |
| `validationMessage` | Sanitized, bounded, user-readable diagnostic; never raw response dumps |

Treat stored manifest capability fields as a cache. Revalidation can change a manifest's declarations; gate each resource request against the latest known capability snapshot and safely handle server-side changes.

## URL and network policy

- Accept only absolute `https` URLs in production. Reject unsupported schemes, empty hosts, embedded username/password, fragments, malformed encodings and non-HTTP transports. Do not guess or append `/manifest.json`; accept the exact manifest URL the user provides.
- Keep any local/insecure HTTP test exception debug-only and out of release builds. Do not enable app-wide cleartext traffic for convenience.
- Do not add an arbitrary Authorization header, TMDB key, OpenSubtitles key, app session token or cookies to provider requests. No cross-provider credential sharing.
- Apply connection/read timeouts, bounded response body size, JSON content-type/schema checks, and redirect limits. Make redirect handling explicit; do not follow a redirect to a non-HTTPS endpoint. Avoid unbounded retries.
- Do not log full manifest URLs: a configured URL path/query may embed a provider token. Redact query and sensitive path segments from logs and user diagnostics.
- Treat descriptions, logos, stream names, subtitle URLs and all returned content as remote untrusted input. Render text safely, bound strings/lists, validate stream and subtitle URLs, and never execute remote code or HTML.
- A manifest can disclose what the user is requesting to a third-party server. Explain that provider privacy boundary in onboarding/settings. Only issue provider calls when the user invokes search/detail/playback or another feature that needs them.
- Do not use `manifest.id` as a trusted primary key, hostname allowlist, or security identity. Duplicate IDs from different URLs must remain distinct user registrations.

## Manifest processing and request routing

- Require a parseable JSON manifest with non-empty `id`, `name`, `version`, `resources`, and `types` consistent with the Stremio manifest contract. Validate the resource forms (string or object), supported resource names, resource-specific types/prefixes and catalogs. Keep forward-compatible optional fields while rejecting malformed required structure.
- Request only resources the manifest actually declares and only for declared content types/ID prefixes. Treat catalog resources separately from item resources as described in the Stremio protocol.
- Construct resource paths from encoded path segments and parameters; never concatenate raw title text into a URL. Respect documented optional extra arguments without logging potentially sensitive values.
- Parse the response according to its resource shape (catalog/meta/stream/subtitles); cap result counts and string sizes. Skip invalid individual results with diagnostics rather than crashing the whole screen.
- Providers are independent: a subtitle-only add-on is not a catalog source; a stream-only provider need not have catalogs or metadata.
- A returned stream is playable only after transport validation. The MVP accepts direct HTTPS/HTTP media URLs supported by Media3. Reject/defer torrent info hashes, magnet URIs, unsupported proprietary schemes, and unknown stream representations with an actionable “unsupported source type” result.
- Stream URLs may have their own headers or expiration behavior. Do not persist them as durable provider configuration. If future support is needed, define allowed header handling, expiry, redirect and credential semantics separately.

## Acceptance criteria for MVP

- The user can add a valid manifest URL without a keyboard-only requirement (paste and D-pad/IME both work).
- Valid provider identity/capability summary is shown before saving.
- Invalid scheme, unreachable server, non-2xx response, malformed JSON, oversized response, invalid required fields, and unsupported manifest declaration each show distinct recoverable UI feedback.
- Saved providers survive app restart; user can toggle, revalidate, and remove them.
- Adding the same URL twice is prevented or prompts the user; the same remote manifest ID at two distinct URLs does not collide.
- Resource calls are gated by declared capability and supported content ID.
- No app secrets are sent to the provider; full potentially credential-bearing URLs are redacted from logs.
- A provider returning only `infoHash` does not cause player launch/crash; it is shown as unsupported in the MVP.

## Audit fixtures (not defaults)

No provider URL is auto-installed. The app's suggested URLs are Torrentio, the directly fetched current PlavioHD manifest, and OpenSubtitles v3; they are fetched and parsed live on explicit user install. The suggested list is convenience UI, not a guarantee of service availability, playback, source authorization or legal status.
