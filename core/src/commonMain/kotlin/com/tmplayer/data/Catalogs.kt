package com.tmplayer.data

import java.time.LocalDate
import kotlinx.serialization.Serializable

enum class CatalogGroup { Default, Language, Smart, OTT, Custom }
@Serializable
enum class CatalogType { Movies, Series, Both }
@Serializable
enum class CatalogVisibility { Public, SelectedProfiles, OwnerOnly }
@Serializable
enum class CatalogSort { Recommended, Title, Rating, Release, Added }

data class CatalogDefinition(val id: String, val name: String, val group: CatalogGroup)

object Catalogs {
    private fun definitions(group: CatalogGroup, vararg names: String) =
        names.map { CatalogDefinition(it.lowercase().replace(' ', '-'), it, group) }

    val defaults = definitions(
        CatalogGroup.Default, "Recently Added", "Popular", "Featured", "Trending", "Telegram Library", "TorBox Library", "Continue Watching", "Favorites",
    )
    val automatic = definitions(
        CatalogGroup.Language, "Bollywood", "Hollywood", "Anime", "K-Drama", "Bengali", "South Indian",
        "Tamil", "Telugu", "Malayalam", "Kannada", "Japanese", "Korean",
    ) + definitions(CatalogGroup.Smart, "Top Rated", "Latest Releases") + definitions(
        CatalogGroup.OTT, "Netflix", "Prime Video", "Hotstar", "Apple TV", "Hulu", "HBO", "JioCinema",
        "ZEE5", "SonyLIV", "MX Player", "Crunchyroll",
    )
    val all = defaults + automatic
    val defaultEnabled = setOf("recently-added", "popular", "featured", "latest-releases", "top-rated") +
        automatic.filter { it.group == CatalogGroup.OTT }.map { it.id }
    val regions = java.util.Locale.getISOCountries().toSet()
    const val SCHEMA = 2
}

@Serializable
data class CatalogTitle(
    val sourceKey: String,
    val type: CatalogType,
    val title: String,
    val workKey: String = sourceKey,
    val year: Int? = null,
    val poster: String? = null,
    val language: String? = null,
    val countries: Set<String> = emptySet(),
    val genres: Set<String> = emptySet(),
    val anime: Boolean = false,
    val providers: Set<String> = emptySet(),
    val rating: Double? = null,
    val votes: Int = 0,
    val releases: Set<String> = emptySet(),
    val added: Int = 0,
    val checkedAt: Long = 0,
    val fingerprint: String = "",
) {
    fun release(today: LocalDate): LocalDate? = releases.mapNotNull {
        runCatching { LocalDate.parse(it) }.getOrNull()?.takeUnless { date -> date.isAfter(today) }
    }.maxOrNull()
}

object CatalogClassification {
    private val languages = mapOf(
        "bn" to "bengali", "ta" to "tamil", "te" to "telugu", "ml" to "malayalam",
        "kn" to "kannada", "ja" to "japanese", "ko" to "korean",
    )
    private val aliases = mapOf(
        "netflix" to "netflix", "netflix standard with ads" to "netflix", "netflix basic with ads" to "netflix",
        "amazon prime video" to "prime-video", "prime video" to "prime-video",
        "amazon prime video with ads" to "prime-video", "amazon video" to "prime-video",
        "hotstar" to "hotstar", "jiohotstar" to "hotstar", "disney+ hotstar" to "hotstar",
        "disney plus hotstar" to "hotstar", "apple tv+" to "apple-tv", "apple tv plus" to "apple-tv",
        "apple tv" to "apple-tv", "hulu" to "hulu", "hbo" to "hbo", "hbo max" to "hbo", "max" to "hbo",
        "max amazon channel" to "hbo",
        "jiocinema" to "jiocinema", "jio cinema" to "jiocinema", "zee5" to "zee5",
        "sonyliv" to "sonyliv", "sony liv" to "sonyliv", "mx player" to "mx-player",
        "amazon mx player" to "mx-player", "crunchyroll" to "crunchyroll",
    )

    fun provider(name: String): String? {
        val clean = name.trim().lowercase().replace(Regex("\\s+"), " ")
        return aliases[clean]
    }

    fun memberships(title: CatalogTitle, minimumRating: Double, today: LocalDate): Set<String> = buildSet {
        val language = title.language?.lowercase()?.substringBefore('-')
        val countries = title.countries.map(String::uppercase).toSet()
        languages[language]?.let { add(it) }
        if (language == "hi" && ("IN" in countries || countries.isEmpty())) add("bollywood")
        if (language == "en" && ("US" in countries || countries.isEmpty())) add("hollywood")
        if (language in setOf("ta", "te", "ml", "kn")) add("south-indian")
        val genres = title.genres.map(String::lowercase).toSet()
        if (language == "ko" && (title.type == CatalogType.Series || "drama" in genres)) add("k-drama")
        if (title.anime || (language == "ja" && "JP" in countries && ("animation" in genres || "anime" in genres))) {
            add("anime")
        }
        if (title.rating?.let { it in minimumRating..10.0 && it > 0 } == true) add("top-rated")
        if (title.release(today) != null) add("latest-releases")
        title.providers.mapNotNullTo(this, ::provider)
    }
}

