# Veylora Upstream Integration Report

**Branch:** `feature/ott-home-upstream-sync`  
**Package ID:** `app.veylora.player`  
**Upstream Baseline:** `TMPlayer` `main` (`92ef528db`) vs Veylora `main` (`b1490d5c`), common ancestor `b4e93bf95`.

---

## Summary of Delivered Commits (`feature/ott-home-upstream-sync`)

1. **`9b475de3` — Cross-Device Sync, Multi-Account Profiles & Windows Persistence**
   - Ported v3 compressed Saved Messages document sync (`SyncDocument`, `ResumeSync`, `SyncDestinations`, `SyncScheduler`, `SyncStatus`, `SyncChannelScreen`), named lists (`Lists`, `ListsStore`), bookmarks (`BookmarkStore`), and `SavedMessagesBackup`.
   - Added multi-profile storage & lifecycle (`AccountStore`, `AccountSwitcher`, `ProfilePicker`, `ProfileUnlock`, `AccountScopedDataStore`, `AccountKeys`) with strict `MediaIdentity.TorBox` vs Telegram separation and no secret leakage in sync payloads.
   - Fixed Windows DataStore `OkioStorage` atomic write contention (`SafeDataStore.kt`, `CrashExits.kt`) and `FakeTreeProvider` `ENOSPC` handling.

2. **`cf975ceb` — Split ZIP / >4 GB External Player Handoff**
   - Extended `SplitZip` and `ZipEntries` with `.z01`/`.z02`/`.zip` multi-disk archive support and 64-bit bounds validation.
   - Added `ExternalLoopbackServer` (loopback `CastServer` on `127.0.0.1` serving HTTP `Range` 206 streams) and updated `ZipHandoffProvider.openAssetFile`, `ExternalPlayer`, and `PlayerActivity` to hand off >4 GB files, split ZIPs, TorBox streams, and decoder-fallback URLs cleanly.

3. **`9831fcdc` — Sequential Multi-Part Playback & Track Continuity**
   - Extended `EpisodeSteps` (`EpisodeNeighbours` matching `Part`/`pt`/`Disc`/`CD`) across Telegram, TorBox `(source, transferId)`, and offline Downloads, plus `partsOf` and `aggregatePartProgress`.
   - Wired `PlayerActivity` `MediaIdentity.TorBox` intent delegation to `cloudIntent`, enabled `watchEpisodes()` / `startResumeHeartbeat()` / `autoplayNext` / per-series `trackChoice`, and preserved track selection cleanly across parts.

4. **`9ff94576` — TV Storage Dashboard & Time-Based Rolling Buffer**
   - Expanded `StorageOverview` in `FreeUpSpace.kt` with per-category breakdown rows and low-space alert banner, and added Watch & Artwork cache clear buttons in `DownloadsScreen`.
   - Introduced `RollingBufferStrategy` (`Conservative`, `Balanced`, `Aggressive`), `RollingBufferCalculator`, `RollingLoadPlan` (`15 min` default forward buffer, `3 s` startup buffer, auto-clean toggle), expanded `LowStorageWindow.BYTE_LIMITS` (`64 MB..2048 MB`), and wired dynamic buffering into `SettingsStore`, `Backup`, `AccountKeys`, `SettingsScreen`, and `PlayerActivity`.

5. **`d4b496c4` — Restored & Enhanced OTT Home Screen**
   - Added `HomeCollections.buildMyContent` (`core/src/pureMain`), `MyContentSection`, `YourFavoritesSection`, `CollectionEntriesOverlay` (`HomeSections.kt`), `ContinueCardArt` provider indicators, `DiscoveryHeroCarousel` TMDB fallback, switchable Top 10 (`All`/`Movies`/`TV Shows`), 12 stylized TMDB genre cards, `Recommended for You`, separator typography fix (`·`), and Desktop `My Content` parity (`desktop/src/main/kotlin/com/tmplayer/desktop/ui/Home.kt`).

6. **`31d8b0f7` — App-Wide OTT Theme Standardization, Night Preview & Profile Hub**
   - Audited UI dialogs/activities and redesigned `TorBoxActivity` with Veylora OTT tokens (`Tone`, `Corner`, `TmButton`, `TmSecondaryButton`, `TmAlertDialog`, `focusRing`), extracted shared `SyncSystemBars()`, localized `ThemeChoice.LiquidAmoled` strings, upgraded `AppearancePreview` with an interactive 5-preset theme preview strip, and unified Phone (`ProfilePopover`) & TV (`TvTopBar`) Profile Hub quick actions.

---

## Latest Verification Results (Executed on `feature/ott-home-upstream-sync`)

| Check Suite | Result | Notes |
|---|---|---|
| `:ui:jvmTest` | **Passed** (`213 tests, 0 failures, 0 skipped` across 35 suites) | Executed offline after final UI/theme edits |
| `:app:testDebugUnitTest` | **Passed** (`435 tests, 0 failures, 4 skipped` across 86 suites) | All 4 skipped cases are existing tests in `CuelessMatroskaSeekTest` |
| `:desktop:compileKotlin` | **Passed** | `:desktop:test` not runnable offline due to uncached `org.jetbrains.compose.ui:ui-test-junit4:1.12.2` |
| `:core:jvmTest` | `2,199 tests, 5 failed, 18 skipped` | 4 Windows unprivileged symlink failures (`WatchCacheRulesTest` x1, `CacheDirRenameTest` x3) + 1 load-contention timing check (`ScaleCpuTest`, which passed in isolated rerun in 32s) |
| `:app:assembleDebug` | **Passed** | Output: `app/build/outputs/apk/debug/app-debug.apk` (`97,339,471 bytes`, SHA-256 `5C9954E1F103A5FB2AC74B5346E59E649E8C6C6D752A3D8A983F806054793EA7`) |
| `:app:assembleRelease` | **APK Produced & Signed** | `:app:lintVitalRelease`, R8 minification, packaging & v1/v2 `apksigner` verification passed (`app/build/outputs/apk/release/app-release.apk`, `61,244,552 bytes`, SHA-256 `07A431568F01FA7893FCCE1783A5B72B6D0296674257DB72F29A9CC1E13F3029`). Downstream task `:app:uploadSentryProguardMappingsRelease` failed because of unquoted spaces in `C:\Users\Pvs Sivananda` / offline network. |

### Release Environment Notes
- `keystore.properties` is present and valid (v1/v2 signature verified with `apksigner`).
- `local.properties` and `build/media3ext/nextlib-media3ext-*-tm2.aar` are absent in this checkout; therefore `TG_API_ID`/`TG_API_HASH`/provider BuildConfig keys default to empty and FFmpeg falls back to Maven Central `nextlib`.
- Pre-existing APKs were backed up under `Build-Output/backup-pre-update/` prior to rebuilding.
