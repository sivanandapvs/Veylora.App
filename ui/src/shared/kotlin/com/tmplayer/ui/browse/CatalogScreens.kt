package com.tmplayer.ui.browse

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.tmplayer.data.*
import com.tmplayer.online.KnownMedia
import com.tmplayer.online.MetaKind
import com.tmplayer.online.MetaProvider
import com.tmplayer.online.MetaRef
import com.tmplayer.online.OnlineMetadata
import com.tmplayer.ui.components.Cover
import com.tmplayer.ui.components.PosterArt
import com.tmplayer.ui.online.MetaPicture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

internal data class CatalogPage(val id: String, val type: CatalogType)
private const val PAGE_SIZE = 36

class CatalogHome internal constructor(
    internal val repository: CatalogRepository,
    internal val preferences: CatalogPreferences,
    internal val browse: CatalogBrowse,
    internal val inventory: Map<String, MediaItem>,
    internal val titles: List<CatalogTitle>,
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
) {
    internal fun open(id: String, type: CatalogType) { navigation.opened = CatalogPage(id, type) }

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
    LaunchedEffect(inventory, preferences.region, preferences.minimumRating, online, corrections, connected, "trending" in preferences.enabled) {
        if (inventory.isEmpty() || !online || !connected) return@LaunchedEffect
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
    return CatalogHome(repository, preferences, browse, inventory, visibleTitles, custom, profiles,
        index.report, sync.running, sync.processed, sync.error, start, { sync.job?.cancel() }, { play(it) }, navigation)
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

internal class CatalogNavigation {
    var settings by mutableStateOf(false)
    var opened by mutableStateOf<CatalogPage?>(null)
}

fun LazyListScope.catalogShelves(home: CatalogHome?, side: Dp) {
    if (home == null) return
    item("catalog-settings") {
        TextButton(onClick = { home.navigation.settings = true }, modifier = Modifier.padding(horizontal = side)) {
            Text("Catalog Settings")
        }
    }
    for (type in listOf(CatalogType.Movies, CatalogType.Series)) {
        for (definition in home.browse.ordered(type)) {
            val id = definition.id
            item("catalog/$id/$type") {
                val titles by catalogResults(home.browse, id, type)
                val shelf = titles ?: emptyList()
                Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = side),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(catalogName(definition, type), style = MaterialTheme.typography.titleLarge)
                            if (definition.group == CatalogGroup.OTT) {
                                Text("Availability from JustWatch", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        TextButton(onClick = { home.open(id, type) }) { Text("See All") }
                    }
                    when {
                        titles == null || (shelf.isEmpty() && home.running) -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = side))
                        shelf.isEmpty() -> Text(emptyMessage(definition), Modifier.padding(horizontal = side))
                        else -> LazyRow(
                            contentPadding = PaddingValues(horizontal = side),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(shelf.take(16), key = { it.workKey }) { title ->
                                val item = home.inventory[title.sourceKey]
                                CatalogPoster(title, item, Modifier.width(108.dp)) {
                                    if (item == null) home.open(id, type) else home.play(item)
                                }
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

private fun emptyMessage(definition: CatalogDefinition) = if (definition.group == CatalogGroup.OTT)
    "No confirmed availability for indexed titles in this region." else "No matching titles."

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
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val first = remember { FocusRequester() }
        Surface(
            Modifier.widthIn(max = 960.dp).fillMaxWidth(0.96f).fillMaxHeight(0.94f),
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(24.dp),
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                    TextButton(onClose, Modifier.focusRequester(first)) { Text("Close") }
                }
                content()
            }
        }
        LaunchedEffect(Unit) { first.requestFocus() }
    }
}

@Composable
private fun CatalogPoster(title: CatalogTitle, item: MediaItem?, modifier: Modifier = Modifier, action: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    OutlinedCard(onClick = action, modifier = modifier, shape = shape, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        PosterArt(item?.miniThumbnail, item?.thumbnailFileId ?: 0, Cover(title.title, null, 0), title.poster,
            Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(shape))
        Column(Modifier.padding(8.dp)) {
            Text(title.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
            val facts = listOfNotNull(title.year?.toString(), title.rating?.let { "%.1f".format(it) }).joinToString(" · ")
            if (facts.isNotEmpty()) Text(facts, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun CatalogDetails(home: CatalogHome, id: String, initialType: CatalogType, close: () -> Unit) {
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
        Text(custom?.description?.ifBlank { definition.group.name } ?: definition.group.name)
        custom?.artwork?.takeIf { it.startsWith("https://image.tmdb.org/t/p/") }?.let {
            MetaPicture(it, Modifier.size(48.dp, 72.dp))
        }
        if (definition.group == CatalogGroup.OTT) {
            Text("Availability in ${home.preferences.region} · TMDB / JustWatch. Play through your connected library.")
        }
        CatalogTypeChips(type, custom?.type ?: CatalogType.Both) { type = it }
        OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth(), label = { Text("Search this catalog") }, singleLine = true)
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
            matches.isEmpty() -> Text(emptyMessage(definition))
            else -> LazyVerticalGrid(
                GridCells.Adaptive(112.dp), Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(matches.take(limit), key = { it.workKey }) { title ->
                    val item = home.inventory[title.sourceKey]
                    CatalogPoster(title, item) {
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
            TextButton(onClick = { limit += PAGE_SIZE }) { Text("Load more · ${matches.size - limit} left") }
        }
        if (opening) LinearProgressIndicator(Modifier.fillMaxWidth())
        home.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
    selected?.let { title ->
        AlertDialog(
            onDismissRequest = { selected = null }, title = { Text(title.title) },
            text = { Text("No playable copy is available in your connected library.") },
            confirmButton = { TextButton({ selected = null }) { Text("OK") } },
        )
    }
}

@Composable
private fun CatalogTypeChips(selected: CatalogType, allowed: CatalogType, includeBoth: Boolean = true, onSelect: (CatalogType) -> Unit) {
    val types = if (allowed == CatalogType.Both) CatalogType.entries.filter { includeBoth || it != CatalogType.Both } else listOf(allowed)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        types.forEach { type -> FilterChip(selected == type, { onSelect(type) }, { Text(type.name) }) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CatalogSettings(home: CatalogHome, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    val prefs = home.preferences
    var type by remember { mutableStateOf(CatalogType.Movies) }
    var tab by remember { mutableIntStateOf(0) }
    var region by remember(prefs.region) { mutableStateOf(prefs.region) }
    var rating by remember(prefs.minimumRating) { mutableStateOf(prefs.minimumRating.toString()) }
    var editing by remember { mutableStateOf<String?>(null) }
    var creating by remember { mutableStateOf(false) }
    val ordered = home.browse.ordered(type, includeHidden = true)
    val counts by produceState(emptyMap<String, Int>(), home.browse, type) {
        value = withContext(Dispatchers.Default) { ordered.associate { it.id to home.browse.query(it.id, type).size } }
    }
    CatalogWindow("Catalog Settings", close) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(listOf("Automatic", "Order and Hide", "Custom").withIndex().toList()) { (i, name) ->
                FilterChip(tab == i, { tab = i }, { Text(name) })
            }
        }
        if (tab != 2) CatalogTypeChips(type, CatalogType.Both, includeBoth = false) { type = it }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when (tab) {
                0 -> {
                    item("sync") {
                        Card {
                            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Button(onClick = { home.sync(false) }, enabled = !home.running) { Text("Sync") }
                                    OutlinedButton(onClick = { home.sync(true) }, enabled = !home.running) { Text("Full rebuild") }
                                    if (home.running) TextButton(onClick = home.cancel) { Text("Cancel") }
                                }
                                if (home.running) {
                                    LinearProgressIndicator(Modifier.fillMaxWidth())
                                    Text("${home.processed} titles processed")
                                } else if (home.report.at != 0L) {
                                    Text("Last sync ${DateFormat.getDateTimeInstance().format(Date(home.report.at))}")
                                    Text("${home.report.processed} processed · ${home.report.updated} memberships updated")
                                    if (home.report.errors > 0) Text("${home.report.errors} metadata lookups need retry. Select Sync to retry.")
                                } else Text("Catalogs are waiting for their first sync.")
                                home.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                                OutlinedTextField(region, { region = it.uppercase().take(2) }, label = { Text("OTT region code") }, singleLine = true)
                                OutlinedTextField(rating, { rating = it }, label = { Text("Minimum Top Rated score") }, singleLine = true)
                                val threshold = rating.toDoubleOrNull()
                                TextButton(
                                    onClick = { scope.launch { home.repository.configure { it.copy(region = region, minimumRating = threshold ?: it.minimumRating) } } },
                                    enabled = region in Catalogs.regions && threshold != null && threshold in 0.0..10.0,
                                ) { Text("Save region and rating") }
                            }
                        }
                    }
                    for (group in listOf(CatalogGroup.Language, CatalogGroup.Smart, CatalogGroup.OTT)) {
                        item(group.name) {
                            Card {
                                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(group.name, style = MaterialTheme.typography.titleMedium)
                                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        items(Catalogs.automatic.filter { it.group == group }, key = { it.id }) { def ->
                                            val enabled = def.id in prefs.enabled
                                            FilterChip(enabled, {
                                                scope.launch {
                                                    home.repository.configure { it.copy(enabled = if (def.id in it.enabled) it.enabled - def.id else it.enabled + def.id) }
                                                }
                                            }, { Text("${def.name} · ${counts[def.id] ?: "…"}") })
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                1 -> items(ordered.withIndex().toList(), key = { it.value.id }) { (i, def) ->
                    val key = CatalogPreferences.entry(def.id, type)
                    Card {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
                            Text("${i + 1}. ${catalogName(def, type)}", style = MaterialTheme.typography.titleMedium)
                            Text("${def.group.name} · ${counts[def.id] ?: "…"} titles")
                            FlowRow {
                                Text(
                                    "?",
                                    Modifier.padding(12.dp).pointerInput(ordered, type, i) {
                                        var distance = 0f
                                        detectDragGesturesAfterLongPress(
                                            onDragStart = { distance = 0f },
                                            onDragEnd = {
                                                val offset = (distance / 108.dp.toPx()).toInt()
                                                if (offset != 0) scope.launch {
                                                    home.repository.configure {
                                                        it.move(ordered.map(CatalogDefinition::id), type, key, (i + offset).coerceIn(ordered.indices))
                                                    }
                                                }
                                            },
                                        ) { change, drag ->
                                            change.consume()
                                            distance += drag.y
                                        }
                                    },
                                )
                                TextButton(enabled = i > 0, onClick = {
                                    scope.launch { home.repository.configure { it.move(ordered.map { def -> def.id }, type, key, i - 1) } }
                                }) { Text("↑ Up") }
                                TextButton(enabled = i < ordered.lastIndex, onClick = {
                                    scope.launch { home.repository.configure { it.move(ordered.map { def -> def.id }, type, key, i + 1) } }
                                }) { Text("↓ Down") }
                                Checkbox(key in prefs.hidden, {
                                    scope.launch { home.repository.configure { it.copy(hidden = if (key in it.hidden) it.hidden - key else it.hidden + key) } }
                                })
                                Text("Hide")
                                if (def.group == CatalogGroup.Default || def.group == CatalogGroup.Custom) {
                                    TextButton(onClick = {
                                        scope.launch { home.repository.configure { it.copy(enabled = if (def.id in it.enabled) it.enabled - def.id else it.enabled + def.id) } }
                                    }) { Text(if (def.id in prefs.enabled) "Disable" else "Enable") }
                                }
                            }
                        }
                    }
                }
                else -> {
                    item("create") { Button(onClick = { creating = true }) { Text("Create catalog") } }
                    items(home.custom, key = { it.id }) { catalog ->
                        Card {
                            Column(Modifier.fillMaxWidth().padding(12.dp)) {
                                Text(catalog.name, style = MaterialTheme.typography.titleLarge)
                                Text("${catalog.visibility.label()} · ${catalog.type.name}")
                                Row {
                                    TextButton(onClick = { home.open(catalog.id, catalog.type) }) { Text("Browse") }
                                    if (catalog.owner == home.repository.principal) {
                                        TextButton(onClick = { editing = catalog.id }) { Text("Manage") }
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

private fun CatalogVisibility.label(): String = when (this) {
    CatalogVisibility.Public -> "Public"
    CatalogVisibility.SelectedProfiles -> "Selected profiles"
    CatalogVisibility.OwnerOnly -> "Owner only"
}

@Composable
private fun EditCatalog(home: CatalogHome, catalog: CatalogCustom?, onClose: () -> Unit, onSaved: (String) -> Unit = {}) {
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
        searchStatus = "Searching TMDB…"
        delay(350)
        try {
            remote = withContext(Dispatchers.IO) {
                OnlineMetadata.current?.catalogSearch(query).orEmpty().map { result ->
                    val candidate = result.candidate
                    CatalogTitle("", if (result.kind == MetaKind.Film) CatalogType.Movies else CatalogType.Series,
                        candidate.names.firstOrNull() ?: candidate.id, MetaRef.matchKey(MetaProvider.Tmdb, result.kind, candidate.id),
                        candidate.year, candidate.posterUrl)
                }
            }
            searchStatus = if (remote.isEmpty()) "No TMDB results. Check online metadata settings." else ""
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            searchStatus = "TMDB search is unavailable. Edit your query to retry."
        }
    }
    val local = remember(home.titles, query) {
        if (query.isBlank()) emptyList() else home.titles.filter { it.title.contains(query.trim(), true) }
    }
    val members = remember(home.browse, catalog) {
        if (catalog == null) emptyList() else home.browse.query(catalog.id, CatalogType.Both)
    }
    CatalogWindow(if (catalog == null) "Create catalog" else "Manage catalog", onClose) {
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item("form") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
                    OutlinedTextField(description, { description = it }, Modifier.fillMaxWidth(), label = { Text("Description") })
                    OutlinedTextField(artwork, { artwork = it }, Modifier.fillMaxWidth(), label = { Text("Artwork URL") }, singleLine = true)
                    if (artwork.startsWith("https://image.tmdb.org/t/p/")) MetaPicture(artwork, Modifier.size(70.dp, 105.dp))
                    CatalogTypeChips(type, CatalogType.Both) { type = it }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(CatalogVisibility.entries) { v -> FilterChip(visibility == v, { visibility = v }, { Text(v.label()) }) }
                    }
                    if (visibility == CatalogVisibility.SelectedProfiles) {
                        val profiles = home.profiles.filter { it.catalogPrincipal().let { key -> key.isNotBlank() && key != home.repository.principal } }
                        if (profiles.isEmpty()) Text("No other signed-in profiles on this device.")
                        profiles.forEach { profile ->
                            val key = profile.catalogPrincipal()
                            FilterChip(key in allowed, { allowed = if (key in allowed) allowed - key else allowed + key }, { Text(profile.shownName) })
                        }
                    }
                    FilterChip(searchable, { searchable = !searchable }, { Text("Include member titles in general search") })
                    Text("Exclusive titles are hidden from the selected shelves.")
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(Catalogs.all, key = { it.id }) { def ->
                            FilterChip(def.id in exclusive, {
                                exclusive = if (def.id in exclusive) exclusive - def.id else exclusive + def.id
                            }, { Text(def.name) })
                        }
                    }
                    Row {
                        Button(enabled = name.isNotBlank(), onClick = {
                            scope.launch {
                                val id = catalog?.id ?: home.repository.create(name, description, type, artwork) ?: return@launch
                                home.repository.edit(id) {
                                    it.copy(name = name.trim(), description = description.trim(), artwork = artwork.trim(),
                                        type = type, visibility = visibility, allowedProfiles = allowed, exclusiveFrom = exclusive, searchable = searchable)
                                }
                                if (catalog == null) onSaved(id) else onClose()
                            }
                        }) { Text(if (catalog == null) "Create" else "Save changes") }
                        if (catalog != null) TextButton(onClick = { confirmDelete = true }) { Text("Delete") }
                    }
                }
            }
            if (catalog != null) {
                item("members") { Text("Members", style = MaterialTheme.typography.titleMedium) }
                items(members, key = { "member/${it.workKey}" }) { title ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(title.title, Modifier.weight(1f))
                        title.poster?.takeIf { it.startsWith("https://image.tmdb.org/t/p/") }?.let { poster ->
                            TextButton(onClick = { artwork = poster }) { Text("Use poster") }
                        }
                        TextButton(onClick = { scope.launch { home.repository.removeTitle(catalog.id, title) } }) { Text("Remove") }
                    }
                }
                item("picker") {
                    Column {
                        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Find titles in your library") }, singleLine = true)
                        FilterChip(searchOnline, { searchOnline = !searchOnline }, { Text("Search TMDB") })
                        if (searchStatus.isNotEmpty()) Text(searchStatus)
                    }
                }
                val matches = (local + remote).distinctBy { it.workKey }.take(80)
                items(matches, key = { "add/${it.workKey}" }) { title ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val provider = when (MediaIdentity.parse(title.sourceKey)) {
                            is MediaIdentity.Telegram -> "Telegram"
                            is MediaIdentity.TorBox -> "TorBox"
                            null -> "TMDB"
                        }
                        Text(listOfNotNull(title.title, title.year?.toString(), title.type.name, provider).joinToString(" · "), Modifier.weight(1f))
                        TextButton(
                            onClick = { scope.launch { home.repository.addTitle(catalog.id, title) } },
                            enabled = !catalog.contains(home.repository.principal, title) &&
                                (catalog.type == CatalogType.Both || title.type == catalog.type),
                        ) { Text("Add") }
                    }
                }
            }
        }
    }
    if (confirmDelete && catalog != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false }, title = { Text("Delete ${catalog.name}?") },
            text = { Text("This removes the catalog and its membership settings. Your media stays in the library.") },
            dismissButton = { TextButton({ confirmDelete = false }) { Text("Cancel") } },
            confirmButton = { TextButton({
                scope.launch {
                    home.repository.edit(catalog.id) { null }
                    onClose()
                }
            }) { Text("Delete") } },
        )
    }
}
