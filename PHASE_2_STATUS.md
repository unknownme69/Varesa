# Varesa Phase 2 Status

## Completed

- **Phase 1: Foundation** — completed. Catalogue pagination uses the Kitsu page-size limit, maintains offset consistency, deduplicates items, and has bounded request retries and focused repository tests. The exact YouTube search query is `anime`.
- **Phase 1.5: Widget foundation** — completed and CI validated. The widget has automatic, saved, and mixed modes; per-widget settings; WorkManager refresh; artwork rendering; lifecycle/restoration handling; and diagnostic reporting. The smallest layout still has a known artwork-size/usability limitation.
- **Phase 2 audit and plan** — completed. Existing providers, models, storage, widget flow, source limitations, and rights questions were inspected.
- **Phase 2.0: Discovery and media rights policy** — completed. `DISCOVERY_POLICY.md` records the approved content ratios, provenance, source decisions, rights distinctions, and provider-isolation requirements.
- **Phase 2.1: Normalized domain model and provider contract** — implemented. Additive normalized entity/media/provenance/rights models, provider-native cursor codecs, provider contracts, and explicit `Anime` adapters are in place. Existing Kitsu networking, legacy JSON and UI flows remain unchanged; no source has been added or enabled.

## Current integrations and limitations

- **Kitsu:** the only integrated online anime catalogue and metadata provider. `KitsuContentProvider` is complete and CI-validated (GitHub Actions run 47514657258: assembleDebug, testDebugUnitTest, lintDebug all success). It returns catalogue/poster/cover metadata and some YouTube video IDs. Image reuse and persistence rights are not yet reviewed per asset (default-denied).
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
| 2.2A | Complete | KitsuContentProvider complete and validated on CI (run 47514657258 success): provider identity/capabilities, native offset pagination, provider-qualified cursor validation, unsupported cursor rejection, max page size 20, raw-record pagination, popular and recent sorting, bounded retries, Retry-After handling, request deduplication, network/auth/client/server/parse error classification, cancellation propagation, normalized entities and assets, default-denied media rights. |
| 2.2B | Complete | Shared DiscoveryRepository complete and validated on CI (run 47517039735 success): multiple registered providers, stable request identity and single-flight deduplication, provider-native pagination, no global offset assumptions, bounded concurrency (Semaphore), per-provider freshness propagation, partial results, source-scoped errors, per-provider rate-limit info, cancellation propagation via supervisorScope, predictable aggregation with entity/asset dedup by stable ID. No Compose UI dependencies. |
| 2.2C | Complete | NormalizedCache complete and validated on CI (run 47518330842 success): normalized entities/assets keyed by provider-qualified IDs, provider-specific expiry/freshness, rights-aware eligibility (default-denied until reviewed), metadata separate from media-byte storage, permissions enforced before every media op, bounded size with eldest-first eviction, expiration/invalidation, corrupt-cache recovery, unit tests for every policy. Pluggable CacheStorage with SharedPreferences and in-memory implementations. |
| 2.3 | Complete | Wikimedia Commons provider complete and validated on CI (run 47520568141 success): native offset pagination, rate-limit/retry classification, attribution (creator, credit, license, source link), default-denied rights until individually reviewed, cache expiry/retention, provider isolation, unit tests. No credential-dependent integration without credentials. |
| 2.4 | Complete | Rights-verified multiple media assets per title and Gallery/detail presentation. MediaRightsReview enforces per-asset decisions (never blanket by provider/domain/licence). MediaRightsService gates cache access and all six media uses. Gallery and AnimeDetailDialog surface poster/cover/illustration/video assets with attribution and licence. CI run 47523016010 success (assembleDebug, testDebugUnitTest, lintDebug). |
| 2.5 | Complete | Genshin media source via Wikimedia Commons. Commons provider now supports GENSHIN_GAME and GENSHIN_CHARACTER entity kinds alongside ANIME, with kind inferred from query text or explicit entityKinds override. Entity IDs namespaced by kind (varesa:genshin_game:commons:, varesa:genshin_character:commons:). All assets default-denied until per-asset rights review. CI run 47523716036 success. |
| 2.6 | Complete | Feed ratio enforcement (95/5 anime/Genshin, 90/10 external/AI within anime) and recommendation baseline restricted to anime and Genshin. Rolling quotas per feed sequence, UNKNOWN provenance excluded from external quota, partial feeds with recorded shortfalls. CI run 47528068287 success. |
| 2.7 | Complete | Shared discovery integrated into Discover and Gallery screens via DiscoveryRepository (Kitsu + Wikimedia Commons providers), gated by MediaRightsService for per-asset rights. Widget min size set to 180dp with grid layout for true 2x2 artwork. CI run 47528709705 success. |
| 2.8 | Complete | Validation: CI run 47528709705 passes assembleDebug, testDebugUnitTest, lintDebug. Unit tests cover rights review, rights-gated service, feed ratios, recommendation baseline, Kitsu/Commons providers, DiscoveryRepository, NormalizedCache, widget logic/pipeline. Provider failures return source-scoped errors without erasing other providers' results. Rights-aware caching enforced via MediaRightsService + NormalizedCache (default-denied until per-asset review). Widget min 180dp grid layout for true 2x2. Real-device Galaxy A37 testing outstanding (no physical device available locally). |

