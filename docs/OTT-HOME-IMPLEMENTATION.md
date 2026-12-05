# Veylora OTT Home Implementation

All Home screen components build on the original `HomePane`, `HomeCarousel`, `TvHomeCarousel`, `FeaturedHero`, `HomeViewModel`, and `HomeRows` architecture while preserving real Telegram & TorBox identities across Android Phone, Android TV, and Windows Desktop.

---

## 1. Featured Hero Carousel

- **Primary Library Hero (`FeaturedCarousel` / `TvFeaturedCarousel`)**: Retains full-bleed backdrops (`EdgeBackdrop`), dynamic title logos (`TitleArt`), real facts (`featuredFactsLine` — Film/Series, year, up to 2 genres, runtime or seasons), multi-provider `MetaScoresRow` (TMDB/IMDb/RT/Metacritic), overview, Play/Resume pill, Info Details action, `CarouselDots`, auto-advance (`6_000 ms`, disabled under reduced motion or user interaction), swipe navigation, D-pad left/right page switching, shimmer placeholder (`FeaturedSkeleton`), and status bar contrast management (`StatusIconsOverArt`).
- **TMDB Discovery Hero Fallback (`DiscoveryHeroCarousel` in `HomeDiscovery.kt`)**: Automatically activates when `carouselOn` is true, `HomeRow.Recent` has no eligible local featured items, and TMDB Discovery is enabled (`AppKey` or `OwnKey`). Displays up to 5 real TMDB weekly trending titles (`DiscoveryFeed.Weekly`) with backdrop/poster artwork, readability scrims, eyebrow badge (`s.discoveryHeroEyebrow`), title, `Movie · Year · Rating/10` metadata, overview, `CarouselDots`, auto-advance/swipe/D-pad navigation, and details modal (`DiscoveryDetails`) linking directly to TMDB. Never fabricates local files or synthetic ratings.

---

## 2. My Content Collection Strip

Implemented via platform-independent aggregation in `core/src/pureMain/kotlin/com/tmplayer/data/HomeCollections.kt` (`HomeCollections.buildMyContent`) and rendered via `MyContentSection` (`HomeSections.kt`) on Android Phone/TV and `DesktopMyContentCard` (`desktop/src/main/kotlin/com/tmplayer/desktop/ui/Home.kt`) on Desktop:

| Collection | Data Source | Provider Badge | Destination |
|---|---|---|---|
| **Newly Added** | `HomeRow.Recent` (`entries + extraEntries`) | Telegram / TorBox / Unified | `RowSeeAll` paginated view |
| **Movies** | Deduplicated non-episode films across Recent, Chat rows & TorBox | Telegram / TorBox / Unified | Filtered `CollectionEntriesOverlay` (`CollectionKind.Movies`) |
| **Series** | Deduplicated grouped shows across Recent, Chat rows & TorBox | Telegram / TorBox / Unified | Filtered `CollectionEntriesOverlay` (`CollectionKind.Series`) -> `SeriesOpened` |
| **Telegram Library** | Loaded Telegram entries or non-archived chat count | Telegram | `BrowseTab.Chats` |
| **TorBox Library** | Arranged `torBoxItems` from `TorBoxHomeViewModel` | TorBox | Filtered TorBox grid overlay (with `TorBoxActivity` button) or `TorBoxActivity` |
| **Continue Watching** | Folded `continueWatching` records | Telegram / TorBox / Unified | `HistoryTab.Continue` |
| **Downloads** | Deduplicated `downloadHistory` + active queue count | On device | `DownloadsScreen` |
| **Watch Later** | Distinct `watchLater` records | Telegram / TorBox / Unified | `HistoryTab.WatchLater` |

---

## 3. TMDB Genre Collections, Top 10 This Week & Discovery Shelves

- **Top 10 This Week (`DiscoveryTopTenShelf`)**: Interactive filter pills (**All** -> `DiscoveryFeed.Weekly`, **Movies** -> `DiscoveryFeed.TrendingMovies`, **TV Shows** -> `DiscoveryFeed.TrendingShows`), large outlined ranking numerals (`1`..`10` with high-contrast stroke + backdrop cutout), TMDB rating badge (`★ x.y`), classification/year facts (`" · "` separator bug fixed), and `Browse` pagination modal (`DiscoveryBrowser`).
- **12 Localized Genre Cards (`DiscoveryGenresShelf`)**: Maps the 12 official TMDB genre IDs (`28, 12, 16, 35, 80, 18, 14, 27, 9648, 10749, 878, 53` — Action through Thriller) with localized labels via `OnlineMetadata.movieGenres()`, stylized focus-ring cards (`GenreCollectionCard`), and paginated `DiscoveryBrowser(DiscoveryFeed.Genre, genre = id)`.
- **Recommended for You (`DiscoveryRecommendedShelf`)**: Interleaves popular movies (`DiscoveryFeed.PopularMovies`) and TV shows (`DiscoveryFeed.PopularShows`), deduplicated via `HomeCollections.recommendations` against the active Top 10 set using 15-minute cached TMDB responses.
- **Continue Watching (`ContinueCardArt`) & Your Favorites (`YourFavoritesSection`)**: Unified Telegram + TorBox Continue Watching cards display poster, progress pill (`PillProgress`), remaining time badge (`TopEnd`), and provider indicator badge (`TopStart`: `TorBox` vs `Telegram`), while `YourFavoritesSection` surfaces quick access to starred channels when chats are loaded.
