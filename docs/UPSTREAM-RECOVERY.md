# Upstream Recovery and Integration Audit

- **Primary repository (`Veylora.App`)**: branch `feature/ott-home-upstream-sync` (commit `425442338b59ef6358687f02eba0a01ac32b8ed3`; baseline `main` untouched at `b1490d5c2effb5af67a7bf5238dc0e84e4213b6a`).
- **Original upstream (`TMPlayer`)**: branch `main` at `92ef528dbb5c2576f3305baf6bea6fb4bf9fa7a6`.
- **Common ancestor**: `b4e93bf957e7368c82997ef8008ddcd9988374bd` (`127` fork-only vs `1,562` upstream-only ancestry commits).
- **Additional references audited**:
  - `NuvioMobile` (`cmp-rewrite`): `HomeCatalogDefinitions.kt`, `HomeCatalogSettingsRepository.kt`, `HomeCatalogSection.kt`, `HomePosterCard.kt`, `CollectionManagementScreen.kt`, `CollectionCatalogResolver.kt`, `CatalogScreen.kt`, `NightModeAudioProcessor.kt`, `PlaybackAudioSettings.kt`, `PlayerEngine.android.kt`.
  - `Telegram-Stremio-master`: `auto_catalog.py`, `api_routes.py`, `stremio_routes.py`, `custom_catalogs.html`.
  - `Stremio - Freedom to Stream.mhtml`: board rows & Movie/Series shelf arrangement.
- **Application identity & signing preserved**: `applicationId = "app.veylora.player"`, `keystore.properties` + `veylora-release.jks` preserved intact. `local.properties` (`TG_API_ID`, `TG_API_HASH`, `TMDB_API_KEY`, `OMDB_API_KEY`) is absent in the checkout; `TG_API_ID` + `TG_API_HASH` exist in `C:\Users\Pvs Sivananda\Documents\MEGA\local.properties` outside the repo, while `TMDB_API_KEY` / `OMDB_API_KEY` are optional at build time or provided by the user in Settings (never fabricated).

---

## Feature & Gap Audit Matrix

| Area | Upstream TMPlayer State | Current Veylora State | Status & Action |
|---|---|---|---|
| **Sync & Profiles** | `SyncDocument` v3, `ResumeSync`, `SyncChannelScreen`, `AccountStore`, `Backup.kt` | v3 sync, TorBox isolation (`MediaIdentity.TorBox`), Windows `OkioStorage` DataStore atomic write | **Extend to v4**: sync catalog order/hidden/preferences & portable custom collections with timestamps & tombstones; preserve TorBox/private account boundaries; remove all API secrets/paths |
| **External Players & >4 GB Files** | `LoopbackStream`, `ReadArbiter`, `RecoveringCastSource`, `ExternalPlayRouter`, `ExternalStreams`, `ExternalChooserSheet`, `InstalledPlayers`, `PlayerChoice`, `ExternalSubtitleFile` | Only ZIP archives use `ExternalLoopbackServer`; plain Telegram MKVs & local files use `FileProvider` `content://` (broken on partial/sparse >4 GB files -> audio only/black screen); no default-player router | **Recover & upgrade**: integrate `LoopbackStream` + `ReadArbiter` + `ExternalPlayRouter` + `InstalledPlayers` + `ExternalChooserSheet` + `ExternalSubtitleFile` so >4 GB streams/partial/complete files hand off cleanly |
| **Telegram Stall Recovery** | `StalledSheet`, `FileDatacenter`, `StartFailures`, `OpeningStall` + flood wait remaining | `tryOpeningAgain()` / `retryPlayback()` did not refresh expired `fileId`/message reference or restart `watchOpening()` cleanly; `StalledSheet` missing | **Recover & fix**: integrate `StalledSheet`, `FileDatacenter`, `StartFailures`; refresh TDLib file references & cancel stalled downloads on Retry; keep Download First, Lighter Copy, External App, Back |
| **ZIP Archives & Grouping** | `ZipArchive`, `ZippedVideos`, `MediaText.looksLikeVideoArchive`, `MediaMapper` mapping `.zip`/`.zip.001` as playable `MediaItem` | `SplitZip` (`.z01`+`.zip`) & `ZipEntries` (single entry only); ZIPs sidelined to bottom `"ZIP archives"` footer; no multi-file ZIP inspection, no MKV+ZIP multi-version grouping | **Recover & expand**: index video-sized `.zip`/split archives as first-class titles, inspect multi-video ZIP entries (`Versions`/`Episodes`/`Multipart`/`Unrelated`), add `LogicalMediaGrouper` combining `.mkv`/`.mp4`/`.zip` into selectable versions with progress continuity |
| **Rolling Buffer Streaming** | `LowStorageWindow`, `LowStorageStreams`, `WatchCacheRules` | `RollingBufferCalculator` added (`15m` default) but gated behind `lowStorageMode` (OFF by default) | **Upgrade & default-on safely**: enable bounded 15-min rolling buffer by default (configurable time + byte cap + min free-space headroom + crash recovery cleanup) without hurting downloads |
| **Title & Poster Caching** | `MetadataCache` (under `cacheDir`), `OnlineMetadata` memory LRU | Dirty patch moved `answersDir` to `filesDir`, leaving `extras` (ratings, OTT providers, release dates, genres) & `logos` in evictable `cacheDir`; memory LRU cold on startup; `catalogExtras(refresh=true)` risk | **Fix thoroughly**: persist `answers`, `extras`, & `logos` in durable `filesDir` with lazy migration; warm memory on startup; fix Movie/Series key separation & avoid redundant lookups |
| **Night Mode Audio** | Boolean `night` toggle in `VolumeBoostProcessor` | Legacy boolean `night_mode` in `VolumeBoostProcessor` | **Upgrade with NuvioMobile**: implement `NightModeAudioProcessor` (`Off`, `Light`, `Medium`, `Strong` soft-knee upward compressor + dialogue lift + noise floor fade + `PeakLimiter`), persist setting, skip on external players, separate from Visual Night Theme |
| **Home, Categories & Catalogs** | Hero carousel, Continue, Recently Added, Starred chats, `HomeOrder` | OTT Home (`DiscoveryHeroCarousel`, `MyContentSection`, genres, Top 10, Favorites) + initial `Catalogs` (`Language` 12, `Smart` 2, `OTT` 11, `Custom`) | **Complete & unify**: add `Featured Movies`/`Series`, Stremio Movie/Series shelves, dedicated `Categories` & `Collections` screens, Nuvio-styled `HomePosterCard` & shelves, genres+runtime+Play/Info in Hero, consistent Light/Dark/Night/System themes & full 9-item navigation |

---

## Local vs Synchronized Data Breakdown

- **Synchronized (`SyncDocument` v4 via Saved Messages, compressed, no secrets)**:
  - `ResumeRecord` progress (Telegram & `MediaIdentity.TorBox`), `WatchedRecord`, `WatchLaterRecord`, `NamedLists`, `favourites`, `bookmarks`, `videoCorrections` (manual title/poster choices), **Catalog preferences** (enabled, hidden, Movie/Series order, sorts, region, minimum rating) & **portable Custom Collections** (excluding local file paths and third-party private chat references).
- **Local Device Only (Never Synced)**:
  - API keys (`TMDB_API_KEY`, `TG_API_ID`, `TG_API_HASH`, `OMDB_API_KEY`, TorBox API token), TDLib session DB, `download_root` paths, cached media temp files, hardware decoder verdicts, app/kids locks (`app_pin`), UI onboarding hints, local derived `catalog_index`.
