# Time-Based Rolling Buffer ("Stream Fetch Bit Mode")

Veylora replaces rigid fixed byte windows with a bitrate-aware, time-based sliding buffer (`RollingBufferCalculator`) across both Telegram TDLib and TorBox streaming sessions while maintaining strict disk-space caps.

---

## 1. Core Sizing Engine (`core/src/pureMain/kotlin/com/tmplayer/player/DownloadWindow.kt`)

- **`RollingBufferStrategy`**:
  - `Conservative`: `0.75x` byte budget multiplier (lowest disk footprint for 8–16 GB sticks).
  - `Balanced` *(default)*: `1.0x` multiplier (~15 minutes ahead of playhead at stream bitrate).
  - `Aggressive`: `1.5x` multiplier (smooths variable-bitrate spikes and flaky connections).
- **`RollingBufferCalculator` & `RollingLoadPlan`**:
  - Computes dynamic byte ceiling `targetBytes(bitrateBytesPerSec, minutes, ceilingBytes, strategy)` cleanly from media duration/size or live player bitrate, clamped cleanly between `LowStorageWindow.FLOOR_BYTES` (`16 MiB`) and the user's configured storage ceiling (`64 MiB .. 2048 MiB`).
  - Default forward target: `DEFAULT_FORWARD_MINUTES = 15` (`FORWARD_MINUTE_PRESETS`: `5, 10, 15, 20, 30`).
  - Default startup buffer before playback begins: `DEFAULT_STARTUP_SECONDS = 3` (`STARTUP_SECOND_PRESETS`: `2, 3, 5, 10`), mapped directly into Media3 `DefaultLoadControl` buffer durations (`minBufferMs`, `maxBufferMs`, `bufferForPlaybackMs`, `bufferForPlaybackAfterRebufferMs`) in `PlayerActivity.kt`.
  - **Auto-clean (`rollingBufferAutoClean`)**: Default `true`; cleans old behind-playhead cache artifacts via `PlayerActivity.trimCache` after active playback while protecting `LocalDownloads` and active queue items.

---

## 2. Settings, Sync & Backup Integration

- Added persisted DataStore preferences in `SettingsStore.kt`:
  - `rolling_buffer_minutes`
  - `rolling_buffer_startup_sec`
  - `rolling_buffer_strategy`
  - `rolling_buffer_auto_clean`
- Categorized all keys cleanly in `Backup.kt` (`BackupCoverageTest` verified) and `AccountKeys.kt` (`AccountKeysTest` verified) as per-device storage preferences, with full UI controls under **Settings -> Storage** (`SettingsScreen.kt`) and localized labels in `en.json`.
- Verified unit behavior in `core/src/jvmTest/kotlin/com/tmplayer/player/DownloadWindowTest.kt`.
