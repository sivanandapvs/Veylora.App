# TMPlayer Upstream Audit (`Veylora.App`)

- **Upstream repository:** `C:\Users\Pvs Sivananda\Documents\GitHub\TMPlayer` (`main` at `92ef528db`)
- **Veylora baseline (`main`):** `b1490d5c2effb5af67a7bf5238dc0e84e4213b6a` (left untouched)
- **Common ancestor:** `b4e93bf957e7368c82997ef8008ddcd9988374bd`
- **Active integration branch:** `feature/ott-home-upstream-sync` (`31d8b0f7`)
- **Additional branches inspected:**
  - `origin/ci/windows-android-only` (`9e8e68ef`): 2 CI commits ahead of its fork point; `main` already incorporates the Android/Windows CI workflow scope (`desktop-check.yml`, `e307d3aa`).
  - `origin/webapp-solid` (`fef7548ac`): ancestor of `main` (mobile/desktop integration supersedes this snapshot).
- **Application ID preserved:** `app.veylora.player` (`app/build.gradle.kts`)

---

## Feature Comparison Matrix

| Feature | Original TMPlayer | Veylora (`feature/ott-home-upstream-sync`) | Status | Required action |
|---|---|---|---|---|
| Cross-device sync | `SyncDocument`, `ResumeSync`, `SyncChannelScreen`, account-owned `AccountStore` / `AccountSwitcher`, `ListsStore`, `BookmarkStore` | Integrated v3 gzip Saved Messages document sync (`ResumeSync`, `SyncDocument`, `SyncDestinations`, `SyncScheduler`, `SyncChannelScreen`) while preserving `MediaIdentity.TorBox` boundaries (`AccountKeys`, `AccountScopedDataStore`) + Windows atomic `OkioStorage` DataStore & `CrashExits` fixes (`9b475de3`) | Already integrated | Done in code; live multi-device E2E verification with signed-in Android phone + TV hardware recommended |
| Resume playback | Timestamp-merged progress, watched history, Watch Later, collections | Shared history & resume across Telegram, TorBox cloud, and offline Downloads using `ResumeRecord.progressKey`, aggregate multi-part tracking (`aggregatePartProgress`), and race-free track carry-over (`9b475de3`, `9831fcdc`) | Already integrated | Done; verified in `SyncDocumentTest` and `MultiPartPlaybackTest` |
| Night Mode | Android `AppNightMode` (`UiModeManager` on API 31+), audio compression | Distinct shared `TmSchemes.Night` palette, `LiquidAmoled`, Pure Black toggle, localized labels (`en.json`), interactive 5-preset `AppearancePreview`, `SyncSystemBars()`, and player Night Mode toggle (`31d8b0f7`) | Modified implementation | Done; extended upstream resource bridge with OTT live theme preview & edge-to-edge sync |
| Backup and restore | Local backup + `SavedMessagesBackup`, `BackupActions` | Integrated `SavedMessagesBackup`, `Backup.kt` covering all preferences including rolling buffer settings, `AccountScopedDataStore`, and restore flow (`9b475de3`, `9ff94576`) | Already integrated | Done; verified via `BackupCoverageTest` and `BackupTest` |
| Account management | Multi-profile picker, PIN unlock, connected devices, TDLib sessions | Integrated `AccountStore`, `AccountSwitcher`, `ProfilePicker`, `ProfileUnlock`, unified phone `ProfilePopover` and TV `TvTopBar` account menu with Telegram + TorBox status & shortcuts (`9b475de3`, `31d8b0f7`) | Already integrated | Done; Telegram session & QR auth preserved |
| Multi-part playback | `SeriesShelf`, `EpisodeNeighbours` (`Part`/`pt`/`Disc`/`CD`) | Extended `EpisodeSteps` across Telegram, TorBox `(source, transferId)`, and offline Downloads; enabled `autoplayNext`, `watchEpisodes()`, `startResumeHeartbeat()`, and track continuity for TorBox & multi-part films (`9831fcdc`) | Already integrated | Done; verified via `EpisodeStepsTest` and `MultiPartPlaybackTest` |
| External player | Standard URI handoff in `ExternalPlayer` | Added loopback HTTP Range 206 `ExternalLoopbackServer` on `127.0.0.1` for >4 GB files, split `.z01`..`.zip` stored entries (`SplitZip`, `ZipEntries`), TorBox cloud streams, 64-bit `ZipHandoffProvider.openAssetFile`, and decoder-failure handoff (`cf975ceb`) | Modified implementation | Done in code (`ExternalLoopbackAndZipHandoffTest`, `SplitZipTest`); verify external VLC/MX Player playback on physical device |
| Storage management | `StorageChart`, `WatchCache`, `LowStorageOffers`, cache limits | Added TV `StorageOverview` category breakdown & low-space banner (`FreeUpSpace.kt`), one-click Watch/Artwork cache clears (`DownloadsScreen`), expanded `LowStorageWindow.BYTE_LIMITS` (`64 MB..2 GB`), and time-based Rolling Buffer (`9ff94576`) | Modified implementation | Done; verified via `DownloadWindowTest`, `StorageChartTest`, and `StorageChartRenderTest` |
| Home screen | Hero carousel, Continue Watching, Recently Added, Starred chat rows | Preserved original Home hero, shelves & TV focus architecture; added `DiscoveryHeroCarousel` fallback, `MyContentSection` (8 live provider-aware collections), 12 localized TMDB genre cards, switchable Top 10 (`All`/`Movies`/`TV Shows`), `Recommended for You`, `YourFavoritesSection`, and Desktop `My Content` (`d4b496c4`) | Modified implementation | Done; verified via `HomeCollectionsTest`, `HomeFeaturedFallbackTest`, `FeaturedCarouselRenderTest` |
| Telegram | TDLib auth, QR login, proxy settings, chat/media browser | All TDLib authentication, QR flow, proxies, chats, folders, search, and playback preserved untouched | Already integrated | Maintained across all upstream ports |
| TorBox | Not present upstream | Preserved Torrents/Usenet/Web sources, `TorBoxCredentials`, `TorBoxHomeViewModel`, `MediaIdentity.TorBox`, unified Home shelves, My Content `TorBox Library` card/browser, and redesigned `TorBoxActivity` with Veylora OTT tokens (`9b475de3`, `d4b496c4`, `31d8b0f7`) | Modified implementation | Done; zero dummy Telegram IDs fabricated |

