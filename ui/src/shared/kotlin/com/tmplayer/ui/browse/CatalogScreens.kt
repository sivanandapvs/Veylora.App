package com.tmplayer.ui.browse

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.tmplayer.data.Accounts
import com.tmplayer.data.AccountStamp
import com.tmplayer.data.AddedChats
import com.tmplayer.data.AddedChoice
import com.tmplayer.data.CatalogBrowse
import com.tmplayer.data.CatalogCustom
import com.tmplayer.data.CatalogDefinition
import com.tmplayer.data.CatalogGroup
import com.tmplayer.data.CatalogPreferences
import com.tmplayer.data.CatalogRepository
import com.tmplayer.data.CatalogShelfEntry
import com.tmplayer.data.CatalogSort
import com.tmplayer.data.CatalogSyncReport
import com.tmplayer.data.CatalogSynchronizer
import com.tmplayer.data.CatalogTitle
import com.tmplayer.data.CatalogType
import com.tmplayer.data.CatalogVisibility
import com.tmplayer.data.Catalogs
import com.tmplayer.data.HomeRow
import com.tmplayer.data.KidsLock
import com.tmplayer.data.MediaIdentity
import com.tmplayer.data.MediaItem
import com.tmplayer.data.Profile
import com.tmplayer.data.SettingsStore
import com.tmplayer.data.ShelfEntry
import com.tmplayer.data.Td
import com.tmplayer.data.catalogLocalTitle
import com.tmplayer.data.catalogPrincipal
import com.tmplayer.data.catalogSource
import com.tmplayer.online.KnownMedia
import com.tmplayer.online.MetaKind
import com.tmplayer.online.MetaMatch
import com.tmplayer.online.MetaProvider
import com.tmplayer.online.MetaRef
import com.tmplayer.online.OnlineMetadata
import com.tmplayer.ui.components.Cover
import com.tmplayer.ui.components.PosterArt
import com.tmplayer.ui.components.ProgressLine
import com.tmplayer.ui.components.TileBadge
import com.tmplayer.ui.i18n.LocalStrings
import com.tmplayer.ui.icons.TmIcons
import com.tmplayer.ui.online.MetaPicture
import com.tmplayer.ui.theme.Corner
import com.tmplayer.ui.theme.Tone
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class CatalogPage(val id: String, val type: CatalogType)
private const val PAGE_SIZE = 36
private val QUICK_REGIONS = listOf("IN", "US", "GB", "CA", "AU", "DE", "FR", "JP", "KR")

class CatalogHome internal constructor(
    internal val repository: CatalogRepository,
    internal val preferences: CatalogPreferences,
    internal val browse: CatalogBrowse,
    internal val inventory: Map<String, MediaItem>,
    val titles: List<CatalogTitle>,
    internal val custom: List<CatalogCustom>,
    internal val profiles: List<Profile>,
    internal val report: CatalogSyncReport,
    internal val running: Boolean,
    internal val processed: Int,
    internal val error: String?,
    internal val sync: (Boolean) -> Unit,
    internal val cancel: () -> Unit,
    internal val play: (MediaItem) -> Unit,
    internal val navigation: CatalogNavigation,
    internal val progress: Map<String, Float> = emptyMap(),
) {
    internal fun open(id: String, type: CatalogType) { navigation.opened = CatalogPage(id, type) }

    fun openSettings() { navigation.settings = true }

    fun openCategories() { navigation.categories = true }

    fun matchLibrary(tmdbId: String, kind: MetaKind, title: String, year: Int?): CatalogTitle? {
        val workKey = MetaRef.matchKey(MetaProvider.Tmdb, kind, tmdbId)
        val exact = titles.filter { it.workKey == workKey }
        if (exact.isNotEmpty()) {
            return exact.firstOrNull { it.sourceKey in inventory } ?: exact.first()
        }
        val expectedType = if (kind == MetaKind.Film) CatalogType.Movies else CatalogType.Series
        val normalized = MetaMatch.normalise(title)
        if (normalized.isBlank()) return null
        val byTitle = titles.filter { candidate ->
            candidate.type == expectedType &&
                MetaMatch.normalise(candidate.title) == normalized &&
                (year == null || candidate.year == null || candidate.year == year)
        }
        return byTitle.firstOrNull { it.sourceKey in inventory } ?: byTitle.firstOrNull()
    }

    suspend fun playDiscoveryTitle(title: CatalogTitle): Boolean {
        inventory[title.sourceKey]?.let { item ->
            play(item)
            return true
        }
        val resolved = repository.resolveTelegram(title) ?: return false
        play(resolved)
        return true
    }

    fun libraryItems(id: String, items: List<MediaItem>): List<MediaItem> =
        if (browse.filtersShelf(id)) items.filter { browse.visibleInShelf(id, it) } else items

    fun homeRows(rows: List<HomeRow>): List<HomeRow> = rows.map { row ->
        val shelves = defaultShelves(row)
        if (shelves.none(browse::filtersShelf)) row else when (row) {
            is HomeRow.Recent -> row.copy(entries = homeEntries(row, row.entries), extraEntries = homeEntries(row, row.extraEntries))
            is HomeRow.Continue -> row.copy(
                records = row.records.filter { browse.visibleInShelf("continue-watching", it.toMediaItem()) },
                more = row.more.filter { browse.visibleInShelf("continue-watching", it.toMediaItem()) },
            )
            is HomeRow.Chat -> row.copy(
                entries = homeEntries(row, row.entries),
                more = row.more.filter { item -> shelves.all { browse.visibleInShelf(it, item) } },
            )
            is HomeRow.TorBox -> row.copy(entries = homeEntries(row, row.entries))
            is HomeRow.Unified -> row.copy(entries = homeEntries(row, row.entries))
            is HomeRow.WatchLater, is HomeRow.NewEpisodes -> row
        }
    }

    fun homeEntries(row: HomeRow, entries: List<ShelfEntry>): List<ShelfEntry> {
        val shelves = defaultShelves(row)
        if (shelves.none(browse::filtersShelf)) return entries
        return entries.filter { entry ->
            val item = when (entry) {
                is ShelfEntry.File -> entry.item
                is ShelfEntry.Show -> entry.series.cover
            }
            shelves.all { browse.visibleInShelf(it, item) }
        }
    }

    private fun defaultShelves(row: HomeRow): List<String> = when (row) {
        is HomeRow.Recent -> listOf("recently-added")
        is HomeRow.Continue -> listOf("continue-watching")
        is HomeRow.Chat -> listOf("telegram-library", "favorites")
        is HomeRow.TorBox -> listOf("torbox-library")
        is HomeRow.Unified -> listOf("recently-added")
        is HomeRow.WatchLater, is HomeRow.NewEpisodes -> emptyList()
    }

    @Composable
    fun Overlay() {
        val pendingRequest by CatalogRequests.pending.collectAsState()
        LaunchedEffect(pendingRequest) {
            when (CatalogRequests.take()) {
                CatalogScreenRequest.Categories -> navigation.categories = true
                CatalogScreenRequest.Settings -> navigation.settings = true
                null -> Unit
            }
        }
        if (navigation.categories) CatalogCategories(this) { navigation.categories = false }
        if (navigation.settings) CatalogSettings(this) { navigation.settings = false }
        val page = navigation.opened
        if (page != null) CatalogDetails(this, page.id, page.type) { navigation.opened = null }
    }
}

