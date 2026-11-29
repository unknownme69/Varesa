# Varesa Discovery and Media Rights Policy

**Status:** Approved product policy for Phase 2 discovery work.

**Authority:** This document governs discovery ratios, provenance, source approval, attribution, and media use. `VARESA_SPECIFICATION.md` remains authoritative for the complete product requirements. If implementation details conflict with either document, stop and resolve the conflict before changing behavior.

## 1. Content composition

These ratios apply to generated discovery sequences:

- 95% anime and 5% Genshin Impact.
- Within the anime portion, 90% verified external/non-AI content and 10% verified AI-generated content. AI-generated anime must never exceed 10% of anime content.
- Apply the ratios to automatic Discover feeds, automatic widgets, and the automatic portion of mixed feeds.
- Do not force discovery ratios onto user-directed search results, Saved-only widgets, or manually curated collections.

Use deterministic rolling quotas over generated feed sequences. A complete 20-item slate targets 19 anime items and 1 Genshin item. Apply the 90/10 anime split across the rolling anime sequence; the exact count in a single 19-anime portion may round, but must converge to 9 verified external/non-AI anime items for each verified AI-generated anime item. Persist quota state consistently for each generated feed sequence, including widget refresh sequences.

AI provenance has three values: `AI`, `NOT_AI`, and `UNKNOWN`. `UNKNOWN` is not verified external/non-AI content and cannot satisfy the 90% external quota. Never infer AI status from image appearance alone. Use source-supplied provenance or documented human verification.

Never fabricate or substitute content to fill a quota. If one or more eligible pools are insufficient, return a partial feed and record which pool or eligibility rule caused the shortfall. Do not silently change the ratio or label an unverified item as eligible.

## 2. Content entities and media assets

One content entity may own multiple media assets. The model must not treat a title's cover as its only media. Supported asset categories include:

- Posters and covers.
- Illustrations and promotional artwork.
- Wallpapers.
- Screenshots and anime scenes.
- Video thumbnails and external video links.

Each asset must retain its own provider/source identity, canonical source reference, creator or credit information, licence information, provenance, retrieval timestamp, and explicit permissions. Missing values must be represented as unknown; they must not be invented or copied from a related asset.

AI provenance is explicit per asset: `AI`, `NOT_AI`, or `UNKNOWN`. Do not infer it from visual appearance, file name, or subject matter.

Keep content identity separate from asset identity. A title may have assets from multiple providers, and duplicate detection must not collapse distinct illustrations or screenshots belonging to the same title. Cross-provider title matches should retain the original provider IDs and record the evidence/confidence for any mapping.

## 3. Source approval matrix

| Provider | Decision | Conditions and limitations |
|---|---|---|
| Kitsu | Retain existing metadata integration. | Review image rights separately. API availability or a returned image URL does not grant image reuse, caching, offline, or redistribution rights. |
| Wikimedia Commons | First candidate for rights-verified media. | Validate each asset's licence, creator/credit, source page, and all attribution/share-alike requirements. Exclude assets whose required rights metadata cannot be verified. |
| TMDB | Candidate for metadata/artwork. | Review credentials, required attribution, applicable terms, and image-use rights before enabling an adapter or cache. |
| YouTube Data API | Deferred. | Complete API policy and data-aggregation review before integration. Preserve the exact search query `anime`; never append genres, titles, character names, or other terms. |
| AniList | No integration without written compatibility approval. | Do not assume Varesa's discovery use fits AniList's terms. Do not bulk collect or hoard API data. |
| Jikan public API | Prohibited for this project. | Do not use the discontinued public service or treat an old endpoint/tutorial as current approval. |
| HoYoverse official media | No caching or redistribution without applicable permission. | Do not scrape or copy official artwork, screenshots, promotional material, or video assets without rights that specifically permit the intended use. |
| Fan art | Only when creator permission or a suitable licence is established. | Preserve creator credit and source. Public posting or a reachable URL is not permission to republish, cache, or redistribute. |

Provider approval covers only the provider/API relationship. It does not automatically establish rights to each image, video, or other third-party work returned by that provider.

## 4. Permission and use distinctions

Record and enforce permissions independently for each asset. These uses are separate and permission for one must never be assumed to imply permission for another:

1. Retrieving metadata from a provider.
2. Displaying remotely hosted media in the app.
3. Temporary in-memory media caching.
4. Persistent disk caching, including Coil or app-managed cache.
5. Persisting a bitmap for a widget.
6. Downloading media for offline use.
7. Redistributing or republishing media.

An asset with unknown or unverified rights is ineligible for display and persistence until reviewed. In particular, a URL being accessible, a provider API returning it, or a creator posting it publicly does not establish permission for the uses above.

## 5. Provider reliability and isolation

Every provider adapter must define and test its own:

- Pagination cursor and page-size rules. Use the provider's native offset, page number, continuation token, or page token. **There is no global offset pagination.**
- Rate-limit handling, including provider headers, backoff, and `Retry-After` where available.
- Retry classification and bounded retry limits.
- Cache expiry, retention, and deletion rules, including any provider-specific restrictions.
- Attribution requirements and presentation data.
- Permitted-use capabilities for display, memory cache, disk cache, widget persistence, offline download, and redistribution.
- Error and empty-result behavior.

Failure, throttling, or an empty result from one provider must not erase successful results from another provider. Return source-scoped status and partial results where possible. Do not advance one provider's cursor based on another provider's result count.

## 6. YouTube query requirement

Every YouTube search request generated by Varesa must use the exact query `anime`. Do not append genres, title names, character names, Genshin, or other terms. Any future UI or source adapter must preserve this invariant and must separately satisfy YouTube attribution, data retention, playback, and aggregation policies before displaying API data.