---

## Protected Veylora Functionality & Architecture Notes

1. **Provider Isolation**: `MediaIdentity.Telegram(chatId, messageId, fileId)` and `MediaIdentity.TorBox(source, transferId, fileId)` remain strictly separated across Home shelves, `HomeCollections`, `ResumeRecord.progressKey`, `EpisodeSteps`, and cross-device sync (`SyncDestinations` resolves against connected accounts without syncing API keys, tokens, or signed URLs).
2. **Upstream Port Highlights**:
   - Ported upstream v3 sync & profile ownership (`47fa6174d`, `8b440f5f6`, `0c3e2c9f5`, `fbd8a595d`) with Windows `OkioStorage` atomic write compatibility (`SafeDataStore.kt`, `CrashExits.kt`).
   - Retained standalone ZIP64 / split `.z01` archive reader (`SplitZip.kt`, `ZipEntries.kt`) rather than regressing to 32-bit offsets.
   - Kept Veylora metadata pipeline (TMDB, IMDb/OMDb ratings, TVmaze, AniList, manual poster picker, localized artwork) intact alongside TMDB Discovery APIs.
   - Preserved custom FFmpeg (`nextlib`) hook (`build/media3ext/nextlib-media3ext-<version>-tm2.aar` optional override, falling back cleanly to Maven Central `nextlib`), Windows desktop module (`desktop/`), and `app.veylora.player` application ID.