@Composable
fun rememberCatalogHome(
    settings: SettingsStore,
    torBox: List<MediaItem> = emptyList(),
    onPlay: (MediaItem) -> Unit,
): CatalogHome? {
    val accountList = Accounts.book?.list?.collectAsState()?.value
    val profile = accountList?.active ?: Accounts.active
    val stamp = Accounts.stamp
    val principal = profile.catalogPrincipal()
    if (principal.isBlank()) return null
    return key(stamp, principal) {
        catalogHomeForProfile(settings, profile, accountList?.profiles.orEmpty(), stamp, principal, torBox, onPlay)
    }
}

@Composable
private fun catalogHomeForProfile(
    settings: SettingsStore,
    profile: Profile,
    profiles: List<Profile>,
    stamp: AccountStamp,
    principal: String,
    torBox: List<MediaItem>,
    onPlay: (MediaItem) -> Unit,
): CatalogHome? {
    val repository = remember(settings) { settings.catalogs(profile) }
    val prefs by repository.preferences.collectAsState(initial = null)
    val cached by repository.index.collectAsState(initial = null)
    val custom by repository.custom.collectAsState(initial = emptyList())
    val knownVersion by KnownMedia.version.collectAsState()
    val kids by settings.kidsAllowedChats.collectAsState(initial = null)
    val added by settings.addedChats.collectAsState(initial = AddedChoice())
    val corrections by settings.corrections.collectAsState(initial = emptyMap())
    val history by settings.continueWatching.collectAsState(initial = emptyList())
    val favorites by settings.favorites.collectAsState(initial = emptySet())
    val downloads by settings.downloadHistory.collectAsState(initial = emptyList())
    val connected by Td.connected.collectAsState()
    val allowed = AddedChats.gate(kids, added.ids)
    val engine = OnlineMetadata.current
    val online = engine?.settings?.collectAsState()?.value?.enabled == true
    val inventory by produceState(emptyMap<String, MediaItem>(), history, downloads, torBox, knownVersion, allowed) {
        value = withContext(Dispatchers.Default) {
            ((history + downloads).map { it.toMediaItem() }.filter { it.identity !is MediaIdentity.TorBox } +
                KnownMedia.owned(principal) + torBox)
                .filter { it.identity is MediaIdentity.TorBox || KidsLock.allows(allowed, it.chatId) }
                .associateBy(::catalogSource)
        }
    }

    val preferences = prefs ?: return null
    val index = cached ?: return null
    val sync = remember(stamp, principal) { CatalogSyncWork.current(stamp, principal) }
    val synchronizer = remember(engine) { CatalogSynchronizer.online(engine) }
    val start: (Boolean) -> Unit = { full ->
        if (sync.job?.isActive != true && stamp == Accounts.stamp) {
            sync.job = Accounts.profileScope.launch {
                sync.running = true
                sync.processed = 0
                sync.error = null
                try {
                    val result = withContext(Dispatchers.IO) {
                        synchronizer.sync(inventory.values, index, preferences, full, keepUnreachableTelegram = !full || !connected) {
                            sync.processed = it
                        }
                    }
                    repository.saveIndex(result)
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    sync.error = "Catalog sync failed. Select Sync to retry."
                } finally {
                    sync.running = false
                }
            }
        }
    }
    val latestStart by rememberUpdatedState(start)
    val latestIndex by rememberUpdatedState(index)
    val needsRegion = index.region != preferences.region
    val allowedTitle: (CatalogTitle) -> Boolean = { title ->
        val telegram = MediaIdentity.parse(title.sourceKey) as? MediaIdentity.Telegram
        telegram == null || KidsLock.allows(allowed, telegram.chatId)
    }
    LaunchedEffect(inventory, preferences.region, preferences.minimumRating, online, corrections, "trending" in preferences.enabled) {
        // Metadata classification can run for a TorBox-only inventory too; Telegram being
        // disconnected must not prevent OTT provider shelves from being populated.
        if (inventory.isEmpty() || !online) return@LaunchedEffect
        delay(1600)
        while (sync.job?.isActive == true) sync.job?.join()
        val snapshot = latestIndex
        if (withContext(Dispatchers.Default) { synchronizer.needsSync(inventory.values, snapshot, preferences) }) {
            latestStart(false)
        }
    }
    val titles by produceState(emptyList<CatalogTitle>(), index, inventory, needsRegion, knownVersion, corrections, connected, allowed) {
        value = withContext(Dispatchers.Default) {
            val current = inventory.values.map { item ->
                val local = catalogLocalTitle(item)
                val saved = index.titles[local.sourceKey]?.takeIf {
                    index.schema == Catalogs.SCHEMA && it.fingerprint == local.fingerprint
                }
                when {
                    saved == null -> local
                    needsRegion -> saved.copy(providers = emptySet(), added = local.added)
                    else -> saved.copy(added = local.added)
                }
            }
            val saved = if (index.schema != Catalogs.SCHEMA) emptyList() else index.titles.values.filter {
                it.sourceKey !in inventory && MediaIdentity.parse(it.sourceKey) is MediaIdentity.Telegram
            }.map { if (needsRegion) it.copy(providers = emptySet()) else it }
            (current + saved).filter(allowedTitle)
        }
    }
    val progressMap = remember(history) {
        history.associate { catalogSource(it.toMediaItem()) to it.fraction }
    }
    val initialBrowse = remember(principal) { CatalogBrowse(principal, CatalogPreferences(), emptyList(), emptyList()) }
    val visibleTitles = remember(titles, allowed, needsRegion) {
        titles.filter(allowedTitle).map { if (needsRegion) it.copy(providers = emptySet()) else it }
    }
    val browse by key(custom, allowed, preferences.region) {
        produceState(initialBrowse, preferences, visibleTitles, index.trending, history, favorites) {
            value = withContext(Dispatchers.Default) { CatalogBrowse(
                principal, preferences, custom, visibleTitles, trending = index.trending,
                continuing = history.mapTo(hashSetOf()) { catalogSource(it.toMediaItem()) },
                favoriteChats = favorites,
                allowUnavailable = allowedTitle,
            ) }
        }
    }
    val play by rememberUpdatedState(onPlay)
    val navigation = remember { CatalogNavigation() }
    return CatalogHome(
        repository = repository,
        preferences = preferences,
        browse = browse,
        inventory = inventory,
        titles = visibleTitles,
        custom = custom,
        profiles = profiles,
        report = index.report,
        running = sync.running,
        processed = sync.processed,
        error = sync.error,
        sync = start,
        cancel = { sync.job?.cancel() },
        play = { play(it) },
        navigation = navigation,
        progress = progressMap,
    )
}

