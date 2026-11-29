# Varesa Phase 2 Status

## Completed

- **Phase 1: Foundation** — completed. Catalogue pagination uses the Kitsu page-size limit, maintains offset consistency, deduplicates items, and has bounded request retries and focused repository tests. The exact YouTube search query is `anime`.
- **Phase 1.5: Widget foundation** — completed and CI validated. The widget has automatic, saved, and mixed modes; per-widget settings; WorkManager refresh; artwork rendering; lifecycle/restoration handling; and diagnostic reporting. The smallest layout still has a known artwork-size/usability limitation.
- **Phase 2 audit and plan** — completed. Existing providers, models, storage, widget flow, source limitations, and rights questions were inspected.
- **Phase 2.0: Discovery and media rights policy** — completed. `DISCOVERY_POLICY.md` records the approved content ratios, provenance, source decisions, rights distinctions, and provider-isolation requirements.
- **Phase 2.1: Normalized domain model and provider contract** — implemented. Additive normalized entity/media/provenance/rights models, provider-native cursor codecs, provider contracts, and explicit `Anime` adapters are in place. Existing Kitsu networking, legacy JSON and UI flows remain unchanged; no source has been added or enabled.

## Current integrations and limitations

- **Kitsu:** the only integrated online anime catalogue and metadata provider. Discover, Gallery, and widget automatic discovery use it. It returns catalogue/poster/cover metadata and some YouTube video IDs. Image reuse and persistence rights are not yet reviewed per asset.
- **YouTube:** external search handoff only; the outgoing query is fixed to exactly `anime`. There is no YouTube Data API search or in-app playback integration. Existing Kitsu video IDs can provide external video links/thumbnails.
- **Widget:** Kitsu-only automatic content, plus local saved and mixed modes. The reported minimum 2×2 layout currently shows four small images. A later Phase 2 milestone will redesign for larger artwork and adaptive layouts; device/launcher sizing must be verified.
- **Genshin:** no media source has been approved or integrated. Do not claim that the 95/5 composition is implemented until a rights-verified source and feed enforcement are in place.
- **Other candidates:** Wikimedia Commons, TMDB, YouTube Data API, and AniList are not integrated. Their approval conditions are in `DISCOVERY_POLICY.md`. Jikan's public API is prohibited for this project.
- **Media/cache:** the current app model is one `Anime` record with poster/cover URLs and an optional video ID. The widget downloads and persists selected bitmaps. Per-asset rights and cache policy are not yet modeled.
- **Recommendations:** the existing Discover strip ranks only the loaded Kitsu page using overlap with genres from saved anime. It is not a multi-source or viewing-history recommendation system.

## Phase 2 milestones

| Milestone | Status | Scope |
|---|---|---|
| 2.0 | Complete | Approve and document discovery ratios, provenance, source approval, attribution, permissions, and provider reliability rules. |
| 2.1 | Complete | Normalized domain model and provider contract: content entities, multiple media assets, provenance and rights fields, provider-qualified IDs, and provider-specific cursors. |
| 2.2 | Planned | Shared discovery repository and normalized cache used by the app and widget, with request deduplication, per-provider expiry, bounded concurrency, and partial failures. |
| 2.3 | Planned | Add approved anime metadata sources and source-specific pagination, rate-limit, attribution, and failure handling. |
| 2.4 | Planned | Add rights-verified multiple media assets per title and Gallery/detail presentation. |
| 2.5 | Planned | Establish a permitted Genshin media source and integrate eligible content without scraping or unverified assets. |
| 2.6 | Planned | Enforce generated-feed ratios and provenance rules; add a recommendation baseline restricted to anime and Genshin. |
| 2.7 | Planned | Integrate shared discovery into Discover, Gallery, Videos, and widgets; redesign the widget for larger artwork and adaptive sizes. |
| 2.8 | Planned | Validate tests, lint, CI build, provider failures, rights-aware caching, widget sizes, performance, and real-device behavior. |

## Next task

**Phase 2.2, shared discovery repository and normalized cache.** Build a provider-isolated orchestration and cache layer on these contracts, with request deduplication, per-provider expiry, bounded concurrency, and partial failures.