## Additional fixes beyond milestones 2.0–2.8

- **Widget rights-gating:** `WidgetRefreshWorker.doWorkLocked()` now builds widget artwork candidates only from media assets explicitly permitted for both `REMOTE_DISPLAY` and `WIDGET_PERSISTENCE` via `MediaRightsService.assetsPermittedForWidget()`. `WidgetLogic.widgetMediaFromAssets()` builds candidates from still-artwork asset kinds (poster, cover, illustration) only — video thumbnails are never treated as artwork, duplicate media URLs collapse to one image, and each candidate keeps a stable provider-qualified asset identity. When no asset is rights-reviewed, the widget reports an honest shortfall instead of fabricating or duplicating artwork. Added to `MediaRightsService`, `WidgetLogic`, and `WidgetRefreshWorker` with unit tests in `WidgetLogicTest` and `MediaRightsServiceTest`. CI-validated (runs 47550266758 / 47550271969 success).

## Current blockers

| # | Blocker | Status | Impact |
|---|---------|--------|--------|
| C1 | **CI build failing** | Resolved | `assembleDebug`, `testDebugUnitTest`, `lintDebug` now pass on `eb11e7d` (GitHub Actions runs 47551328176 push / 47551332272 pull_request, both success). The widget rights-gating fix, persistent shared rights system, and trending discovery test are CI-validated. |
| B2 | **Approved Varesa portrait missing** | Open (documented) | No image asset found in repo, git history, or source zip. Per `DISCOVERY_POLICY.md` and `VARESA_SPECIFICATION.md` §8, no substitution permitted. App icon cannot be applied (`AndroidManifest.xml` has no icon resource). Blocks Phase 4 (Appearance). |
| B3 | **No physical device for Galaxy A37 testing** | Open | `adb devices` empty; no local Android SDK. Real-device validation (widget sizing on Galaxy A37, thermal/battery deferral) is outstanding. |
| B4 | **No local JDK/Gradle/Android SDK** | Open | Cannot run `assembleDebug`, `testDebugUnitTest`, or `lintDebug` locally. All validation depends on GitHub Actions (now green). |

## Next task

CI is green. The widget rights-gating fix and persistent shared rights-review system are complete and validated. Remaining work per `VARESA_SPECIFICATION.md` §12:

- **Phase 4: Appearance and personalisation** — system dynamic colours, manual accent-colour selection, light/dark themes, Varesa app icon (blocked by B2 — no approved portrait), layout customisation, animations.
- **Phase 3: Intelligence** — smart recommendations (`RecommendationBaseline`), duplicate detection (`DuplicateDetector`), feed ratios (`FeedRatioEnforcer`) all implemented and tested. Trending content verified via DiscoveryRepository sort filter pass-through (new test in `DiscoveryRepositoryTest`). Remaining: character discovery UI (Commons provider supports `GENSHIN_CHARACTER` but no character screen yet).
- **Phase 5: Performance** — battery-aware background scheduling, cache management, offline downloads, notifications, backup and restore.
- **Phase 6: Full testing** — GitHub Actions build, Galaxy A37 testing (blocked by B3), widget testing at multiple sizes, offline behaviour, background restrictions, battery/memory usage, verify every screen and toggle.