@Serializable
data class CatalogCustom(
    val id: String,
    val owner: String,
    val name: String,
    val description: String = "",
    val artwork: String = "",
    val type: CatalogType = CatalogType.Both,
    val visibility: CatalogVisibility = CatalogVisibility.OwnerOnly,
    val allowedProfiles: Set<String> = emptySet(),
    val members: Set<String> = emptySet(),
    val sharedWorks: Set<String> = emptySet(),
    val references: Map<String, CatalogTitle> = emptyMap(),
    val unavailableMembers: Map<String, CatalogTitle> = emptyMap(),
    val exclusiveFrom: Set<String> = emptySet(),
    val searchable: Boolean = true,
    val updatedAt: Long = 0L,
) {
    fun visibleTo(profile: String): Boolean = profile == owner || when (visibility) {
        CatalogVisibility.Public -> profile.isNotBlank()
        CatalogVisibility.SelectedProfiles -> profile in allowedProfiles
        CatalogVisibility.OwnerOnly -> false
    }

    fun contains(profile: String, title: CatalogTitle): Boolean = visibleTo(profile) &&
        supports(type, title.type) &&
        ((profile == owner && title.sourceKey in members) || title.workKey in sharedWorks || title.workKey in references)
}

@Serializable
data class CatalogPreferences(
    val enabled: Set<String> = Catalogs.defaultEnabled,
    val hidden: Set<String> = emptySet(),
    val order: List<String> = emptyList(),
    val sorts: Map<String, CatalogSort> = emptyMap(),
    val region: String = "IN",
    val minimumRating: Double = 7.0,
    val updatedAt: Long = 0L,
) {
    fun ordered(ids: List<String>, type: CatalogType): List<String> =
        orderedEntries(ids.map { entry(it, type) })

    fun orderedEntries(entries: List<String>): List<String> =
        (order.filter { it in entries } + entries).distinct()

    fun move(ids: List<String>, type: CatalogType, key: String, to: Int): CatalogPreferences {
        val ordered = ordered(ids, type).toMutableList()
        if (key !in ordered || to !in ordered.indices) return this
        ordered.remove(key)
        ordered.add(to, key)
        return copy(order = order.filterNot { it.endsWith("/${type.name}") } + ordered)
    }

    fun moveEntry(entries: List<String>, key: String, to: Int): CatalogPreferences {
        val list = orderedEntries(entries).toMutableList()
        if (key !in list || to !in list.indices) return this
        list.remove(key)
        list.add(to, key)
        return copy(order = (list + order.filterNot { it in list }).distinct())
    }

    companion object {
        fun entry(id: String, type: CatalogType) = "$id/${type.name}"
    }
}

internal fun supports(selection: CatalogType, type: CatalogType) =
    selection == CatalogType.Both || type == CatalogType.Both || selection == type

data class CatalogShelfEntry(val definition: CatalogDefinition, val type: CatalogType) {
    val key: String get() = CatalogPreferences.entry(definition.id, type)
}