private class CatalogSyncWork(private val stamp: AccountStamp, private val principal: String) {
    var job: Job? = null
    var running by mutableStateOf(false)
    var processed by mutableIntStateOf(0)
    var error by mutableStateOf<String?>(null)

    companion object {
        private var active: CatalogSyncWork? = null

        @Synchronized
        fun current(stamp: AccountStamp, principal: String): CatalogSyncWork {
            val previous = active
            if (previous?.stamp == stamp && previous.principal == principal) return previous
            previous?.job?.cancel()
            return CatalogSyncWork(stamp, principal).also { active = it }
        }
    }
}

enum class CatalogScreenRequest { Categories, Settings }

object CatalogRequests {
    private val _pending = MutableStateFlow<CatalogScreenRequest?>(null)
    val pending: StateFlow<CatalogScreenRequest?> = _pending.asStateFlow()

    fun askCategories() { _pending.value = CatalogScreenRequest.Categories }

    fun askSettings() { _pending.value = CatalogScreenRequest.Settings }

    fun take(): CatalogScreenRequest? = _pending.value.also { _pending.value = null }
}

internal class CatalogNavigation {
    var settings by mutableStateOf(false)
    var categories by mutableStateOf(false)
    var opened by mutableStateOf<CatalogPage?>(null)
}

