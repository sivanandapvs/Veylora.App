package com.tmplayer.data

import kotlin.random.Random

/**
 * The viewer's own named lists of videos and shows across chats and connected providers.
 */
data class ListInfo(
    val id: String,
    val name: String,
    val at: Long,
    val home: Boolean = true,
)

data class ListEntry(val listId: String, val record: WatchLaterRecord) {
    val id: String get() = record.id
    val at: Long get() = record.addedAt
}

data class ListRemoval(val listId: String, val entryId: String, val at: Long) {
    val wholeList: Boolean get() = entryId.isEmpty()
}

data class NamedLists(
    val lists: List<ListInfo> = emptyList(),
    val entries: List<ListEntry> = emptyList(),
    val removed: List<ListRemoval> = emptyList(),
) {
    val isEmpty: Boolean get() = lists.isEmpty() && entries.isEmpty() && removed.isEmpty()

    fun list(id: String): ListInfo? = lists.firstOrNull { it.id == id }

    fun entriesOf(listId: String): List<WatchLaterRecord> =
        entries.asSequence().filter { it.listId == listId }.map { it.record }.sortedWith(NamedListRules.ADDED).toList()

    val ordered: List<ListInfo> get() = lists.sortedWith(compareBy<ListInfo>({ firstMade(it.id) }, { it.name.lowercase() }, { it.id }))

    private fun firstMade(id: String): Long = created[id] ?: Long.MAX_VALUE

    private val created: Map<String, Long> by lazy {
        lists.associate { it.id to (NamedListRules.idTime(it.id) ?: it.at) }
    }
}

enum class ListAdd {
    Added,
    Already,
    Full,
    NoList,
}

object NamedListRules {

    const val NAME_MAX = 60
    const val MAX_LISTS = 100
    const val MAX_PER_LIST = 5_000
    const val MAX_ENTRIES = 20_000
    const val MAX_REMOVALS = 2_000
    const val REMOVAL_DAYS = 90L

    private const val ID_RANDOM = 6
    private const val ID_MIN = 4
    private const val ID_MAX = 20
    private const val DAY_MS = 24 * 60 * 60 * 1000L
    private const val ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789"

    val ADDED: Comparator<WatchLaterRecord> = compareBy<WatchLaterRecord> { it.addedAt }.thenBy { it.id }

    fun cleanName(raw: String?): String? {
        if (raw.isNullOrEmpty()) return null
        val out = StringBuilder(NAME_MAX + 1)
        var space = false
        var i = 0
        while (i < raw.length && out.length < NAME_MAX) {
            val c = raw[i]
            i++
            if (c.isWhitespace() || c.isISOControl() || c == '\u200B' || c == '\uFEFF') {
                space = out.isNotEmpty()
                continue
            }
            if (space) {
                out.append(' ')
                space = false
                if (out.length >= NAME_MAX) break
            }
            if (c.isHighSurrogate()) {
                if (i < raw.length && raw[i].isLowSurrogate() && out.length + 2 <= NAME_MAX) {
                    out.append(c).append(raw[i])
                    i++
                } else if (i < raw.length && raw[i].isLowSurrogate()) {
                    break
                }
                continue
            }
            if (c.isLowSurrogate()) continue
            out.append(c)
        }
        return out.toString().trim().ifEmpty { null }
    }

    fun isId(id: String?): Boolean =
        id != null && id.length in ID_MIN..ID_MAX && id.all { it in 'a'..'z' || it in '0'..'9' }

    fun newId(now: Long, taken: Set<String> = emptySet(), random: Random = Random.Default): String {
        val stamp = now.coerceAtLeast(0).toString(36)
        while (true) {
            val id = stamp + (1..ID_RANDOM).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString("")
            if (id !in taken) return id
        }
    }

    fun idTime(id: String): Long? = if (id.length > ID_RANDOM) id.dropLast(ID_RANDOM).toLongOrNull(36) else null

    fun homeKey(id: String): String = "list-$id"

    fun idOfHomeKey(key: String): String? = key.removePrefix("list-").takeIf { key.startsWith("list-") && isId(it) }

    fun create(state: NamedLists, name: String, now: Long, id: String = newId(now, state.lists.mapTo(HashSet()) { it.id })): Pair<NamedLists, ListInfo>? {
        val clean = cleanName(name) ?: return null
        if (state.lists.size >= MAX_LISTS || !isId(id) || state.list(id) != null) return null
        val info = ListInfo(id, clean, now)
        return state.copy(lists = state.lists + info, removed = state.removed.filterNot { it.listId == id }) to info
    }

