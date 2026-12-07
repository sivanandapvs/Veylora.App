# Catalog system

Open **Catalog Settings** from Home to enable automatic catalogs, manage custom catalogs, or change movie and series shelf order in **Order and Hide**. **See All** opens a title grid with media-type filters, search, sorting, and pagination. Sort preferences are saved per catalog and media type.

## Definitions

| Group | Catalogs |
| --- | --- |
| Language | Bollywood, Hollywood, Anime, K-Drama, Bengali, South Indian, Tamil, Telugu, Malayalam, Kannada, Japanese, Korean |
| Smart | Top Rated, Latest Releases |
| OTT | Netflix, Prime Video, Hotstar, Apple TV, Hulu, HBO, JioCinema, ZEE5, SonyLIV, MX Player, Crunchyroll |
| Default | Recently Added, Popular, Featured, Trending, Telegram Library, TorBox Library, Continue Watching, Favorites |
| Custom | Profile-owned selections for Movies, Series, or Both |

Movies and series share a definition and have separate filters, order positions, hidden flags, and sort choices. The initial Home selection includes Recently Added, Popular, Latest Releases, and Top Rated. The existing Home settings control the featured carousel, resume row, original recent row, and starred chat rows.

## Classification

- Media kind comes from a matched provider when available. For indexed items with missing metadata, Veylora's existing filename and episode parser supplies the type and local title.
- Bollywood requires original Hindi and Indian country metadata. Hollywood requires original English and US country metadata. Japanese, Korean, Bengali, Tamil, Telugu, Malayalam, and Kannada match original language. Tamil, Telugu, Malayalam, and Kannada also match South Indian.
- Anime uses an AniList match or Japanese-language animation with Japanese country metadata. K-Drama uses original Korean, Korean country metadata, and the drama genre. TMDB's numeric genre IDs keep these rules stable when names are localized.
- Top Rated uses a configurable score out of ten, initially 7.0. TMDB averages follow the metadata service's vote minimum. IMDb, TVmaze, and AniList scores are used when supplied. Ranked titles are ordered by score, vote count, title, and source key.
- Latest Releases chooses the most recent date that has already occurred, using provider release dates, matched episode air dates, and the last aired episode. Invalid dates, future dates, and year-only metadata are excluded. Results are ordered by date descending, then title and source key.
- Popular uses vote count. Trending follows the TMDB weekly feed for indexed titles.
- Deduplication uses the matched provider work identity and kind where available. Playback retains the original provider's source identity. A manually separated video keeps its own identity.

## OTT availability

The initial region is **IN**. Catalog Settings accepts a two-letter ISO country code. TMDB watch-provider data includes subscription, ad-supported, free, rental, and purchase offers. Veylora uses the chosen country's listings and clears the previous region's memberships until the new region is classified.

| Catalog | Accepted aliases |
| --- | --- |
| Netflix | Netflix, Netflix Standard with Ads |
| Prime Video | Amazon Prime Video, Prime Video, Amazon Prime Video with Ads |
| Hotstar | Hotstar, Disney+ Hotstar, Disney Plus Hotstar, JioHotstar |
| Apple TV | Apple TV+, Apple TV Plus, Apple TV |
| Hulu | Hulu |
| HBO | HBO, HBO Max, Max |
| JioCinema | JioCinema, Jio Cinema |
| ZEE5 | ZEE5 |
| SonyLIV | SonyLIV, Sony LIV |
| MX Player | MX Player, Amazon MX Player |
| Crunchyroll | Crunchyroll |

Alias matching ignores case and repeated whitespace. Unknown providers, unrelated channel add-ons, and missing availability yield no OTT membership. Availability is informational and comes from TMDB and JustWatch. Playback uses an item in the connected library. [TMDB movie providers](https://developer.themoviedb.org/reference/movie-watch-providers) · [TMDB TV providers](https://developer.themoviedb.org/reference/tv-series-watch-providers)

## Storage, Sync, and Permissions

Catalog preferences (`region`, `minimumRating`, `enabled`, `hidden`, `order`, `sorts`) and the custom catalog list (`CatalogCustom`) live in Veylora's account-scoped DataStore preferences with modification timestamps and removal tombstones (`xcat_`). `SyncDocument` (v4) synchronizes both catalog preferences and custom catalogs across devices signed into the same Telegram account via `ResumeSync`, while derived index snapshots (`catalog_index`) stay device-local and rebuild cleanly offline or during metadata sync.

Owners and selected viewers use the existing Veylora profile ID paired with the Telegram user ID. Public catalogs are visible to signed-in profiles on the installation. The owner can select other signed-in profiles or restrict a catalog to themselves. Other profiles receive permitted catalog data and matched work references. The owner's source identities and saved private source records are stripped before the repository returns a shared catalog.

Members can be chosen from the indexed library or from TMDB search. Explicit TMDB references remain browsable when no playable source is connected. Catalogs accept HTTP/HTTPS TMDB-hosted artwork URLs. Deleting a catalog removes its membership settings and emits a sync removal tombstone. The underlying library media keeps its existing identity.

Exclusive mode suppresses members in selected catalog shelves, including the corresponding Home rows and their paged results. Removing the member or clearing the shelf selection restores its normal classification. General search enforces the catalog's searchable flag for both indexed and network results. Chat browsing, direct message links, and the existing activity/history views use their existing access rules.

## Sync and Home integration

Sync reads profile-owned media from Telegram listings and recent or downloaded history, plus connected TorBox inventory. It processes up to four items concurrently and reuses the metadata engine's rate limits, request locks, durable caches (`filesDir/online/metadata-answers` and `filesDir/online/metadata-durable`), and retries. An incremental sync skips unchanged successful records during the refresh window. **Sync** retries unresolved items. **Full rebuild** reclassifies the current inventory and refreshes detail metadata. A completed sync publishes additions and removals, counts, errors, and timestamp together. Cancellation discards the in-progress index. Custom membership and existing title and poster corrections are preserved.

Home renders enabled, non-hidden catalog shelves with independent movie and series order. The shared Android and desktop management and browse screens inherit the application Material theme. Focusable controls support keyboard and D-pad movement. Up and Down and the drag handle save order immediately.

## Limitations

Automatic catalogs classify the media Veylora currently indexes. They do not crawl every Telegram chat or mirror a streaming service's full catalog. Cached classifications can be used offline, but playback depends on local media or connectivity to the source. Desktop currently has no TorBox connection or playback integration.
