package com.tmplayer.data

import com.tmplayer.online.MetaKind
import com.tmplayer.online.MetaProvider
import com.tmplayer.online.MetaRef
import com.tmplayer.online.MetaResult
import com.tmplayer.online.OnlineMetadata
import com.tmplayer.online.ScoreSource
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class CatalogSyncReport(
    val at: Long = 0,
    val processed: Int = 0,
    val updated: Int = 0,
    val errors: Int = 0,
)

@Serializable
data class CatalogIndex(
    val schema: Int = Catalogs.SCHEMA,
    val owner: String = "",
    val region: String = "IN",
    val titles: Map<String, CatalogTitle> = emptyMap(),
    val report: CatalogSyncReport = CatalogSyncReport(),
    val counts: Map<String, Int> = emptyMap(),
    val trending: Map<String, Int> = emptyMap(),
    val trendingAt: Long = 0,
    val minimumRating: Double = 7.0,

)

internal val catalogJson = Json { ignoreUnknownKeys = true }
internal inline fun <reified T> catalogDecode(value: String?, default: T): T =
    value?.let { runCatching { catalogJson.decodeFromString<T>(it) }.getOrNull() } ?: default

fun Profile.catalogPrincipal(): String = if (signedIn && !adding) "$id:$telegramId" else ""

fun catalogSource(item: MediaItem): String = item.identity?.key ?: MediaIdentity.Telegram(item.chatId, item.messageId).key

fun catalogLocalTitle(item: MediaItem): CatalogTitle {
    val correction = (VideoCorrections.of(item) ?: VideoCorrection())
    val query = VideoCorrections.queryOf(item)
    return CatalogTitle(
        sourceKey = catalogSource(item),
        type = if ((query ?: item.metaQuery)?.kind == MetaKind.Show) CatalogType.Series else CatalogType.Movies,
        title = correction.title ?: query?.title ?: item.title,
        year = query?.year,
        poster = correction.pick?.posterUrl,
        added = item.date,
        fingerprint = "${query?.cacheKey("en")}|${correction.encode()}",
    )
}