    fun rename(state: NamedLists, id: String, name: String, now: Long): NamedLists {
        val clean = cleanName(name) ?: return state
        val info = state.list(id) ?: return state
        if (info.name == clean) return state
        return state.copy(lists = state.lists.map { if (it.id == id) it.copy(name = clean, at = later(it.at, now)) else it })
    }

    fun setHome(state: NamedLists, id: String, home: Boolean, now: Long): NamedLists {
        val info = state.list(id) ?: return state
        if (info.home == home) return state
        return state.copy(lists = state.lists.map { if (it.id == id) it.copy(home = home, at = later(it.at, now)) else it })
    }

    fun delete(state: NamedLists, id: String, now: Long): NamedLists {
        if (state.list(id) == null && state.entries.none { it.listId == id }) return state
        val newest = maxOf(now, (state.list(id)?.at ?: 0L) + 1, (state.entries.filter { it.listId == id }.maxOfOrNull { it.at } ?: 0L) + 1)
        return prune(
            state.copy(
                lists = state.lists.filterNot { it.id == id },
                entries = state.entries.filterNot { it.listId == id },
                removed = state.removed.filterNot { it.listId == id } + ListRemoval(id, "", newest),
            ),
            now,
        )
    }

    fun add(state: NamedLists, listId: String, record: WatchLaterRecord, now: Long): Pair<NamedLists, ListAdd> {
        if (state.list(listId) == null) return state to ListAdd.NoList
        if (state.entries.any { it.listId == listId && it.id == record.id }) return state to ListAdd.Already
        if (state.entries.size >= MAX_ENTRIES || state.entries.count { it.listId == listId } >= MAX_PER_LIST) return state to ListAdd.Full
        val entry = ListEntry(listId, record.copy(addedAt = now))
        return state.copy(
            entries = state.entries + entry,
            removed = state.removed.filterNot { it.listId == listId && it.entryId == entry.id },
        ) to ListAdd.Added
    }

    fun remove(state: NamedLists, listId: String, entryId: String, now: Long): NamedLists = removeAll(state, listId, setOf(entryId), now)

    fun removeAll(state: NamedLists, listId: String, entryIds: Set<String>, now: Long): NamedLists {
        val doomed = state.entries.filter { it.listId == listId && it.id in entryIds }
        if (doomed.isEmpty()) return state
        val gone = doomed.mapTo(HashSet()) { it.id }
        return prune(
            state.copy(
                entries = state.entries.filterNot { it.listId == listId && it.id in gone },
                removed = state.removed.filterNot { it.listId == listId && it.entryId in gone } +
                    doomed.map { ListRemoval(listId, it.id, maxOf(now, it.at + 1)) },
            ),
            now,
        )
    }

    fun forgetVideos(state: NamedLists, keys: Set<String>, now: Long): Pair<NamedLists, Int> {
        if (keys.isEmpty()) return state to 0
        val doomed = state.entries.filter { !it.record.isShow && it.record.key in keys }
        if (doomed.isEmpty()) return state to 0
        var next = state
        doomed.groupBy { it.listId }.forEach { (list, lines) -> next = removeAll(next, list, lines.mapTo(HashSet()) { it.id }, now) }
        return next to doomed.size
    }

    fun prune(state: NamedLists, now: Long): NamedLists {
        val oldest = now - REMOVAL_DAYS * DAY_MS
        val kept = state.removed.filter { it.at >= oldest }
        val bounded = if (kept.size <= MAX_REMOVALS) kept else kept.sortedByDescending { it.at }.take(MAX_REMOVALS)
        return if (bounded.size == state.removed.size) state else state.copy(removed = bounded)
    }

    private fun later(before: Long, now: Long): Long = if (now > before) now else before + 1

