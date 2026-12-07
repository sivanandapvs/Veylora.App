# Streaming, External Playback, and Storage Management

## 1. Rolling Buffer ("Stream Fetch Bit Mode")
- **Default state**: `SettingsStore.rollingBufferEnabled` defaults to `true` (configurable via `rolling_buffer_enabled`, separate from `low_storage_mode` which imposes strict quota/UI eviction prompts).
- **Window sizing**: `PlayerActivity.startLowStorageIfOn()` computes the bounded window using `RollingBufferCalculator.targetBytes(...)` with:
  - Default forward target: `15` minutes (`RollingBufferCalculator.DEFAULT_FORWARD_MINUTES`)
  - Configurable startup buffer: `RollingBufferCalculator.DEFAULT_STARTUP_SECONDS`
  - Buffering strategy: `Conservative`, `Balanced`, or `Aggressive` (`RollingBufferStrategy`)
  - Available disk headroom protection (`CacheShelf.HEADROOM_BYTES` and `lowStorageByteLimit`)
- **Download-before-playing interaction**: `PlayerActivity` disables `downloadBeforePlaying` only when explicit `low_storage_mode` is enabled so the default rolling window never silently breaks "Download before playing".
- **Cleanup & crash-orphan hygiene**:
  - Exiting an unkept stream triggers `PlayerActivity.trimCache()` -> cancels active rolling TDLib download (`Td.cancelDownload`), deletes temporary rolling bytes when `rollingBufferAutoClean` is enabled, runs `Td.trimStorage()`, and runs `WatchCache.sweep()`.
  - `WatchCacheRules.sweep()` removes strays and abandoned temporary artifacts inside TDLib `temp/` older than `WatchCacheRules.STRAY_MIN_AGE_MS` (`10` minutes), never deleting actively playing files (`WatchCache.isPlaying`), download-queue items (`OfflineDownloads.active`), or kept downloads.

## 2. Telegram Stall Recovery & Expired `fileId` Refresh
- `PlayerActivity.retryPlayback()` and `PlayerActivity.tryOpeningAgain()` perform recovery in deterministic order before re-preparing ExoPlayer:
  1. Reopen Telegram connections (`Td.retryConnecting()`).
  2. Drop any stalled active download (`Td.dropStalledDownload(fileId)`).
  3. Refresh expired `fileId` against the backing chat message via `Td.currentFileId(chatId, messageId, fileId)`.
  4. Rebuild the `MediaItem` URI if `fileId` changed and re-arm `watchOpening()` so subsequent stalls are still detected.
- `StalledSheet.floodWaitSeconds(Td.floodWaitRemainingSeconds())` surfaces Telegram flood-wait backoff notices directly on the slow-start overlay.
- `FileDatacenter.of(remoteId)` inspects TDLib persistent remote IDs safely (datacenters `1..5`).

## 3. External Player Handoff (>4 GB & Streaming Support)
- **Routing (`ExternalPlayRouter`)**:
  - Consults `SettingsStore.defaultPlayer` (`PlayerChoice`: `TmPlayer`, `Ask`, or `App(package, class)`), respects Kids Lock and active Cast sessions, and checks installed `ACTION_VIEW` video apps (`InstalledPlayers.find`).
  - Uses explicit component `ACTION_VIEW` intents (`ExternalPlayer.viewIntent`) with VLC (`extra_position` / `position`) and MX Player (`position` / `return_result` / `subs`) extras plus optional `ExternalSubtitleFile` sidecar attachment.
  - Complete downloaded files strictly under `4 GiB` (`LoopbackStream.LARGE_FILE_HANDOFF_BYTES`) are handed over via `FileProvider` (`${applicationId}.updates`) when supported by the target app.
  - All partial TDLib streams, files `>= 4 GiB`, ZIP/split-ZIP entries, and stream-only external apps are served over localhost `http://127.0.0.1` via `LoopbackStream` + `ReadArbiter` + `RecoveringCastSource` backed by `CastServer.serveRanged` (`Long` 64-bit offsets end-to-end) and kept alive by foreground `ExternalStreamService`.
  - Return position from external players is saved under `item.progressKey`, preserving separate identities for TorBox vs Telegram items.
