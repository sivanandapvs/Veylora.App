package com.tmplayer.data

/**
 * Classifies video entries discovered inside a ZIP archive (single file, split `.zip.001`, or
 * multi-disk `.z01` + `.zip`) so multi-video archives expose selectable versions, episodes,
 * sequential multipart items, or unrelated standalone videos instead of arbitrarily discarding all
 * entries except the largest.
 */
sealed interface ZipLibraryPlan {
    val entries: List<ZipVideoEntry>

    data class SingleVideo(val entry: ZipVideoEntry) : ZipLibraryPlan {
        override val entries: List<ZipVideoEntry> get() = listOf(entry)
    }

    data class MultipleVersions(val title: String, override val entries: List<ZipVideoEntry>) : ZipLibraryPlan
    data class EpisodePack(val showTitle: String, override val entries: List<ZipVideoEntry>) : ZipLibraryPlan
    data class MultipartVideo(val title: String, override val entries: List<ZipVideoEntry>) : ZipLibraryPlan
    data class UnrelatedVideos(override val entries: List<ZipVideoEntry>) : ZipLibraryPlan
}

object ZipLibraryPlanner {

    fun classify(entries: List<ZipVideoEntry>): ZipLibraryPlan? {
        if (entries.isEmpty()) return null
        if (entries.size == 1) return ZipLibraryPlan.SingleVideo(entries.first())

        val parsed = entries.map { entry ->
            val cleanName = entry.name.substringAfterLast('/').substringAfterLast('\\')
            entry to MediaName.parse(cleanName)
        }
        val parts = parsed.filter { it.second.part != null }
        if (parts.size == entries.size && parsed.map { it.second.titleKey }.distinct().size == 1) {
            val ordered = parsed.sortedBy { it.second.part }.map { it.first }
            val title = parsed.first().second.title.ifBlank { ordered.first().name }
            return ZipLibraryPlan.MultipartVideo(title, ordered)
        }

        val episodes = parsed.filter { it.second.isSeries && it.second.episode != null }
        val seriesKeys = episodes.map { it.second.titleKey }.filter { it.isNotEmpty() }.distinct()
        if (episodes.size >= 2 && episodes.size * 2 >= entries.size && seriesKeys.size == 1) {
            val ordered = parsed.sortedWith(
                compareBy<Pair<ZipVideoEntry, ParsedName>> { it.second.season ?: 1 }
                    .thenBy { it.second.episode ?: Int.MAX_VALUE }
                    .thenBy { it.second.episodePart ?: 0 }
                    .thenBy { it.first.name.lowercase() },
            ).map { it.first }
            val showTitle = episodes.first().second.title.ifBlank { seriesKeys.first() }
            return ZipLibraryPlan.EpisodePack(showTitle, ordered)
        }

        val filmKeys = parsed.map { it.second.titleKey to it.second.year }.filter { it.first.isNotEmpty() }.distinct()
        if (filmKeys.size == 1 && parts.isEmpty() && episodes.isEmpty()) {
            val title = parsed.first().second.title.ifBlank { filmKeys.first().first }
            return ZipLibraryPlan.MultipleVersions(title, entries)
        }

        return ZipLibraryPlan.UnrelatedVideos(
            entries.sortedWith(compareBy<ZipVideoEntry> { it.name.lowercase() }.thenByDescending { it.size }),
        )
    }

    /** Picks the entry explicitly requested by [preferredName], else the lead playable STORED entry. */
    fun selectEntry(plan: ZipLibraryPlan, preferredName: String? = null): ZipVideoEntry {
        if (!preferredName.isNullOrBlank()) {
            plan.entries.firstOrNull { it.name.equals(preferredName, ignoreCase = true) }?.let { return it }
            val cleanPreferred = preferredName.substringAfterLast('/').substringAfterLast('\\')
            plan.entries.firstOrNull {
                it.name.substringAfterLast('/').substringAfterLast('\\').equals(cleanPreferred, ignoreCase = true)
            }?.let { return it }
        }
        return plan.entries.firstOrNull { it.method == 0 } ?: plan.entries.first()
    }
}
