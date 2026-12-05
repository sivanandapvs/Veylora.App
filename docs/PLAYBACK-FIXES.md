# Playback Fixes — Multi-Part Media, Split ZIP & >4 GB External Player Handoff

## 1. Split `.z01` / `.z02` / `.zip` Multi-Disk Archive Support & >4 GB Range Handoff

- **Multi-Disk Volume Detection (`core/src/pureMain/kotlin/com/tmplayer/data/SplitZip.kt`)**:
  - Added detection & ordering for companion `.z01`, `.z02`, ..., `.zNN` split volumes alongside the central-directory `.zip` archive segment (`ZipEntries` + `SplitZip` verified via `SplitZipTest` and `ZipEntriesTest`).
  - Validates 64-bit stored video entry bounds cleanly (`ZipEntries.kt`) without extracting duplicate copies to disk.
- **64-Bit AssetDescriptor Fix (`ZipHandoffProvider.kt`)**:
  - Updated `openAssetFile` to preserve full 64-bit stored entry length across archives exceeding 4 GiB.
- **Loopback HTTP Range Handoff (`ExternalLoopbackServer.kt`, `ExternalPlayer.kt`, `PlayerActivity.kt`)**:
  - Wrapped loopback `CastServer` on `127.0.0.1` (`ExternalLoopbackServer`) serving RFC-compliant 64-bit HTTP `Range` (`206 Partial Content`) streams for >4 GB files, complete standalone/split `.zip`/`.z01` stored entries, and signed TorBox cloud streams.
  - Updated `ExternalPlayer.handOverUrl` / `ExternalPlayer.handOverZipStream` and `PlayerActivity` so external players (VLC, MX Player, Kodi, etc.) receive direct seekable HTTP URLs for >4 GB/split ZIP/cloud playback as well as clean fallback handoff on internal codec failure (`ExternalLoopbackAndZipHandoffTest`).

---

## 2. Sequential Multi-Part Playback & Track Continuity

- **Provider-Aware Next-Part Resolution (`core/src/commonMain/kotlin/com/tmplayer/data/EpisodeSteps.kt`)**:
  - Extended `EpisodeNeighbours` pattern matching for spaced and compacted `Part`, `pt`, `Disc`, and `CD` suffixes across Telegram chats, TorBox cloud items (scoped strictly by `(source, transferId)`), and offline `Downloads`, preventing accidental sequel mismatches.
  - Added `partsOf(...)` and `aggregatePartProgress(...)` to compute combined playback progress across multi-part movies while preserving each individual file's `MediaIdentity` resume record (`EpisodeStepsTest`, `MultiPartPlaybackTest`).
- **Player Queueing & Track Persistence (`PlayerActivity.kt`)**:
  - Delegated `MediaIdentity.TorBox` playback intents to `cloudIntent`, enabling `watchEpisodes()`, `startResumeHeartbeat()`, `autoplayNext`, next/previous part controls, and `settings.trackChoice(seriesKey)` across both TorBox cloud multi-part media and offline downloaded parts.
  - Fixed race-free `carryTrackChoiceToNext` so viewer-selected audio and subtitle languages carry forward automatically when transitioning between Part 1 -> Part 2 -> Part N.
