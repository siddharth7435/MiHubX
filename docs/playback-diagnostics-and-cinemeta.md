# Playback diagnostics and Cinemeta

## Why the playback list was empty

Stream requests are made only to **enabled** installed add-ons whose validated manifest advertises the `stream` resource for the selected content type and content ID. IDs are generally IMDb IDs (with a TMDB-prefixed fallback); series IDs also include season and episode. A manifest that supports only catalogs/metadata is not queried for streams. Previously, request exceptions were silently converted to empty lists, and the UI displayed a torrent-only explanation even when no result had been received.

The details screen now differentiates: no enabled add-ons; no usable content ID; no enabled add-on manifest compatible with the type/ID; all compatible requests failing; compatible providers returning no results; results present but only unsupported non-direct sources; and playable direct HTTP(S) results. This is a diagnosis based on declared manifest support and request outcomes, not proof that a remote service is available or that a returned media URL will play.

## Cinemeta

MiHubX offers the official `https://v3-cinemeta.strem.io/manifest.json` as an installable preset. Its manifest declares catalog and metadata-related resources (including `addon_catalog`) for movie/series discovery; it does **not** declare `stream`. Installing Cinemeta can populate metadata/catalog discovery when its live manifest and catalog endpoints respond, but cannot supply playback. Use an independent, trusted stream add-on for playback. The app does not synthesize provider responses or infer stream support from names or filenames.

Catalog requests continue to use the catalog identifiers advertised by each installed manifest. Cinemeta metadata lookups use its advertised `meta` resource for items discovered from that provider. Remote add-ons remain untrusted; only HTTPS manifest URLs are accepted.

## UI and safety

The details screen's playback area is now a distinct, high-contrast source panel showing result and direct-URL counts, an explanation of provider capability/verification boundaries, and actionable diagnostics. Provider-advertised labels/descriptions remain explicitly marked unverified. The MVP offers only direct HTTPS URLs to Media3; it does not retrieve torrents or bypass DRM.

## Verification status

`git diff --check` passes. A local Gradle build could not start in this sandbox because neither a Java executable nor `JAVA_HOME` is available. Therefore this change has **not** been compiled, tested, or packaged here. No runtime Cinemeta response, provider stream, or playback was tested during this turn. Earlier Mark III CI results are documented separately and do not validate these latest changes.