fun LazyListScope.catalogShelves(home: CatalogHome?, side: Dp) {
    if (home == null) return
    item("catalog-settings") {
        val s = LocalStrings.current
        Row(
            Modifier.fillMaxWidth().padding(horizontal = side, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(
                onClick = { home.openSettings() },
                shape = CircleShape,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Icon(TmIcons.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(s.catalogsSettingsTitle)
            }
            OutlinedButton(
                onClick = { home.openCategories() },
                shape = CircleShape,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Icon(TmIcons.Grid, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(s.catalogsCategoriesHeading)
            }
        }
    }
    for (entry in home.browse.orderedAll()) {
        val definition = entry.definition
        val id = definition.id
        val type = entry.type
        item("catalog/$id/$type") {
            val s = LocalStrings.current
            val titles by catalogResults(home.browse, id, type)
            val shelf = titles ?: emptyList()
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = side),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            catalogName(definition, type),
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = Tone.text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (definition.group == CatalogGroup.OTT) {
                            Text(
                                s.catalogsOttAttribution(region = home.preferences.region),
                                style = MaterialTheme.typography.labelSmall,
                                color = Tone.muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    TextButton(onClick = { home.open(id, type) }) { Text(s.homeSeeAll) }
                }
                when {
                    titles == null || (shelf.isEmpty() && home.running) ->
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = side))
                    shelf.isEmpty() -> Text(
                        emptyMessage(definition, home.preferences.region, s),
                        Modifier.padding(horizontal = side),
                        style = MaterialTheme.typography.bodySmall,
                        color = Tone.muted,
                    )
                    else -> LazyRow(
                        contentPadding = PaddingValues(horizontal = side),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(shelf.take(18), key = { "${it.workKey}:${it.sourceKey}" }) { title ->
                            val item = home.inventory[title.sourceKey]
                            CatalogPoster(
                                title = title,
                                item = item,
                                progressFraction = home.progress[title.sourceKey] ?: 0f,
                                modifier = Modifier.width(114.dp),
                            ) {
                                if (item == null) home.open(id, type) else home.play(item)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun catalogName(definition: CatalogDefinition, type: CatalogType) =
    if (type == CatalogType.Both) definition.name else "${definition.name} ${type.name}"

private fun emptyMessage(definition: CatalogDefinition, region: String, s: com.tmplayer.i18n.Messages) =
    if (definition.group == CatalogGroup.OTT) s.catalogsEmptyOtt(region = region) else s.catalogsEmptyMatching

@Composable
private fun catalogResults(
    browse: CatalogBrowse, id: String, type: CatalogType, search: String = "", sort: CatalogSort? = null,
): State<List<CatalogTitle>?> = key(browse, id, type) {
    produceState<List<CatalogTitle>?>(null, search, sort) {
        value = withContext(Dispatchers.Default) {
            if (sort == null) browse.query(id, type, search) else browse.query(id, type, search, sort)
        }
    }
}

@Composable
private fun CatalogWindow(title: String, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val s = LocalStrings.current
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val first = remember { FocusRequester() }
        Surface(
            Modifier.widthIn(max = 980.dp).fillMaxWidth(0.96f).fillMaxHeight(0.94f),
            color = Tone.surface,
            contentColor = Tone.text,
            shape = RoundedCornerShape(Corner.ExtraLarge),
        ) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall, color = Tone.text)
                    TextButton(onClose, Modifier.focusRequester(first)) { Text(s.catalogsClose) }
                }
                content()
            }
        }
        LaunchedEffect(Unit) { first.requestFocus() }
    }
}

@Composable
private fun CatalogPoster(
    title: CatalogTitle,
    item: MediaItem?,
    progressFraction: Float = 0f,
    modifier: Modifier = Modifier,
    action: () -> Unit,
) {
    val s = LocalStrings.current
    val formatter = s.messages.formatter
    val shape = RoundedCornerShape(Corner.Large)
    OutlinedCard(
        onClick = action,
        modifier = modifier,
        shape = shape,
        colors = CardDefaults.outlinedCardColors(containerColor = Tone.surface, contentColor = Tone.text),
        border = BorderStroke(1.dp, Tone.outline),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(shape)) {
            PosterArt(
                item?.miniThumbnail,
                item?.thumbnailFileId ?: 0,
                Cover(title.title, null, 0),
                title.poster,
                Modifier.fillMaxSize(),
            )
            val cornerBadge = item?.qualityTags?.firstOrNull()
                ?: if (item?.identity is MediaIdentity.TorBox) s.homeProviderTorbox else null
            if (cornerBadge != null) {
                TileBadge(cornerBadge, Modifier.align(Alignment.TopStart).padding(6.dp))
            }
            title.rating?.takeIf { it > 0.0 }?.let { score ->
                TileBadge(
                    "★ ${formatter.decimal(score, 1)}",
                    Modifier.align(Alignment.TopEnd).padding(6.dp),
                )
            }
            if (progressFraction > 0f) {
                ProgressLine(progressFraction, Modifier.align(Alignment.BottomCenter), inset = 6.dp)
            }
        }
        Column(Modifier.padding(horizontal = 8.dp, vertical = 7.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                title.title,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = Tone.text,
            )
            val detailParts = buildList {
                title.year?.let { add(formatter.number(it)) }
                title.genres.firstOrNull()?.let { add(it) }
                item?.durationSec?.takeIf { it > 0 }?.let { add(formatter.duration(it.toLong())) }
            }
            if (detailParts.isNotEmpty()) {
                Text(
                    detailParts.joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = Tone.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CatalogCategories(home: CatalogHome, close: () -> Unit) {
    val s = LocalStrings.current
    var type by remember { mutableStateOf(CatalogType.Movies) }
    val allDefs = remember(home.browse) { home.browse.definitions() }
    val counts by produceState(emptyMap<String, Int>(), home.browse, type) {
        value = withContext(Dispatchers.Default) {
            allDefs.associate { it.id to home.browse.query(it.id, type).size }
        }
    }
    CatalogWindow(s.catalogsCategoriesHeading, close) {
        Text(s.catalogsCategoriesBlurb, style = MaterialTheme.typography.bodyMedium, color = Tone.muted)
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            CatalogTypeChips(type, CatalogType.Both, includeBoth = true) { type = it }
            TextButton(onClick = { home.openSettings() }) { Text(s.catalogsSettingsTitle) }
        }
        val groups = listOf(
            CatalogGroup.Language to s.catalogsGroupLanguage,
            CatalogGroup.Smart to s.catalogsGroupSmart,
            CatalogGroup.OTT to "${s.catalogsGroupOtt} (${home.preferences.region})",
            CatalogGroup.Default to s.catalogsGroupDefault,
            CatalogGroup.Custom to s.catalogsGroupCustom,
        )
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            groups.forEach { (group, groupLabel) ->
                val defs = allDefs.filter { it.group == group }
                if (defs.isEmpty()) return@forEach
                item("cat-group-${group.name}") {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Tone.surfaceHigh, contentColor = Tone.text),
                        shape = RoundedCornerShape(Corner.Large),
                    ) {
                        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(groupLabel, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold))
                                Surface(
                                    color = Tone.surface,
                                    shape = CircleShape,
                                    border = BorderStroke(1.dp, Tone.outline),
                                ) {
                                    Text(
                                        s.messages.formatter.number(defs.size),
                                        Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Tone.muted,
                                    )
                                }
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                defs.forEach { def ->
                                    val count = counts[def.id]
                                    val enabled = def.id in home.preferences.enabled
                                    FilterChip(
                                        selected = enabled,
                                        onClick = { home.open(def.id, type) },
                                        label = {
                                            val countText = count?.let { " · ${s.messages.formatter.number(it)}" }.orEmpty()
                                            Text("${def.name}$countText")
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CatalogDetails(home: CatalogHome, id: String, initialType: CatalogType, close: () -> Unit) {
    val s = LocalStrings.current
    val definition = home.browse.definitions().firstOrNull { it.id == id } ?: return
    val custom = home.browse.customCatalog(id)
    var type by remember(id, initialType) { mutableStateOf(initialType) }
    var search by remember(id) { mutableStateOf("") }
    var selected by remember(id) { mutableStateOf<CatalogTitle?>(null) }
    var opening by remember(id) { mutableStateOf(false) }
    val key = CatalogPreferences.entry(id, type)
    val sort = home.preferences.sorts[key] ?: CatalogSort.Recommended
    val scope = rememberCoroutineScope()
    var limit by remember(id, type, search, sort) { mutableIntStateOf(PAGE_SIZE) }
    val results by catalogResults(home.browse, id, type, search, sort)
    CatalogWindow(catalogName(definition, type), close) {
        Text(
            custom?.description?.ifBlank { definition.group.label(s) } ?: definition.group.label(s),
            color = Tone.muted,
            style = MaterialTheme.typography.bodyMedium,
        )
        custom?.artwork?.takeIf { it.startsWith("https://image.tmdb.org/t/p/") }?.let {
            MetaPicture(it, Modifier.size(48.dp, 72.dp))
        }
        if (definition.group == CatalogGroup.OTT) {
            Text(
                s.catalogsOttAttribution(region = home.preferences.region),
                style = MaterialTheme.typography.labelMedium,
                color = Tone.muted,
            )
        }
        CatalogTypeChips(type, custom?.type ?: CatalogType.Both) { type = it }
        OutlinedTextField(
            value = search,
            onValueChange = { search = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(s.catalogsSearchCatalog) },
            singleLine = true,
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(CatalogSort.entries) { choice ->
                FilterChip(sort == choice, {
                    scope.launch { home.repository.configure { it.copy(sorts = it.sorts + (key to choice)) } }
                }, { Text(choice.name) })
            }
        }
        val matches = results
        when {
            matches == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            matches.isEmpty() -> Text(emptyMessage(definition, home.preferences.region, s), color = Tone.muted)
            else -> LazyVerticalGrid(
                GridCells.Adaptive(114.dp),
                Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(matches.take(limit), key = { "${it.workKey}:${it.sourceKey}" }) { title ->
                    val item = home.inventory[title.sourceKey]
                    CatalogPoster(title, item, home.progress[title.sourceKey] ?: 0f) {
                        if (item != null) home.play(item)
                        else if (!opening) scope.launch {
                            opening = true
                            try {
                                val resolved = home.repository.resolveTelegram(title)
                                if (resolved == null) selected = title else home.play(resolved)
                            } finally {
                                opening = false
                            }
                        }
                    }
                }
            }
        }
        if (matches != null && matches.size > limit) {
            TextButton(onClick = { limit += PAGE_SIZE }) {
                Text(s.catalogsLoadMore(count = matches.size - limit))
            }
        }
        if (opening) LinearProgressIndicator(Modifier.fillMaxWidth())
        home.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
    selected?.let { title ->
        AlertDialog(
            onDismissRequest = { selected = null },
            title = { Text(title.title) },
            text = { Text(s.catalogsUnavailableBody) },
            confirmButton = { TextButton({ selected = null }) { Text(s.commonOk) } },
        )
    }
}

@Composable
private fun CatalogTypeChips(
    selected: CatalogType,
    allowed: CatalogType,
    includeBoth: Boolean = true,
    onSelect: (CatalogType) -> Unit,
) {
    val s = LocalStrings.current
    val types = if (allowed == CatalogType.Both) {
        CatalogType.entries.filter { includeBoth || it != CatalogType.Both }
    } else listOf(allowed)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        types.forEach { type ->
            val label = when (type) {
                CatalogType.Both -> s.catalogsTypeBoth
                CatalogType.Movies -> s.catalogsTypeMovies
                CatalogType.Series -> s.catalogsTypeSeries
            }
            FilterChip(selected == type, { onSelect(type) }, { Text(label) })
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CatalogSettings(home: CatalogHome, close: () -> Unit) {
    val s = LocalStrings.current
    val scope = rememberCoroutineScope()
    val prefs = home.preferences
    var type by remember { mutableStateOf(CatalogType.Movies) }
    var orderFilter by remember { mutableStateOf<CatalogType?>(null) }
    var tab by remember { mutableIntStateOf(0) }
    var region by remember(prefs.region) { mutableStateOf(prefs.region) }
    var rating by remember(prefs.minimumRating) { mutableStateOf(prefs.minimumRating.toString()) }
    var editing by remember { mutableStateOf<String?>(null) }
    var creating by remember { mutableStateOf(false) }

    val orderedCombined = remember(home.browse, orderFilter) {
        when (orderFilter) {
            null -> home.browse.orderedAll(includeHidden = true)
            CatalogType.Movies -> home.browse.ordered(CatalogType.Movies, includeHidden = true)
                .map { CatalogShelfEntry(it, CatalogType.Movies) }
            CatalogType.Series -> home.browse.ordered(CatalogType.Series, includeHidden = true)
                .map { CatalogShelfEntry(it, CatalogType.Series) }
            CatalogType.Both -> home.browse.orderedAll(includeHidden = true)
        }
    }
    val counts by produceState(emptyMap<String, Int>(), home.browse, type) {
        value = withContext(Dispatchers.Default) {
            home.browse.definitions().associate { it.id to home.browse.query(it.id, type).size }
        }
    }
    CatalogWindow(s.catalogsSettingsTitle, close) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(listOf(s.catalogsAutomatic, s.catalogsOrderAndHide, s.catalogsCustom).withIndex().toList()) { (i, name) ->
                FilterChip(tab == i, { tab = i }, { Text(name) })
            }
        }
        if (tab == 0) CatalogTypeChips(type, CatalogType.Both, includeBoth = false) { type = it }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when (tab) {
                0 -> {
                    item("sync") {
                        Card(colors = CardDefaults.cardColors(containerColor = Tone.surfaceHigh, contentColor = Tone.text)) {
                            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Button(onClick = { home.sync(false) }, enabled = !home.running) { Text(s.catalogsSyncNow) }
                                    OutlinedButton(onClick = { home.sync(true) }, enabled = !home.running) { Text(s.catalogsFullRebuild) }
                                    if (home.running) TextButton(onClick = home.cancel) { Text(s.commonCancel) }
                                }
                                if (home.running) {
                                    LinearProgressIndicator(Modifier.fillMaxWidth())
                                    Text(s.catalogsProcessedProgress(count = home.processed), style = MaterialTheme.typography.bodySmall)
                                } else if (home.report.at != 0L) {
                                    val date = DateFormat.getDateTimeInstance().format(Date(home.report.at))
                                    Text(
                                        s.catalogsLastSync(date = date, processed = home.report.processed, updated = home.report.updated),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Tone.muted,
                                    )
                                    if (home.report.errors > 0) {
                                        Text(
                                            s.catalogsRetrySyncErrors(count = home.report.errors),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Tone.caution,
                                        )
                                    }
                                } else {
                                    Text(s.catalogsNotSynced, style = MaterialTheme.typography.bodySmall, color = Tone.muted)
                                }
                                home.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                                Text(s.catalogsRegionCode, style = MaterialTheme.typography.labelLarge)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    QUICK_REGIONS.forEach { code ->
                                        FilterChip(region == code, { region = code }, { Text(code) })
                                    }
                                }
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    OutlinedTextField(
                                        value = region,
                                        onValueChange = { region = it.uppercase().take(2) },
                                        modifier = Modifier.weight(1f),
                                        label = { Text(s.catalogsRegionCode) },
                                        singleLine = true,
                                    )
                                    OutlinedTextField(
                                        value = rating,
                                        onValueChange = { rating = it },
                                        modifier = Modifier.weight(1f),
                                        label = { Text(s.catalogsMinRating) },
                                        singleLine = true,
                                    )
                                }
                                val threshold = rating.toDoubleOrNull()
                                TextButton(
                                    onClick = {
                                        scope.launch {
                                            home.repository.configure {
                                                it.copy(region = region, minimumRating = threshold ?: it.minimumRating)
                                            }
                                        }
                                    },
                                    enabled = region in Catalogs.regions && threshold != null && threshold in 0.0..10.0,
                                ) { Text(s.catalogsSaveRegionRating) }
                            }
                        }
                    }
                    val autoGroups = listOf(
                        CatalogGroup.Language to s.catalogsGroupLanguage,
                        CatalogGroup.Smart to s.catalogsGroupSmart,
                        CatalogGroup.OTT to s.catalogsGroupOtt,
                    )
                    for ((group, label) in autoGroups) {
                        item(group.name) {
                            val defs = Catalogs.automatic.filter { it.group == group }
                            Card(colors = CardDefaults.cardColors(containerColor = Tone.surfaceHigh, contentColor = Tone.text)) {
                                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(label, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold))
                                        Surface(
                                            color = Tone.surface,
                                            shape = CircleShape,
                                            border = BorderStroke(1.dp, Tone.outline),
                                        ) {
                                            Text(
                                                s.messages.formatter.number(defs.size),
                                                Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = Tone.muted,
                                            )
                                        }
                                    }
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        defs.forEach { def ->
                                            val enabled = def.id in prefs.enabled
                                            FilterChip(
                                                selected = enabled,
                                                onClick = {
                                                    scope.launch {
                                                        home.repository.configure {
                                                            it.copy(enabled = if (def.id in it.enabled) it.enabled - def.id else it.enabled + def.id)
                                                        }
                                                    }
                                                },
                                                label = {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                    ) {
                                                        Box(
                                                            Modifier
                                                                .size(7.dp)
                                                                .clip(CircleShape)
                                                                .background(if (enabled) Tone.accent else Tone.muted.copy(alpha = 0.45f)),
                                                        )
                                                        Text("${def.name} · ${counts[def.id] ?: "…"}")
                                                    }
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                1 -> {
                    item("order-filter") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(s.catalogsOrderAndHideHint, style = MaterialTheme.typography.bodySmall, color = Tone.muted)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(orderFilter == null, { orderFilter = null }, { Text(s.catalogsAllTypes) })
                                FilterChip(orderFilter == CatalogType.Movies, { orderFilter = CatalogType.Movies }, { Text(s.catalogsTypeMovies) })
                                FilterChip(orderFilter == CatalogType.Series, { orderFilter = CatalogType.Series }, { Text(s.catalogsTypeSeries) })
                            }
                        }
                    }
                    val allKeys = orderedCombined.map(CatalogShelfEntry::key)
                    itemsIndexed(orderedCombined, key = { _, entry -> entry.key }) { i, entry ->
                        val def = entry.definition
                        val entryType = entry.type
                        val entryKey = entry.key
                        val hidden = entryKey in prefs.hidden
                        val count = counts[def.id]
                        val groupBadge = when (def.group) {
                            CatalogGroup.Default -> if (entryType == CatalogType.Series) "Default TV" else "Default Movies"
                            CatalogGroup.Custom -> s.catalogsGroupCustom
                            else -> "Auto"
                        }
                        val typeBadge = if (entryType == CatalogType.Series) "Series" else "Movie"
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = if (hidden) Tone.surface else Tone.surfaceHigh,
                                contentColor = Tone.text,
                            ),
                            border = BorderStroke(1.dp, Tone.outline),
                        ) {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Surface(
                                    color = Tone.surface,
                                    shape = RoundedCornerShape(Corner.Small),
                                    border = BorderStroke(1.dp, Tone.outline),
                                ) {
                                    Text(
                                        "${i + 1}",
                                        Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                    )
                                }
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        catalogName(def, entryType),
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Surface(color = Tone.accent.copy(alpha = 0.14f), shape = RoundedCornerShape(Corner.Small)) {
                                            Text(
                                                groupBadge,
                                                Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = Tone.accent,
                                            )
                                        }
                                        Text(
                                            "$typeBadge · ${count ?: "…"}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Tone.muted,
                                            modifier = Modifier.padding(top = 2.dp),
                                        )
                                    }
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(
                                        checked = hidden,
                                        onCheckedChange = {
                                            scope.launch {
                                                home.repository.configure {
                                                    it.copy(hidden = if (entryKey in it.hidden) it.hidden - entryKey else it.hidden + entryKey)
                                                }
                                            }
                                        },
                                    )
                                    Text(s.catalogsHide, style = MaterialTheme.typography.labelMedium)
                                    Icon(
                                        TmIcons.List,
                                        contentDescription = null,
                                        tint = Tone.muted,
                                        modifier = Modifier
                                            .padding(horizontal = 8.dp)
                                            .size(18.dp)
                                            .pointerInput(orderedCombined, orderFilter, i) {
                                                var distance = 0f
                                                detectDragGesturesAfterLongPress(
                                                    onDragStart = { distance = 0f },
                                                    onDragEnd = {
                                                        val offset = (distance / 88.dp.toPx()).toInt()
                                                        if (offset != 0) {
                                                            val to = (i + offset).coerceIn(orderedCombined.indices)
                                                            scope.launch {
                                                                home.repository.configure { it.moveEntry(allKeys, entryKey, to) }
                                                            }
                                                        }
                                                    },
                                                ) { change, drag ->
                                                    change.consume()
                                                    distance += drag.y
                                                }
                                            },
                                    )
                                    TextButton(
                                        enabled = i > 0,
                                        onClick = { scope.launch { home.repository.configure { it.moveEntry(allKeys, entryKey, i - 1) } } },
                                    ) { Text("↑") }
                                    TextButton(
                                        enabled = i < orderedCombined.lastIndex,
                                        onClick = { scope.launch { home.repository.configure { it.moveEntry(allKeys, entryKey, i + 1) } } },
                                    ) { Text("↓") }
                                }
                            }
                        }
                    }
                }

                else -> {
                    item("create") {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(s.catalogsCustomHint, style = MaterialTheme.typography.bodySmall, color = Tone.muted)
                            Button(onClick = { creating = true }) { Text(s.catalogsCreateCatalog) }
                        }
                    }
                    if (home.custom.isEmpty()) {
                        item("custom-empty") {
                            Text(s.catalogsCustomEmpty, style = MaterialTheme.typography.bodyMedium, color = Tone.muted)
                        }
                    }
                    items(home.custom, key = { it.id }) { catalog ->
                        Card(colors = CardDefaults.cardColors(containerColor = Tone.surfaceHigh, contentColor = Tone.text)) {
                            Row(
                                Modifier.fillMaxWidth().padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(catalog.name, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold))
                                    Text(
                                        "${catalog.visibility.label(s)} · ${catalog.type.name}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = Tone.muted,
                                    )
                                }
                                Row {
                                    TextButton(onClick = { home.open(catalog.id, catalog.type) }) { Text(s.discoveryBrowse) }
                                    if (catalog.owner == home.repository.principal) {
                                        TextButton(onClick = { editing = catalog.id }) { Text(s.catalogsManage) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (creating) EditCatalog(home, null, onClose = { creating = false }, onSaved = { creating = false; editing = it })
    editing?.let { id -> home.custom.firstOrNull { it.id == id }?.let { EditCatalog(home, it, { editing = null }) } }
}

private fun CatalogGroup.label(s: com.tmplayer.i18n.Messages): String = when (this) {
    CatalogGroup.Default -> s.catalogsGroupDefault
    CatalogGroup.Language -> s.catalogsGroupLanguage
    CatalogGroup.Smart -> s.catalogsGroupSmart
    CatalogGroup.OTT -> s.catalogsGroupOtt
    CatalogGroup.Custom -> s.catalogsGroupCustom
}

private fun CatalogVisibility.label(s: com.tmplayer.i18n.Messages): String = when (this) {
    CatalogVisibility.Public -> s.catalogsVisibilityPublic
    CatalogVisibility.SelectedProfiles -> s.catalogsVisibilitySelected
    CatalogVisibility.OwnerOnly -> s.catalogsVisibilityOwner
}

@Composable
private fun EditCatalog(home: CatalogHome, catalog: CatalogCustom?, onClose: () -> Unit, onSaved: (String) -> Unit = {}) {
    val s = LocalStrings.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(catalog?.name.orEmpty()) }
    var description by remember { mutableStateOf(catalog?.description.orEmpty()) }
    var artwork by remember { mutableStateOf(catalog?.artwork.orEmpty()) }
    var type by remember { mutableStateOf(catalog?.type ?: CatalogType.Both) }
    var visibility by remember { mutableStateOf(catalog?.visibility ?: CatalogVisibility.OwnerOnly) }
    var allowed by remember { mutableStateOf(catalog?.allowedProfiles.orEmpty()) }
    var searchable by remember { mutableStateOf(catalog?.searchable ?: true) }
    var exclusive by remember { mutableStateOf(catalog?.exclusiveFrom.orEmpty()) }
    var confirmDelete by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var searchOnline by remember { mutableStateOf(false) }
    var remote by remember { mutableStateOf<List<CatalogTitle>>(emptyList()) }
    var searchStatus by remember { mutableStateOf("") }
    LaunchedEffect(query, searchOnline) {
        remote = emptyList()
        searchStatus = ""
        if (query.trim().length < 2 || !searchOnline) return@LaunchedEffect
        searchStatus = s.commonLoading
        delay(350)
        try {
            remote = withContext(Dispatchers.IO) {
                OnlineMetadata.current?.catalogSearch(query).orEmpty().map { result ->
                    val candidate = result.candidate
                    CatalogTitle(
                        "",
                        if (result.kind == MetaKind.Film) CatalogType.Movies else CatalogType.Series,
                        candidate.names.firstOrNull() ?: candidate.id,
                        MetaRef.matchKey(MetaProvider.Tmdb, result.kind, candidate.id),
                        candidate.year,
                        candidate.posterUrl,
                    )
                }
            }
            searchStatus = if (remote.isEmpty()) s.discoveryEmpty else ""
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            searchStatus = s.discoveryError
        }
    }
    val local = remember(home.titles, query) {
        if (query.isBlank()) emptyList() else home.titles.filter { it.title.contains(query.trim(), true) }
    }
    val members = remember(home.browse, catalog) {
        if (catalog == null) emptyList() else home.browse.query(catalog.id, CatalogType.Both)
    }
    CatalogWindow(if (catalog == null) s.catalogsCreateCatalog else s.catalogsManageCatalog, onClose) {
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item("form") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text(s.catalogsFieldName) }, singleLine = true)
                    OutlinedTextField(description, { description = it }, Modifier.fillMaxWidth(), label = { Text(s.catalogsDescription) })
                    OutlinedTextField(artwork, { artwork = it }, Modifier.fillMaxWidth(), label = { Text(s.catalogsFieldArtwork) }, singleLine = true)
                    if (artwork.startsWith("https://image.tmdb.org/t/p/")) MetaPicture(artwork, Modifier.size(70.dp, 105.dp))
                    CatalogTypeChips(type, CatalogType.Both) { type = it }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(CatalogVisibility.entries) { v -> FilterChip(visibility == v, { visibility = v }, { Text(v.label(s)) }) }
                    }
                    if (visibility == CatalogVisibility.SelectedProfiles) {
                        val profiles = home.profiles.filter { it.catalogPrincipal().let { key -> key.isNotBlank() && key != home.repository.principal } }
                        profiles.forEach { profile ->
                            val key = profile.catalogPrincipal()
                            FilterChip(key in allowed, { allowed = if (key in allowed) allowed - key else allowed + key }, { Text(profile.shownName) })
                        }
                    }
                    FilterChip(searchable, { searchable = !searchable }, { Text(s.catalogsIncludeInSearch) })
                    Text(s.catalogsExclusiveHint, style = MaterialTheme.typography.bodySmall, color = Tone.muted)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(Catalogs.all, key = { it.id }) { def ->
                            FilterChip(def.id in exclusive, {
                                exclusive = if (def.id in exclusive) exclusive - def.id else exclusive + def.id
                            }, { Text(def.name) })
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(enabled = name.isNotBlank(), onClick = {
                            scope.launch {
                                val id = catalog?.id ?: home.repository.create(name, description, type, artwork) ?: return@launch
                                home.repository.edit(id) {
                                    it.copy(
                                        name = name.trim(),
                                        description = description.trim(),
                                        artwork = artwork.trim(),
                                        type = type,
                                        visibility = visibility,
                                        allowedProfiles = allowed,
                                        exclusiveFrom = exclusive,
                                        searchable = searchable,
                                    )
                                }
                                if (catalog == null) onSaved(id) else onClose()
                            }
                        }) { Text(if (catalog == null) s.catalogsCreate else s.catalogsSaveChanges) }
                        if (catalog != null) TextButton(onClick = { confirmDelete = true }) { Text(s.commonDelete) }
                    }
                }
            }
            if (catalog != null) {
                item("members") { Text(s.catalogsMembers, style = MaterialTheme.typography.titleMedium) }
                items(members, key = { "member/${it.workKey}" }) { title ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(title.title, Modifier.weight(1f))
                        title.poster?.takeIf { it.startsWith("https://image.tmdb.org/t/p/") }?.let { poster ->
                            TextButton(onClick = { artwork = poster }) { Text("Use poster") }
                        }
                        TextButton(onClick = { scope.launch { home.repository.removeTitle(catalog.id, title) } }) { Text(s.catalogsRemove) }
                    }
                }
                item("picker") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text(s.catalogsFindTitles) }, singleLine = true)
                        FilterChip(searchOnline, { searchOnline = !searchOnline }, { Text(s.catalogsSearchTmdb) })
                        if (searchStatus.isNotEmpty()) Text(searchStatus, style = MaterialTheme.typography.bodySmall, color = Tone.muted)
                    }
                }
                val matches = (local + remote).distinctBy { it.workKey }.take(80)
                items(matches, key = { "add/${it.workKey}" }) { title ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val provider = when (MediaIdentity.parse(title.sourceKey)) {
                            is MediaIdentity.Telegram -> s.homeProviderTelegram
                            is MediaIdentity.TorBox -> s.homeProviderTorbox
                            null -> "TMDB"
                        }
                        Text(listOfNotNull(title.title, title.year?.toString(), title.type.name, provider).joinToString(" · "), Modifier.weight(1f))
                        TextButton(
                            onClick = { scope.launch { home.repository.addTitle(catalog.id, title) } },
                            enabled = !catalog.contains(home.repository.principal, title) &&
                                (catalog.type == CatalogType.Both || title.type == catalog.type),
                        ) { Text(s.catalogsAdd) }
                    }
                }
            }
        }
    }
    if (confirmDelete && catalog != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(s.catalogsDeleteTitle(name = catalog.name)) },
            text = { Text(s.catalogsDeleteConfirm) },
            dismissButton = { TextButton({ confirmDelete = false }) { Text(s.commonCancel) } },
            confirmButton = {
                TextButton({
                    scope.launch {
                        home.repository.delete(catalog.id)
                        onClose()
                    }
                }) { Text(s.commonDelete) }
            },
        )
    }
}