class CatalogSynchronizer(
    private val resolve: suspend (MediaItem, CatalogTitle, String, Boolean) -> CatalogTitle?,
    private val clock: () -> Long = System::currentTimeMillis,
    private val onlineTrending: suspend () -> Map<String, Int>? = { null },
) {
    private val mutex = Mutex()

    fun needsSync(inventory: Collection<MediaItem>, before: CatalogIndex, preferences: CatalogPreferences): Boolean {
        val now = clock()
        if (before.schema != Catalogs.SCHEMA || before.region != preferences.region ||
            before.minimumRating != preferences.minimumRating
        ) return true
        if ("trending" in preferences.enabled && now - before.trendingAt >= REFRESH_MS) return true
        val cloud = inventory.mapNotNullTo(hashSetOf()) { (it.identity as? MediaIdentity.TorBox)?.key }
        if (before.titles.keys.any { it.startsWith("torbox:") && it !in cloud }) return true
        return inventory.any { item ->
            val local = catalogLocalTitle(item)
            val old = before.titles[local.sourceKey]
            old == null || old.fingerprint != local.fingerprint || old.added != local.added ||
                if (old.checkedAt == 0L) now - before.report.at >= RETRY_MS else now - old.checkedAt >= REFRESH_MS
        }
    }

    suspend fun sync(
        inventory: Collection<MediaItem>,
        before: CatalogIndex,
        preferences: CatalogPreferences,
        full: Boolean,
        keepUnreachableTelegram: Boolean = false,
        progress: (Int) -> Unit = {},
    ): CatalogIndex = mutex.withLock {
        val now = clock()
        val currentSchema = before.schema == Catalogs.SCHEMA
        val sameRegion = currentSchema && before.region == preferences.region
        val after = LinkedHashMap<String, CatalogTitle>()
        val today = LocalDate.now()
        var errors = 0
        var processed = 0
        var updated = 0
        for (chunk in inventory.distinctBy(::catalogSource).chunked(4)) {
            val results = coroutineScope {
                chunk.map { item ->
                    async {
                        val local = catalogLocalTitle(item)
                        val old = before.titles[local.sourceKey]
                        val valid = old?.takeIf { currentSchema && it.fingerprint == local.fingerprint }
                        if (!full && sameRegion && valid != null && valid.checkedAt > 0 && now - valid.checkedAt in 0 until REFRESH_MS) {
                            return@async Triple(old, valid.copy(added = local.added), false)
                        }
                        val found = try {
                            resolve(item, local, preferences.region, full || (valid != null && now - valid.checkedAt >= REFRESH_MS))
                        } catch (cancel: CancellationException) {
                            throw cancel
                        } catch (_: Exception) {
                            null
                        }
                        val fallback = valid?.copy(
                            added = local.added,
                            providers = if (sameRegion) valid.providers else emptySet(),
                            checkedAt = 0,
                        ) ?: local
                        Triple(old, found?.copy(checkedAt = now) ?: fallback, found == null)
                    }
                }.awaitAll()
            }
            for ((old, title, failed) in results) {
                after[title.sourceKey] = title
                if (failed) errors++
                val oldGroups = old?.let { CatalogClassification.memberships(it, before.minimumRating, today) }.orEmpty()
                val newGroups = CatalogClassification.memberships(title, preferences.minimumRating, today)
                updated += (oldGroups - newGroups).size + (newGroups - oldGroups).size
            }
            processed += results.size
            progress(processed)
        }
        if (keepUnreachableTelegram && currentSchema) {
            before.titles.forEach { (key, title) ->
                if (key !in after && MediaIdentity.parse(key) is MediaIdentity.Telegram) {
                    after[key] = if (sameRegion) title else title.copy(providers = emptySet(), checkedAt = 0)
                }
            }
        }
        val counts = HashMap<String, MutableSet<String>>()
        for (title in after.values) {
            for (group in CatalogClassification.memberships(title, preferences.minimumRating, today)) {
                counts.getOrPut(CatalogPreferences.entry(group, title.type)) { hashSetOf() }.add(title.workKey)
            }
        }
        updated += (before.titles.keys - after.keys).sumOf { key ->
            CatalogClassification.memberships(before.titles.getValue(key), before.minimumRating, today).size
        }
        val trend = if ("trending" in preferences.enabled && (full || now - before.trendingAt >= REFRESH_MS)) {
            onlineTrending()
        } else null
        CatalogIndex(
            region = preferences.region, titles = after, report = CatalogSyncReport(now, processed, updated, errors),
            counts = counts.mapValues { it.value.size },
            trending = trend ?: before.trending,
            trendingAt = if (trend == null) before.trendingAt else now,
            minimumRating = preferences.minimumRating,
        )
    }

    companion object {
        const val REFRESH_MS = 24L * 60 * 60 * 1000
        private const val RETRY_MS = 15L * 60 * 1000

        fun online(engine: OnlineMetadata?) = CatalogSynchronizer(resolve = resolver@{ item, local, region, refresh ->
            val correction = (VideoCorrections.of(item) ?: VideoCorrection())
            val query = VideoCorrections.queryOf(item)
            if (query == null) return@resolver local
            if (engine == null) return@resolver null
            when (val match = engine.lookup(query)) {
                MetaResult.NoMatch -> local
                MetaResult.Unavailable, MetaResult.Off -> null
                is MetaResult.Found -> {
                    val info = match.info
                    val details = if (info.provider == MetaProvider.Omdb) engine.extras(info) else engine.catalogExtras(info, refresh)
                    if (details == null) return@resolver null
                    val rating = details.rating ?: details.scores.firstOrNull {
                        it.source in setOf(ScoreSource.Imdb, ScoreSource.AniList, ScoreSource.TvMaze)
                    }?.let { if (it.outOfHundred) it.value / 10.0 else it.value }
                    local.copy(
                        type = if (info.kind == MetaKind.Show) CatalogType.Series else CatalogType.Movies,
                        workKey = if (correction.separate) local.sourceKey else MetaRef.matchKey(info.provider, info.kind, info.id),
                        title = correction.title ?: info.title,
                        year = info.year ?: local.year,
                        poster = correction.pick?.posterUrl ?: info.posterUrl,
                        language = details.originalLanguage,
                        countries = details.productionCountries,
                        genres = details.catalogGenres + details.genres,
                        anime = info.provider == MetaProvider.AniList,
                        providers = details.watchProviders[region].orEmpty().toSet(),
                        rating = rating,
                        votes = details.voteCount ?: 0,
                        releases = listOfNotNull(info.date, info.episode?.airDate, details.lastEpisodeDate).toSet(),
                    )
                }
            }
        }, onlineTrending = {
            engine?.discover(com.tmplayer.online.DiscoveryFeed.Weekly)?.titles?.withIndex()?.associate { (position, title) ->
                MetaRef.matchKey(MetaProvider.Tmdb, title.kind, title.candidate.id) to position
            }
        })
    }
}

class CatalogRepository internal constructor(private val settings: SettingsStore, private val profile: Profile) {
    val principal = profile.catalogPrincipal()
    private val stamp = Accounts.stamp
    private fun current() = principal.isNotBlank() && stamp == Accounts.stamp && principal == Accounts.active.catalogPrincipal()

