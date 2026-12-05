# Storage Optimization & TV Storage Dashboard

## 1. Visual Breakdown & Low-Space Alerts (`ui/src/shared/kotlin/com/tmplayer/ui/components/FreeUpSpace.kt`)

- Enhanced `StorageOverview` with explicit per-category breakdown rows alongside the radial storage chart using real disk measurements (`Downloads`, `Watch cache`, `Artwork`, `Database & app`, `Free space`) paired with matching palette colors (`storagePartColor`) and localized labels (`storagePartName`).
- Added a high-visibility low-space warning banner (`notifyLowStorageBody`) surfaced when free device storage falls below safe streaming thresholds.

---

## 2. Quick Cache Management (`app/src/main/java/com/tmplayer/ui/downloads/DownloadsScreen.kt`)

- Added direct one-click actions in `DownloadsScreen`'s `StorageSummary` panel (`onClearWatchCache`, `onClearArtworkCache`, backed by `downloads.clear_watch_cache` and `downloads.clear_artwork_cache`) so phone and Android TV users can immediately reclaim temporary cache space without risking permanent offline downloads.
- Preserved ownership and in-use guards (`LocalDownloads`, active `OfflineDownloads` holds, active playback holds in `WatchCache`) so incomplete cleanup never deletes offline Downloads or actively buffered files.

---

## 3. Configurable Buffer Space Tiers (`core/src/pureMain/kotlin/com/tmplayer/player/DownloadWindow.kt`)

- Expanded `LowStorageWindow.BYTE_LIMITS` per-stream window options across `64 MB`, `128 MB`, `200 MB`, `512 MB`, `1024 MB`, and `2048 MB` (`DownloadWindowTest`), feeding both Low Storage mode and the time-based Rolling Buffer ceiling in `SettingsScreen` and `PlayerActivity`.