class CatalogBrowse(
    private val profile: String,
    private val preferences: CatalogPreferences,
    custom: Collection<CatalogCustom>,
    titles: Collection<CatalogTitle>,
    private val today: LocalDate = LocalDate.now(),
    private val trending: Map<String, Int> = emptyMap(),
    private val continuing: Set<String> = emptySet(),
    private val favoriteChats: Set<Long> = emptySet(),
    private val allowUnavailable: (CatalogTitle) -> Boolean = { true },
) {
    private val custom = custom.filter { it.visibleTo(profile) }.associateBy { it.id }
    private val titles = titles.distinctBy { it.sourceKey }
    private val bySource = this.titles.associateBy { it.sourceKey }
    private val exclusiveCatalogs = this.custom.values.filter { it.exclusiveFrom.isNotEmpty() }
    private val exclusiveRows = exclusiveCatalogs.flatMapTo(hashSetOf()) { it.exclusiveFrom }
    private val memberships = this.titles.associate { it.sourceKey to CatalogClassification.memberships(it, preferences.minimumRating, today) }
    private val exclusiveBySource = buildMap<String, Set<String>> {
        this@CatalogBrowse.titles.forEach { title ->
            val hidden = exclusiveCatalogs.asSequence()
                .filter { it.contains(profile, title) }
                .flatMap { it.exclusiveFrom.asSequence() }.toSet()
            if (hidden.isNotEmpty()) put(title.sourceKey, hidden)
        }
    }

    fun filtersShelf(id: String): Boolean = id in exclusiveRows

    fun visibleInShelf(id: String, item: MediaItem): Boolean {
        if (!filtersShelf(id)) return true
        val source = catalogSource(item)
        if (source in bySource) return id !in exclusiveBySource[source].orEmpty()
        val local = catalogLocalTitle(item)
        return exclusiveCatalogs.none { id in it.exclusiveFrom && it.contains(profile, local) }
    }

    fun allowedInSearch(title: CatalogTitle): Boolean = custom.values.none {
        !it.searchable && it.contains(profile, title)
    }

    fun customCatalog(id: String): CatalogCustom? = custom[id]

    fun definitions(): List<CatalogDefinition> = Catalogs.all + custom.values.map {
        CatalogDefinition(it.id, it.name, CatalogGroup.Custom)
    }

    fun ordered(type: CatalogType, includeHidden: Boolean = false): List<CatalogDefinition> {
        val byId = definitions().filter { supports(custom[it.id]?.type ?: CatalogType.Both, type) }.associateBy { it.id }
        return preferences.ordered(byId.keys.toList(), type).mapNotNull { key ->
            val id = key.substringBefore('/')
            byId[id]?.takeIf { includeHidden || (id in preferences.enabled && key !in preferences.hidden) }
        }
    }

    /** Interleaved (Movies, Series) catalog sequence honoring unified [CatalogPreferences.order]. */
    fun orderedAll(includeHidden: Boolean = false): List<CatalogShelfEntry> {
        val pairs = buildMap<String, CatalogShelfEntry> {
            for (def in definitions()) {
                val allowed = custom[def.id]?.type ?: CatalogType.Both
                for (t in listOf(CatalogType.Movies, CatalogType.Series)) {
                    if (supports(allowed, t)) {
                        val entry = CatalogShelfEntry(def, t)
                        put(entry.key, entry)
                    }
                }
            }
        }
        return preferences.orderedEntries(pairs.keys.toList()).mapNotNull { key ->
            val entry = pairs[key] ?: return@mapNotNull null
            entry.takeIf { includeHidden || (entry.definition.id in preferences.enabled && key !in preferences.hidden) }
        }
    }

    fun query(
        id: String,
        type: CatalogType,
        search: String = "",
        sort: CatalogSort = preferences.sorts[CatalogPreferences.entry(id, type)] ?: CatalogSort.Recommended,
    ): List<CatalogTitle> {
        val curated = custom[id]
        val references = if (curated == null) emptyList() else (curated.references.values + curated.unavailableMembers.values)
            .filter(allowUnavailable)
            .filter { ref -> titles.none { it.workKey == ref.workKey || (ref.sourceKey.isNotBlank() && it.sourceKey == ref.sourceKey) } }
        val candidates = titles + references
        val results = candidates.asSequence().filter { supports(type, it.type) }
            .filter { search.isBlank() || it.title.contains(search.trim(), ignoreCase = true) }
            .filter { title ->
                if (curated != null) curated.contains(profile, title)
                else id !in exclusiveBySource[title.sourceKey].orEmpty() && when (id) {
                    "recently-added" -> title.sourceKey.isNotBlank()
                    "popular" -> title.votes > 0
                    "featured" -> title.votes > 0 || (title.rating ?: 0.0) >= 6.5 || !title.poster.isNullOrBlank()
                    "trending" -> title.workKey in trending
                    "continue-watching" -> title.sourceKey in continuing
                    "favorites" -> (MediaIdentity.parse(title.sourceKey) as? MediaIdentity.Telegram)?.chatId?.let { it in favoriteChats } == true
                    "telegram-library" -> MediaIdentity.parse(title.sourceKey) is MediaIdentity.Telegram
                    "torbox-library" -> MediaIdentity.parse(title.sourceKey) is MediaIdentity.TorBox
                    else -> id in memberships[title.sourceKey].orEmpty()
                }
            }
        val rating = compareByDescending<CatalogTitle> { it.rating }.thenByDescending { it.votes }
        val release = compareByDescending<CatalogTitle> { it.release(today) }
        val added = compareByDescending<CatalogTitle> { it.added }
        val name = compareBy<CatalogTitle> { it.title.lowercase() }
        val order = when (sort) {
            CatalogSort.Title -> name
            CatalogSort.Rating -> rating
            CatalogSort.Release -> release
            CatalogSort.Added -> added
            CatalogSort.Recommended -> when (id) {
                "top-rated" -> rating
                "latest-releases" -> release
                "popular" -> compareByDescending<CatalogTitle> { it.votes }.then(rating)
                "featured" -> compareByDescending<CatalogTitle> { it.rating ?: 0.0 }.thenByDescending { it.votes }.then(added)
                "trending" -> compareBy { trending[it.workKey] }
                else -> added
            }
        }
        return results.sortedWith(order.then(name).thenBy { it.sourceKey }).distinctBy { it.workKey }.toList()
    }
}
