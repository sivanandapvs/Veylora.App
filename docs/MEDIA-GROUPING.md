# Unified Media Grouping & ZIP Archive Classification

## 1. Playable ZIP Archives First-Class Ingestion
- `MediaText.looksLikeVideoArchive(fileName, sizeBytes)` identifies release-named standalone `.zip` archives (`>= 100 MB`) and split sets (`.zip.001`, `.zip.002`, etc.) directly inside `MediaMapper` (`MessageDocument`) and `MediaMapper.isVideoContent`.
- `SplitPieces.join` merges raw byte-split archive sets (`.zip.001`, `.zip.002`) into one `MediaItem` carrying ordered `pieces`, while `SplitZip.resolve` also pairs multi-disk `.z01` + `.zip` volumes in `PlayerActivity.prepareZip`.
- `Archives.worthListing` excludes video `.zip` items already mapped by `MediaMapper` so the bottom Archives footer only lists non-video ZIPs or unsupported/compressed/password-protected containers (RAR, 7z, encrypted ZIP, missing volumes).

## 2. Multi-Video ZIP Classification (`ZipEntries.allVideos` & `ZipLibraryPlanner`)
- `ZipEntries.allVideos` parses ZIP and ZIP64 central directories (including multi-disk offsets) and returns every discovered video entry instead of stopping after one entry.
- `ZipLibraryPlanner.classify(entries)` classifies contents deterministically:
  - `SingleVideo`: 1 entry -> plays immediately.
  - `MultipleVersions`: same title/year with differing resolution/codec -> selectable versions (`MediaItem.zipEntryName`).
  - `EpisodePack`: multi-episode series pack -> ordered by `(season, episode, episodePart)`.
  - `MultipartVideo`: `CD1`/`CD2`/`Part1`/`Part2` -> ordered by part number.
  - `UnrelatedVideos`: distinct standalone titles packed together -> sorted cleanly for explicit selection without hiding secondary titles.

## 3. Logical Media Grouping & Cross-Version Resume
- `LogicalMediaGrouper.describeVersion(item)` extracts structured `MediaVersionInfo` (`resolution`, `codec`, `dynamicRange`, `audio`, `container`, `sourceLabel`, `sizeBytes`, `playable`).
- `LogicalMediaGrouper.unify(items, workKeyOf)` collapses matching releases across containers (`MKV`, `MP4`, `ZIP`) and providers (`Telegram`, `TorBox`) under one logical title with ordered `versions`.
- `VideoCopies.sameVideo(item, record)` and `VideoCopies.resumeOf(item, records)` preserve resume positions across normalized keys (`MediaName.stripExtension` strips `.zip`/video extensions), identical Telegram `fileId`s, verified `VideoCorrections` picks, or shared catalog `workKey`s (matching episode/part slots and safe duration tolerance via `carryOver`), while preventing TorBox `0_0` progress collisions.
