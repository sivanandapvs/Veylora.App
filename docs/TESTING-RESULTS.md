# Veylora Testing Results — Sequential Verification Report

Executed after the final code/test edit (`SettingsStore.kt`, `Catalogs.kt`, `VolumeBoost.kt`, `StageBUpgradeSyncAndIdentityTest.kt`, `ZipPlannerAndGrouperTest.kt`, `PersistentOnlineCacheTest.kt`, `NightModeLevelsAndRouterTest.kt`) using the offline Gradle toolchain (Gradle `9.8.1`, JDK `21.0.13.1+2`, Android SDK `compileSdk = 37`, Robolectric offline JARs).

## Overall Test Suite Totals

| Module Task | Suites | Tests Run | Failed | Errors | Skipped | Status / Notes |
|---|---|---|---|---|---|---|
| `:core:jvmTest` | 229 | 2,215 | 4 | 0 | 18 | All logic, catalog, sync, backup, and i18n suites passed; 4 upstream Windows symlink tests failed (`FileSystemException`: Windows privilege required for `Files.createSymbolicLink`); 18 upstream live/binary-gated tests skipped |
| `:ui:jvmTest` | 35 | 213 | 0 | 0 | 0 | Passed cleanly |
| `:app:testDebugUnitTest` | 88 | 440 | 0 | 0 | 4 | All Robolectric UI, Compose, player, audio DSP, loopback, and catalog TV suites passed; 4 skipped in `CuelessMatroskaSeekTest` (no host `ffmpeg` binary) |
| `:desktop:compileKotlin` & `:desktop:jar` | — | — | — | — | — | Compiled cleanly; `:desktop:compileTestKotlin` (`:desktop:test`) blocked in offline mode (`org.jetbrains.compose.ui:ui-test-junit4:1.12.2` not cached locally) |
| `:app:assembleDebug` | — | — | — | — | — | Built & verified (`v1` + `v2`) |
| `:app:assembleRelease -x uploadSentryProguardMappingsRelease` | — | — | — | — | — | Built, R8-minified, & cryptographically verified (`v1` + `v2`) |

---

## Sequential Phase Breakdown (Phases 1–12)

### Phase 1 — Cross-Device Sync (v4), Account Keys, Backup Coverage & Identity
- **Status**: **Passed**
- **Verified Suites**:
  - `SyncDocumentTest[jvm]`: 20 / 20 passed
  - `ResumeSyncDocTest[jvm]`: 10 / 10 passed
  - `AccountKeysTest[jvm]`: 3 / 3 passed
  - `BackupCoverageTest[jvm]`: 2 / 2 passed (after fixing `CATALOG_PREFS_AT` literal preference key in `SettingsStore.kt` so `catalog_prefs_at` stays tracked alongside `catalog_preferences` and `catalog_custom`)
  - `VideoCopiesTest[jvm]`: 19 / 19 passed
  - `StageBUpgradeSyncAndIdentityTest[jvm]`: 3 / 3 passed (Sync v4 catalog preferences/custom catalogs/tombstones, zero-collision TorBox progress keys `torbox:torrents:...`, verified TMDB work-key cross-source resume matching)

### Phase 2 — Durable Metadata Persistence, Legacy Migration & Warm-up
- **Status**: **Passed**
- **Verified Suites**:
  - `OnlineMetadataTest[jvm]`: 48 / 48 passed
  - `MetadataImageCapTest[jvm]`: 2 / 2 passed
  - `MetaExtrasTest[jvm]`: 19 / 19 passed
  - `PersistentOnlineCacheTest[jvm]`: 1 / 1 passed (lazy migration of legacy volatile answers/extras into `durableDir` survives volatile cache deletion)
- **Live Skips**: `OnlineMetadataLiveTest[jvm]` (4 tests skipped cleanly due to offline/unconfigured TMDB key in test environment)

### Phase 3 — Playback Failure Classification, TDLib File Recovery & >4 GB External Loopback
- **Status**: **Passed**
- **Verified Suites**:
  - `ExternalLoopbackAndZipHandoffTest`: 4 / 4 passed (64-bit byte-range serving past `4 GiB` over `http://127.0.0.1`, ZIP entry loopback publishing, direct URL vs loopback handoff)
  - `ExternalPlayerTest`: 10 / 10 passed
  - `ExternalSubtitleTest`: 8 / 8 passed
  - `NightModeLevelsAndRouterTest`: passes `StartFailures` classification (`Blocked`, `SystemTooOld`, `FolderUnusable`, `Other`) and `FileDatacenter.of` edge-case checks

### Phase 4 — Rolling Buffer Streaming & Cache Sweep
- **Status**: **Passed (19/20 in `WatchCacheRulesTest`, plus 4 upstream Windows symlink failures noted below)**
- **Verified Suites**:
  - `DownloadWindowTest[jvm]`: 48 / 48 passed
  - `SaveDataStreamsTest[jvm]`: 17 / 17 passed
  - `WatchCacheTest`: 7 / 7 passed
  - `WatchCacheRulesTest[jvm]`: 19 / 20 passed; 1 upstream test (`a known file reached through a link to the cache is not a stray` at line 263) failed with `java.nio.file.FileSystemException: ... A required privilege is not held by the client` on un-elevated Windows `Files.createSymbolicLink`
  - `CacheDirRenameTest[jvm]`: 3 / 6 passed; 3 upstream symlink creation tests failed on the same Windows host privilege restriction (`CacheDirRenameTest.kt:33, 46, 54`)