    fun merge(a: NamedLists, b: NamedLists, now: Long): NamedLists {
        val oldest = now - REMOVAL_DAYS * DAY_MS
        val removedAt = HashMap<Pair<String, String>, Long>()
        for (r in a.removed.asSequence() + b.removed.asSequence()) {
            if (r.at < oldest || !isId(r.listId) || r.entryId.length > ENTRY_ID_MAX) continue
            val key = r.listId to r.entryId
            val known = removedAt[key]
            if (known == null || r.at > known) removedAt[key] = r.at
        }
        fun listRemovedAt(id: String) = removedAt[id to ""] ?: Long.MIN_VALUE
        fun entryRemovedAt(id: String, entry: String) = maxOf(listRemovedAt(id), removedAt[id to entry] ?: Long.MIN_VALUE)

        val lines = HashMap<Pair<String, String>, ListEntry>()
        for (e in a.entries.asSequence() + b.entries.asSequence()) {
            if (!isId(e.listId) || e.id.length > ENTRY_ID_MAX) continue
            if (e.at < entryRemovedAt(e.listId, e.id)) continue
            val key = e.listId to e.id
            val known = lines[key]
            if (known == null || newer(e, known)) lines[key] = e
        }
        val linesByList = lines.values.groupBy { it.listId }

        val infos = HashMap<String, ListInfo>()
        for (info in a.lists.asSequence() + b.lists.asSequence()) {
            if (!isId(info.id)) continue
            val name = cleanName(info.name) ?: continue
            val clean = if (name == info.name) info else info.copy(name = name)
            val known = infos[info.id]
            if (known == null || newer(clean, known)) infos[info.id] = clean
        }
        val lists = infos.values.filter { info ->
            info.at >= listRemovedAt(info.id) || linesByList[info.id].orEmpty().isNotEmpty()
        }.sortedWith(compareBy({ idTime(it.id) ?: it.at }, { it.id })).take(MAX_LISTS)
        val live = lists.mapTo(HashSet()) { it.id }

        val entries = linesByList.filterKeys { it in live }.values.flatMap { list ->
            list.sortedWith(compareBy(ADDED) { it.record }).take(MAX_PER_LIST)
        }.let { all ->
            if (all.size <= MAX_ENTRIES) all else all.sortedWith(compareByDescending<ListEntry> { it.at }.thenBy { it.listId }.thenBy { it.id }).take(MAX_ENTRIES)
        }.sortedWith(compareBy<ListEntry>({ it.listId }, { it.at }, { it.id }))

        val liveLines = entries.associate { (it.listId to it.id) to it.at }
        val removed = removedAt.mapNotNull { (key, at) ->
            val (list, entry) = key
            val outlived = entry.isNotEmpty() && (liveLines[key] ?: Long.MIN_VALUE) >= at
            if (outlived) null else ListRemoval(list, entry, at)
        }.sortedWith(compareByDescending<ListRemoval> { it.at }.thenBy { it.listId }.thenBy { it.entryId }).take(MAX_REMOVALS)

        return NamedLists(lists, entries, removed)
    }

    fun mergeInto(local: NamedLists, incoming: NamedLists, now: Long): NamedLists {
        val merged = merge(local, incoming, now)
        val mine = local.entries.associateBy { it.listId to it.id }
        return merged.copy(entries = merged.entries.map { e -> mine[e.listId to e.id]?.takeIf { it.at == e.at } ?: e })
    }

    fun restore(device: NamedLists, backup: NamedLists, now: Long): NamedLists {
        val lists = backup.lists.mapTo(HashSet()) { it.id }
        val lines = backup.entries.mapTo(HashSet()) { it.listId to it.id }
        val cleared = device.copy(
            removed = device.removed.filterNot { (it.wholeList && it.listId in lists) || (it.listId to it.entryId) in lines },
        )
        return merge(cleared, backup.copy(removed = emptyList()), now)
    }

    private fun newer(a: ListInfo, b: ListInfo): Boolean =
        a.at > b.at || (a.at == b.at && a.toString() > b.toString())

    private fun newer(a: ListEntry, b: ListEntry): Boolean =
        a.at > b.at || (a.at == b.at && a.record.toString() > b.record.toString())

    const val ENTRY_ID_MAX = 300

    fun visible(state: NamedLists, allowed: Set<Long>?): List<VisibleList> {
        val byList = state.entries.groupBy({ it.listId }, { it.record })
        return state.ordered.map { info ->
            VisibleList(
                info,
                KidsLock.filter(byList[info.id].orEmpty().sortedWith(ADDED), allowed) {
                    if (it.identity is MediaIdentity.TorBox) null else it.chatId
                },
            )
        }
    }
}

data class VisibleList(val info: ListInfo, val records: List<WatchLaterRecord>) {
    val ids: Set<String> by lazy { records.mapTo(HashSet()) { it.id } }
}

data class ListCard(val key: String, val tile: WatchLaterRecord, val records: List<WatchLaterRecord>) {
    val isShow: Boolean get() = tile.isShow
}

object ListPages {

