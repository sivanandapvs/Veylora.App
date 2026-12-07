package com.tmplayer.data

/**
 * Rich metadata describing one playable version of a logical media title across containers
 * (`MKV`, `MP4`, `ZIP`, split volumes) and sources (`Telegram`, `TorBox`).
 */
data class MediaVersionInfo(
    val item: MediaItem,
    val resolution: String?,
    val codec: String?,
    val dynamicRange: String?,
    val audio: String?,
    val container: String,
    val sourceLabel: String,
    val sizeBytes: Long,
    val playable: Boolean,
) {
    val badges: List<String>
        get() = listOfNotNull(resolution, codec, dynamicRange, audio, container, sourceLabel)

    val subtitleSummary: String
        get() = buildList {
            resolution?.let(::add)
            codec?.let(::add)
            dynamicRange?.let(::add)
            audio?.let(::add)
            add(container)
            if (sizeBytes > 0) add(MediaText.formatSize(sizeBytes))
            add(sourceLabel)
        }.joinToString(" · ")
}

/**
 * Unifies equivalent releases across plain MKV/MP4 files, playable ZIP archives, and TorBox cloud
 * items under one logical title with selectable versions while preserving every file's source identity.
 */
object LogicalMediaGrouper {

    fun describeVersion(item: MediaItem): MediaVersionInfo {
        val rawName = item.zipEntryName?.takeIf { it.isNotBlank() } ?: item.fileName.ifBlank { item.title }
        val resolution = VideoCopies.qualityLabel(item) ?: MediaText.qualityTags(rawName).firstOrNull()
        val codec = codecOf(rawName)
        val hdr = dynamicRangeOf(rawName)
        val audio = audioOf(rawName)
        val container = containerOf(item.fileName, item.mimeType, item.zipEntryName)
        val source = if (item.identity is MediaIdentity.TorBox) "TorBox" else "Telegram"
        return MediaVersionInfo(
            item = item,
            resolution = resolution,
            codec = codec,
            dynamicRange = hdr,
            audio = audio,
            container = container,
            sourceLabel = source,
            sizeBytes = item.sizeBytes,
            playable = Archives.blockedOnOpen(item.fileName, item.mimeType, item.sizeBytes, item.caption) == null,
        )
    }

    /**
     * Merges cross-source/cross-container releases sharing an exact logical title key (or verified
     * [workKeyOf] match) into one lead [MediaItem] carrying ordered [MediaItem.versions].
     */
    fun unify(
        items: List<MediaItem>,
        workKeyOf: (MediaItem) -> String? = { VideoCopies.workKeyOf(it.progressKey) },
    ): List<MediaItem> {
        if (items.size <= 1) return items
        val buckets = LinkedHashMap<String, MutableList<MediaItem>>()
        for (item in items) {
            val bucketKey = logicalKey(item, workKeyOf) ?: ("item:${item.id}")
            buckets.getOrPut(bucketKey) { ArrayList(2) } += item
        }
        return buckets.values.map { members ->
            if (members.size == 1) return@map members.first()
            val sorted = members.sortedWith(
                compareByDescending<MediaItem> { it.identity !is MediaIdentity.TorBox && it.onDevice }
                    .thenByDescending { VideoCopies.heightOf(it) ?: 0 }
                    .thenBy { containerRank(it.fileName) }
                    .thenByDescending { it.date },
            )
            val allVersions = sorted.flatMap { it.versions.ifEmpty { listOf(it) } }.distinctBy { it.id }
            val lead = sorted.first()
            if (allVersions.size <= 1) lead else lead.copy(versions = allVersions).keptReads(lead)
        }
    }

    internal fun logicalKey(item: MediaItem, workKeyOf: (MediaItem) -> String?): String? {
        if (VideoCorrections.current[item.id]?.separate == true || item.extra != null) return null
        val parsed = SeriesShelf.episodeOf(item)
        val work = workKeyOf(item)?.takeIf { it.isNotBlank() }
        if (work != null) {
            return if (parsed.isSeries && parsed.episode != null) {
                "work:$work|s${parsed.season ?: 1}e${parsed.episode}p${parsed.episodePart ?: 0}"
            } else {
                "work:$work|part${parsed.part ?: 0}"
            }
        }
        return SeriesShelf.sameVideoKey(item)?.let { "name:$it" }
    }