- **Live / Binary Skips**: `DownloadFilesTest[jvm]` (3 skipped), `OnlineSpeedLiveTest[jvm]` (3 skipped), `HlsRealFilesTest[jvm]` (3 skipped), `HlsShakaTest[jvm]` (2 skipped), `DlnaLiveTest[jvm]` (1 skipped), `MkvCuelessSeekTest[jvm]` (1 skipped), `OpenSubtitlesLiveTest[jvm]` (1 skipped), `CuelessMatroskaSeekTest` (4 skipped)

### Phase 5 — Multi-Video ZIP Classification & Cross-Container Logical Version Grouping
- **Status**: **Passed**
- **Verified Suites**:
  - `ZipEntriesTest[jvm]`: 12 / 12 passed
  - `SplitZipTest[jvm]`: 3 / 3 passed
  - `ArchivesAndAudioTest[jvm]`: 5 / 5 passed
  - `ZipPlannerAndGrouperTest[jvm]`: 3 / 3 passed (episode pack, multiple versions, CD1/CD2 multipart classification, and unified MKV + ZIP + TorBox grouping)
  - `MultiPartPlaybackTest`: 2 / 2 passed

### Phase 6 — Night Mode Audio DSP & Peak Limiter
- **Status**: **Passed**
- **Fix Applied**: Updated `VolumeBoost.kt` so legacy boolean `night = true` toggle callers retain TMPlayer's `NIGHT_GAIN` (`2.0x`), `NIGHT_THRESHOLD` (`0.18f`), and `NIGHT_RATIO` (`6:1`), while `NightModeLevel.Light` (`+6 dB`, `2:1`), `Medium` (`+10 dB`, `3:1`), and `Strong` (`+15 dB`, `4:1`) use post-gain thresholds (`0.501f`, `0.562f`, `0.562f`) so quiet dialogue scales monotonically (`Off < Light < Medium < Strong`) without early compression and full-scale peaks clamp safely below `PEAK_CEILING` (`0.944f`).
- **Verified Suites**:
  - `VolumeBoostProcessorTest`: 10 / 10 passed
  - `LoudnessChainTest`: 7 / 7 passed
  - `NightModeLevelsAndRouterTest`: 4 / 4 passed

### Phase 7 — Catalog System (Language 12, Smart 2, OTT 11, Region, Rating, Search, Sort, Order & Hide, Custom CRUD)
- **Status**: **Passed**
- **Fix Applied**: Updated `Catalogs.kt` genre-based `Anime` classification to require `"JP" in countries` (in addition to `language == "ja"` and `Animation`/`Anime` genre, or explicit `title.anime`), matching Phase 17 metadata rules and `CatalogSystemTest`.
- **Verified Suites**:
  - `CatalogSystemTest[jvm]`: 8 / 8 passed
  - `CatalogTvTest`: 1 / 1 passed

### Phase 8 — Theme Consistency, Navigation, Hero/Discovery, Settings UI & i18n Integrity
- **Status**: **Passed**
- **Verified Suites**:
  - `:ui:jvmTest`: 35 suites, 213 / 213 passed (including shared catalog UI & responsive sizing checks)
  - `CatalogTest[jvm]` (i18n JSON integrity, sorting, placeholders, no raw em/en dashes): 8 / 8 passed
  - `FeaturedCarouselRenderTest`: 11 / 11 passed
  - `HomeFeaturedFallbackTest`: 2 / 2 passed
  - `TouchChromeRenderTest`: 5 / 5 passed
  - `TouchRoutesTest`: 8 / 8 passed
  - `AppearanceRenderTest`: 2 / 2 passed
  - `AppearancePreviewAndThemeTest`: 1 / 1 passed
  - `StorageChartRenderTest`: 10 / 10 passed
  - `DevicesRenderTest`: 2 / 2 passed

### Phase 9 — Desktop Compilation & Unit Tests
- **Status**: **Partial (Main Compiled; Test Blocked Offline)**
- `:desktop:compileKotlin` and `:desktop:jar` succeeded cleanly.
- `:desktop:compileTestKotlin` could not run offline because `org.jetbrains.compose.ui:ui-test-junit4:1.12.2` is not cached in the local offline Gradle cache.

### Phases 10 & 11 — Debug & Signed Release APK Packaging & Verification
- **Status**: **Passed** — see [BUILD-REPORT.md](file:///c:/Users/Pvs%20Sivananda/Documents/GitHub/Veylora.App/docs/BUILD-REPORT.md) for exact hashes, sizes, ABIs, `BuildConfig` credential flags, `aapt2 dump badging`, and `apksigner` certificate details.

### Phase 12 — Live Device, TV, Telegram & External API Runtime Verification
- **Status**: **Blocked / Not Executed**
- **Reason**: `adb devices` reported zero attached Android phones, tablets, TVs, or emulators on this build host, and optional online keys (`TMDB_API_KEY`, `OMDB_API_KEY`, `OPENSUBTITLES_API_KEY`, `MSONE_GATEWAY_KEY`) are not present in `local.properties` or environment variables.
- **Recommended Manual Verification on Device**:
  1. Install `app/build/outputs/apk/release/app-release.apk` (`adb install -r ...`).
  2. Sign into Telegram (credentials from `local.properties` are baked into `BuildConfig`) and confirm home/library load, OTT Hero Carousel, Language/Smart/OTT catalogs, Custom Catalog creation/reorder/hide, and Categories screen.
  3. Test Light / Dark / Night / Pure Black / Liquid AMOLED theme switching and system bars across Portrait, Landscape, and Android TV D-pad navigation.
  4. Verify built-in Media3 + Night Mode audio presets (`Off` / `Light` / `Medium` / `Strong`), rolling buffer cache playback, multi-entry ZIP selection, and `> 4 GiB` external player loopback handoff.