    fun cards(records: List<WatchLaterRecord>, corrections: Map<String, VideoCorrection> = VideoCorrections.current): List<ListCard> {
        if (records.isEmpty()) return emptyList()
        val order = HashMap<String, Int>(records.size * 2)
        records.forEachIndexed { index, r -> if (r.id !in order) order[r.id] = index }
        val videos = records.filterNot { it.isShow }
        val byItem = HashMap<String, WatchLaterRecord>(videos.size * 2)
        val items = videos.map { record -> record.toMediaItem().also { byItem[it.id] = record } }

        data class Group(val key: String, val tile: WatchLaterRecord, val records: MutableList<WatchLaterRecord>)
        val groups = LinkedHashMap<String, Group>()

        for (show in records) {
            if (!show.isShow) continue
            groups.getOrPut("show:${show.id}") { Group("show:${show.id}", show, ArrayList()) }.records += show
        }
        for ((chatId, chatItems) in items.filterNot { it.identity is MediaIdentity.TorBox }.groupBy { it.chatId }) {
            val shelf = runCatching { SeriesShelf.arrange(chatItems, corrections) }.getOrNull()
                ?: chatItems.map { ShelfEntry.File(it) }
            for (entry in shelf) {
                when (entry) {
                    is ShelfEntry.Show -> {
                        val lines = entry.series.episodes.flatMap { ep -> (listOf(ep.item) + ep.copies + ep.alsoIn).mapNotNull { byItem[it.id] } }.distinctBy { it.id }
                        if (lines.isEmpty()) continue
                        val id = WatchLaterRecord.showId(chatId, entry.series.key)
                        val group = groups["show:$id"]
                        if (group != null) {
                            group.records += lines
                        } else {
                            val first = lines.minBy { order[it.id] ?: Int.MAX_VALUE }
                            val tile = first.copy(title = entry.series.title, series = entry.series.key, sizeBytes = 0L, durationSec = 0)
                            groups["show:$id"] = Group("show:$id", tile, lines.toMutableList())
                        }
                    }
                    is ShelfEntry.File -> {
                        val record = byItem[entry.item.id] ?: continue
                        groups.getOrPut("video:${record.id}") { Group("video:${record.id}", record, ArrayList()) }.records += record
                    }
                }
            }
        }
        val placed = groups.values.flatMapTo(HashSet()) { g -> g.records.map { it.id } }
        for (record in videos) {
            if (record.id !in placed) groups["video:${record.id}"] = Group("video:${record.id}", record, mutableListOf(record))
        }
        return groups.values
            .map { g -> ListCard(g.key, g.tile, g.records.distinctBy { it.id }.sortedBy { order[it.id] ?: Int.MAX_VALUE }) }
            .sortedBy { card -> card.records.minOfOrNull { order[it.id] ?: Int.MAX_VALUE } ?: Int.MAX_VALUE }
    }
}

object NamedListKeys {
    const val INFO = "nm_"
    const val LINE = "n_"
    const val REMOVED = "xn_"
    private const val SEP = '\u001F'

    fun owns(name: String): Boolean = name.startsWith(INFO) || name.startsWith(LINE) || name.startsWith(REMOVED)

    fun read(raw: Map<String, Any?>): NamedLists {
        val lists = ArrayList<ListInfo>()
        val entries = ArrayList<ListEntry>()
        val removed = ArrayList<ListRemoval>()
        for ((name, value) in raw) {
            when {
                name.startsWith(INFO) -> infoOf(name.removePrefix(INFO), value as? String)?.let(lists::add)
                name.startsWith(LINE) -> {
                    val rest = name.removePrefix(LINE)
                    val at = rest.indexOf('_')
                    if (at <= 0) continue
                    val list = rest.substring(0, at)
                    if (!NamedListRules.isId(list)) continue
                    val record = WatchLaterRecord.decode(rest.substring(at + 1), value as? String) ?: continue
                    entries += ListEntry(list, record)
                }
                name.startsWith(REMOVED) -> {
                    val time = (value as? Long)?.takeIf { it > 0 } ?: continue
                    val rest = name.removePrefix(REMOVED)
                    val at = rest.indexOf('_')
                    val list = if (at < 0) rest else rest.substring(0, at)
                    if (!NamedListRules.isId(list)) continue
                    removed += ListRemoval(list, if (at < 0) "" else rest.substring(at + 1), time)
                }
            }
        }
        return NamedLists(lists, entries, removed)
    }

    fun encode(state: NamedLists): Map<String, Any> = buildMap {
        for (info in state.lists) put(INFO + info.id, "${info.at}$SEP${if (info.home) 1 else 0}$SEP${info.name.replace(SEP, ' ')}")
        for (e in state.entries) put("$LINE${e.listId}_${e.id}", e.record.encode())
        for (r in state.removed) put(if (r.wholeList) REMOVED + r.listId else "$REMOVED${r.listId}_${r.entryId}", r.at)
    }

    private fun infoOf(id: String, value: String?): ListInfo? {
        if (!NamedListRules.isId(id) || value == null) return null
        val parts = value.split(SEP, limit = 3)
        if (parts.size < 3) return null
        val at = parts[0].toLongOrNull() ?: return null
        val name = NamedListRules.cleanName(parts[2]) ?: return null
        return ListInfo(id, name, at, home = parts[1] != "0")
    }
}