    private fun containerOf(fileName: String, mimeType: String, zipEntryName: String?): String {
        val ext = (zipEntryName ?: fileName).trim().let {
            val base = SplitPieces.baseOf(it)
            base.substringAfterLast('.', "").uppercase()
        }
        return when {
            ext == "ZIP" || fileName.lowercase().endsWith(".zip") -> "ZIP"
            ext in SET_CONTAINERS -> ext
            mimeType.contains("matroska", ignoreCase = true) -> "MKV"
            mimeType.contains("mp4", ignoreCase = true) -> "MP4"
            else -> ext.ifBlank { "VIDEO" }
        }
    }

    private fun containerRank(fileName: String): Int = when {
        fileName.endsWith(".mkv", ignoreCase = true) -> 0
        fileName.endsWith(".mp4", ignoreCase = true) -> 1
        fileName.endsWith(".zip", ignoreCase = true) -> 2
        else -> 3
    }

    private fun codecOf(name: String): String? = when {
        CODEC_HEVC.containsMatchIn(name) -> "HEVC"
        CODEC_AV1.containsMatchIn(name) -> "AV1"
        CODEC_X264.containsMatchIn(name) -> "H.264"
        CODEC_VP9.containsMatchIn(name) -> "VP9"
        else -> null
    }

    private fun dynamicRangeOf(name: String): String? = when {
        HDR_DV.containsMatchIn(name) -> "Dolby Vision"
        HDR_10_PLUS.containsMatchIn(name) -> "HDR10+"
        HDR_GENERIC.containsMatchIn(name) -> "HDR"
        else -> null
    }

    private fun audioOf(name: String): String? = when {
        AUDIO_ATMOS.containsMatchIn(name) -> "Atmos"
        AUDIO_TRUEHD.containsMatchIn(name) -> "TrueHD"
        AUDIO_EAC3.containsMatchIn(name) -> "DD+"
        AUDIO_AC3.containsMatchIn(name) -> "AC3"
        AUDIO_DTS.containsMatchIn(name) -> "DTS"
        AUDIO_AAC.containsMatchIn(name) -> "AAC"
        AUDIO_DUAL.containsMatchIn(name) -> "Dual Audio"
        else -> null
    }

    private val SET_CONTAINERS = setOf("MKV", "MP4", "M4V", "MOV", "WEBM", "AVI", "TS", "M2TS")
    private val CODEC_HEVC = Regex("""\b(x265|h\.?265|hevc)\b""", RegexOption.IGNORE_CASE)
    private val CODEC_AV1 = Regex("""\bav1\b""", RegexOption.IGNORE_CASE)
    private val CODEC_X264 = Regex("""\b(x264|h\.?264|avc)\b""", RegexOption.IGNORE_CASE)
    private val CODEC_VP9 = Regex("""\bvp9\b""", RegexOption.IGNORE_CASE)
    private val HDR_DV = Regex("""\b(dolby\.?vision|dovi|dv)\b""", RegexOption.IGNORE_CASE)
    private val HDR_10_PLUS = Regex("""\bhdr10\+\b""", RegexOption.IGNORE_CASE)
    private val HDR_GENERIC = Regex("""\bhdr(?:10)?\b""", RegexOption.IGNORE_CASE)
    private val AUDIO_ATMOS = Regex("""\batmos\b""", RegexOption.IGNORE_CASE)
    private val AUDIO_TRUEHD = Regex("""\btruehd\b""", RegexOption.IGNORE_CASE)
    private val AUDIO_EAC3 = Regex("""\b(eac3|e-ac3|ddp|dd\+)\b""", RegexOption.IGNORE_CASE)
    private val AUDIO_AC3 = Regex("""\b(ac3|dd5\.?1?)\b""", RegexOption.IGNORE_CASE)
    private val AUDIO_DTS = Regex("""\bdts(?:-hd|-ma)?\b""", RegexOption.IGNORE_CASE)
    private val AUDIO_AAC = Regex("""\baac\b""", RegexOption.IGNORE_CASE)
    private val AUDIO_DUAL = Regex("""\bdual\.?audio\b""", RegexOption.IGNORE_CASE)
}
