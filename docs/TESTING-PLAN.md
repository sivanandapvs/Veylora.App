# Veylora Testing Plan — Sequential Verification (Phases 1–12)

This document defines the 12-phase sequential test and verification plan executed after all integration and UI/UX implementation across `core`, `ui`, `app`, and `desktop`.

## Automated & Build Phases (Phases 1–11)

| Phase | Scope | Verification Method & Targets |
|---|---|---|
| **Phase 1** | Cross-device Sync (v4), Account Keys, Backup Coverage & Cross-Version Identity | `:core:jvmTest` (`SyncDocumentTest`, `ResumeSyncDocTest`, `AccountKeysTest`, `BackupCoverageTest`, `VideoCopiesTest`, `StageBUpgradeSyncAndIdentityTest`) |
| **Phase 2** | Durable Metadata Persistence, Legacy Migration & Warm-up | `:core:jvmTest` (`OnlineMetadataTest`, `MetadataImageCapTest`, `MetaExtrasTest`, `PersistentOnlineCacheTest`) |
| **Phase 3** | Playback Failure Classification, TDLib File Recovery & >4 GB External Player Loopback | `:core:jvmTest` + `:app:testDebugUnitTest` (`ExternalLoopbackAndZipHandoffTest`, `ExternalPlayerTest`, `ExternalSubtitleTest`, `NightModeLevelsAndRouterTest`) |
| **Phase 4** | Rolling Buffer Streaming & Cache Sweep (`temp/` orphan cleanup) | `:core:jvmTest` + `:app:testDebugUnitTest` (`WatchCacheRulesTest`, `WatchCacheTest`, `DownloadWindowTest`, `SaveDataStreamsTest`) |
| **Phase 5** | Multi-Video ZIP Classification & Cross-Container Logical Version Grouping | `:core:jvmTest` + `:app:testDebugUnitTest` (`ZipEntriesTest`, `ZipVideoDataSourceTest`, `ZipPlannerAndGrouperTest`, `MultiPartPlaybackTest`) |
| **Phase 6** | Night Mode Audio DSP (`Off`, `Light +6 dB`, `Medium +10 dB`, `Strong +15 dB`) & Soft Limiter | `:app:testDebugUnitTest` (`VolumeBoostProcessorTest`, `LoudnessChainTest`, `NightModeLevelsAndRouterTest`) |
| **Phase 7** | Catalog System (Language 12, Smart 2, OTT 11, Region, Rating, Search, Sort, Order & Hide, Custom CRUD) | `:core:jvmTest` + `:app:testDebugUnitTest` (`CatalogSystemTest`, `CatalogTest`, `CatalogTvTest`) |
| **Phase 8** | Theme Consistency, Navigation, Hero/Discovery, Settings UI & i18n Catalog Integrity | `:core:jvmTest` + `:ui:jvmTest` + `:app:testDebugUnitTest` (`CatalogTest`, `CatalogTvTest`, `FeaturedCarouselRenderTest`, `HomeFeaturedFallbackTest`, `AppearanceRenderTest`, `AppearancePreviewAndThemeTest`, `TouchChromeRenderTest`, `TouchRoutesTest`, `StorageChartRenderTest`) |
| **Phase 9** | Desktop Module Compilation & Unit Tests | `:desktop:compileKotlin`, `:desktop:test` |
| **Phase 10** | Debug APK Packaging & Output Verification | `:app:assembleDebug` + output file & manifest/metadata inspection |
| **Phase 11** | Signed Release APK Packaging & Cryptographic Verification | `:app:assembleRelease` + `apksigner verify --verbose --print-certs`, `aapt2`/`aapt` badging check, SHA-256 checksums |

## Live Device & Network Verification Matrix (Phase 12)

| Phase | Scope | Verification Status Criteria |
|---|---|---|
| **Phase 12** | Live Phone / Tablet / Android TV runtime, real Telegram TDLib auth/chats, live TorBox API, external player handoff on physical Android (`> 4 GiB` file & stream), and live TMDB/OMDb/TVmaze network calls | Executed only where real hardware (`adb`), live credentials (`TG_API_ID`/`TG_API_HASH`), and network are available; any unexecuted live check is explicitly recorded as **Blocked / Not Executed** with exact environmental reason. |
