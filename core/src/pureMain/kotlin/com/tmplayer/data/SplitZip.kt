package com.tmplayer.data

/** Split ZIP volume, such as raw byte splits (`Film.zip.001`) or multi-disk volumes (`Film.z01` + `Film.zip`). */
data class ZipVolume(
    val file: ArchiveFile,
    val base: String,
    val number: Int,
    val multiDisk: Boolean = false,
    val tailDisk: Boolean = false,
) {
    val key: Pair<Long, String> get() = file.chatId to base.trim().lowercase()
}

data class SplitZipArchive(
    val volumes: List<ZipVolume>,
    val missing: List<Int>,
    val duplicates: List<Int>,
    val multiDisk: Boolean = false,
    val missingTail: Boolean = false,
) {
    val complete: Boolean get() = volumes.isNotEmpty() && volumes.first().number == 1 &&
        volumes.last().number <= 100_000 && missing.isEmpty() && duplicates.isEmpty() &&
        (!multiDisk || !missingTail)

    /** Byte offsets of each volume inside the concatenated stream for multi-disk (`.z01` + `.zip`) sets. */
    fun diskStarts(sizes: List<Long>): List<Long> {
        if (!multiDisk) return emptyList()
        var offset = 0L
        return ArrayList<Long>(sizes.size).apply {
            for (size in sizes) {
                add(offset)
                offset += size
            }
        }
    }
}

object SplitZip {
    private val rawSuffix = Regex("^(.+\\.zip)\\.(\\d{3,})$", RegexOption.IGNORE_CASE)
    private val multiDiskPart = Regex("^(.+)\\.z(\\d{2,})$", RegexOption.IGNORE_CASE)
    private val plainZip = Regex("^(.+\\.zip)$", RegexOption.IGNORE_CASE)

    fun parse(file: ArchiveFile): ZipVolume? {
        if (file.kind != ArchiveKind.Zip) return null
        val name = file.fileName.trim()
        rawSuffix.matchEntire(name)?.let { match ->
            val number = match.groupValues[2].toIntOrNull() ?: return null
            return ZipVolume(file, match.groupValues[1], number, multiDisk = false, tailDisk = false)
        }
        multiDiskPart.matchEntire(name)?.let { match ->
            val number = match.groupValues[2].toIntOrNull() ?: return null
            return ZipVolume(file, "${match.groupValues[1]}.zip", number, multiDisk = true, tailDisk = false)
        }
        return null
    }

    /** Matches the final `.zip` volume paired with `.z01` multi-disk parts, or a standalone `.zip`. */
    fun parseTail(file: ArchiveFile): ZipVolume? {
        if (file.kind != ArchiveKind.Zip) return null
        val match = plainZip.matchEntire(file.fileName.trim()) ?: return null
        return ZipVolume(file, match.groupValues[1], Int.MAX_VALUE - 1, multiDisk = true, tailDisk = true)
    }

    /** Stem used when searching a chat for sibling split volumes. */
    fun baseStem(file: ArchiveFile): String? =
        (parse(file) ?: parseTail(file))?.base?.substringBeforeLast('.')

    /** Grouping key for collapsing split volumes (`.zip.001` or `.z01`+`.zip`) into a single UI row. */
    fun groupKey(file: ArchiveFile): Any {
        parse(file)?.let { vol ->
            return Triple(vol.file.chatId, vol.multiDisk, vol.base.trim().lowercase())
        }
        parseTail(file)?.let { tail ->
            return Triple(tail.file.chatId, true, tail.base.trim().lowercase())
        }
        return file.chatId to file.messageId
    }

    /** Ordering number inside a split set so `.z01`/`.zip.001` sorts ahead of the final `.zip`. */
    fun orderNumber(file: ArchiveFile): Int =
        parse(file)?.number ?: if (parseTail(file) != null) Int.MAX_VALUE - 1 else Int.MAX_VALUE

    fun canOpen(file: ArchiveFile): Boolean =
        file.kind == ArchiveKind.Zip && (file.fileName.trim().endsWith(".zip", ignoreCase = true) || parse(file) != null)

    fun group(selected: ZipVolume, files: List<ArchiveFile>): SplitZipArchive {
        val deduped = (files + selected.file).distinctBy { it.chatId to it.messageId }
        if (!selected.multiDisk) {
            val all = deduped.mapNotNull(::parse)
                .filter { !it.multiDisk && it.key == selected.key }
                .sortedWith(compareBy<ZipVolume> { it.number }.thenBy { it.file.messageId })
            val duplicate = all.groupingBy { it.number }.eachCount().filterValues { it > 1 }.keys.sorted()
            val numbers = all.map { it.number }.toSet()
            val last = numbers.maxOrNull() ?: 0
            val missing = if (last > 100_000) listOf(1) else (1..maxOf(last, 1)).filter { it !in numbers }
            return SplitZipArchive(all, missing, duplicate, multiDisk = false, missingTail = false)
        }
        val parts = deduped.mapNotNull(::parse)
            .filter { it.multiDisk && it.key == selected.key }
            .sortedWith(compareBy<ZipVolume> { it.number }.thenBy { it.file.messageId })
        val tails = deduped.mapNotNull(::parseTail)
            .filter { it.key == selected.key }
            .sortedBy { it.file.messageId }
        val duplicateParts = parts.groupingBy { it.number }.eachCount().filterValues { it > 1 }.keys
        val numbers = parts.map { it.number }.toSet()
        val lastPart = numbers.maxOrNull() ?: 0
        val missing = if (lastPart > 100_000) listOf(1) else (1..maxOf(lastPart, 1)).filter { it !in numbers }
        val tailNumber = (lastPart + 1).coerceAtLeast(2)
        val tail = tails.firstOrNull()?.copy(number = tailNumber)
        val duplicate = (if (tails.size > 1) duplicateParts + tailNumber else duplicateParts).sorted()
        val all = parts + listOfNotNull(tail)
        return SplitZipArchive(
            volumes = all,
            missing = missing,
            duplicates = duplicate,
            multiDisk = true,
            missingTail = tails.isEmpty(),
        )
    }

    /** Resolves a clicked ZIP file (`.zip`, `.zip.001`, `.z01`, ...) against discovered chat/download files. */
    fun resolve(selected: ArchiveFile, files: List<ArchiveFile>): SplitZipArchive? {
        parse(selected)?.let { return group(it, files) }
        val tail = parseTail(selected) ?: return null
        val multiParts = files.mapNotNull(::parse).filter { it.multiDisk && it.key == tail.key }
        if (multiParts.isNotEmpty()) return group(tail, files)
        return SplitZipArchive(
            volumes = listOf(tail.copy(number = 1, multiDisk = false, tailDisk = true)),
            missing = emptyList(),
            duplicates = emptyList(),
            multiDisk = false,
            missingTail = false,
        )
    }
}