    val preferences: Flow<CatalogPreferences> = settings.catalogPreferences.map {
        if (!current()) CatalogPreferences()
        else if (it.updatedAt == 0L) it.copy(enabled = it.enabled + Catalogs.automatic
            .filter { definition -> definition.group == CatalogGroup.OTT }.map { definition -> definition.id })
        else it
    }
    val index: Flow<CatalogIndex> = settings.catalogIndex.map { if (current() && it.owner == principal) it else CatalogIndex() }
    val custom: Flow<List<CatalogCustom>> = settings.visibleCatalogs(principal)

    suspend fun configure(change: (CatalogPreferences) -> CatalogPreferences) {
        if (current()) settings.editCatalogPreferences(stamp) { stored ->
            val initial = if (stored.updatedAt == 0L) stored.copy(
                enabled = stored.enabled + Catalogs.automatic
                    .filter { definition -> definition.group == CatalogGroup.OTT }
                    .map { definition -> definition.id },
            ) else stored
            change(initial)
        }
    }

    suspend fun saveIndex(value: CatalogIndex) {
        if (current()) settings.saveCatalogIndex(stamp, value.copy(owner = principal))
    }

    suspend fun create(name: String, description: String, type: CatalogType, artwork: String): String? {
        if (!current() || name.isBlank()) return null
        val id = UUID.randomUUID().toString()
        settings.editCustomCatalogs(stamp) {
            it + CatalogCustom(id, principal, name.trim(), description.trim(), artwork.trim(), type)
        }
        configure { it.copy(enabled = it.enabled + id) }
        return id
    }

    suspend fun edit(id: String, change: (CatalogCustom) -> CatalogCustom?) {
        if (!current()) return
        settings.editCustomCatalogs(stamp) { catalogs ->
            catalogs.mapNotNull { old ->
                if (old.id != id || old.owner != principal) old
                else change(old)?.copy(id = old.id, owner = principal)
            }
        }
    }

    suspend fun delete(id: String) = edit(id) { null }

    suspend fun addTitle(id: String, title: CatalogTitle) = edit(id) { catalog ->
        if (!supports(catalog.type, title.type)) catalog
        else if (title.sourceKey.isBlank()) catalog.copy(references = catalog.references + (title.workKey to title))
        else catalog.copy(
            members = catalog.members + title.sourceKey,
            unavailableMembers = catalog.unavailableMembers + (title.sourceKey to title.copy(
                countries = emptySet(), genres = emptySet(), providers = emptySet(), fingerprint = "",
            )),
            sharedWorks = if (title.workKey != title.sourceKey) catalog.sharedWorks + title.workKey else catalog.sharedWorks,
        )
    }

    suspend fun removeTitle(id: String, title: CatalogTitle) {
        val linked = index.first().titles.values.filter { it.workKey == title.workKey }.map { it.sourceKey }
        edit(id) { catalog ->
            catalog.copy(
                members = catalog.members - (linked + title.sourceKey).toSet(),
                unavailableMembers = catalog.unavailableMembers - (linked + title.sourceKey).toSet(),
                sharedWorks = catalog.sharedWorks - title.workKey,
                references = catalog.references - title.workKey,
            )
        }
    }

    suspend fun resolveTelegram(title: CatalogTitle): MediaItem? {
        val source = MediaIdentity.parse(title.sourceKey) as? MediaIdentity.Telegram ?: return null
        if (!current() || !KidsLock.allows(ChatGate.awaitBrowsing(), source.chatId)) return null
        return withTimeoutOrNull(4_000) {
            val session = Td.awaitAuthorizedSession()
            if (session.owner != stamp || !current()) return@withTimeoutOrNull null
            val media = ChatRepository(session.client).mediaItem(source.chatId, source.messageId)
            media?.takeIf { session.isCurrent() && current() && KidsLock.allows(ChatGate.browsing.value, source.chatId) }
        }
    }

    suspend fun searchGroups(groups: List<ResultGroup>): List<ResultGroup> {
        if (!current()) return emptyList()
        val catalogs = custom.first().filter { !it.searchable }
        if (catalogs.isEmpty()) return groups
        val indexed = index.first().titles
        if (!current()) return emptyList()
        val browse = CatalogBrowse(principal, CatalogPreferences(), catalogs, emptyList())
        return groups.mapNotNull { group ->
            val copies = group.copies.filter { item ->
                val title = indexed[catalogSource(item)] ?: catalogLocalTitle(item)
                browse.allowedInSearch(title)
            }
            group.copy(copies = copies).takeIf { copies.isNotEmpty() }
        }
    }
}
