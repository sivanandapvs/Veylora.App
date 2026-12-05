package com.tmplayer.ui.browse

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.tmplayer.data.ChatBrief
import com.tmplayer.data.ChatSummary
import com.tmplayer.data.CollectionKind
import com.tmplayer.data.CollectionProvider
import com.tmplayer.data.MediaIdentity
import com.tmplayer.data.MediaItem
import com.tmplayer.data.MyContentCollection
import com.tmplayer.data.Series
import com.tmplayer.data.SeriesShelf
import com.tmplayer.data.ShelfEntry
import com.tmplayer.i18n.Strings
import com.tmplayer.ui.components.EdgeStep
import com.tmplayer.ui.components.MediaArt
import com.tmplayer.ui.components.TileBadge
import com.tmplayer.ui.components.TmSecondaryButton
import com.tmplayer.ui.components.edgeFade
import com.tmplayer.ui.components.isTouch
import com.tmplayer.ui.components.rememberAheadGridState
import com.tmplayer.ui.components.warmUpOnIntent
import com.tmplayer.ui.i18n.LocalStrings
import com.tmplayer.ui.icons.TmIcons
import com.tmplayer.ui.nav.BackHandler
import com.tmplayer.ui.online.OnlineArt
import com.tmplayer.ui.theme.Corner
import com.tmplayer.ui.theme.Scrims
import com.tmplayer.ui.theme.Tone
import com.tmplayer.ui.theme.Tv
import com.tmplayer.ui.theme.focusRing

@Composable
internal fun MyContentSection(
    collections: List<MyContentCollection>,
    start: Dp,
    end: Dp,
    onSelect: (MyContentCollection) -> Unit,
    firstFocus: FocusRequester? = null,
) {
    if (collections.isEmpty()) return
    val s = LocalStrings.current
    val touch = isTouch()
    val rowState = rememberLazyListState()
    Column(verticalArrangement = Arrangement.spacedBy(if (touch) 10.dp else 4.dp)) {
        Text(
            s.homeMyContent,
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
            color = Tone.text,
            modifier = Modifier.padding(start = start, end = end),
        )
        val rowContent: androidx.compose.foundation.lazy.LazyListScope.() -> Unit = {
            items(collections, key = { "my-${it.kind.name}" }) { collection ->
                val focusMod = if (firstFocus != null && collection === collections.first()) {
                    Modifier.focusRequester(firstFocus)
                } else {
                    Modifier
                }
                MyContentCard(collection = collection, modifier = focusMod) { onSelect(collection) }
            }
        }
        if (touch) {
            LazyRow(
                state = rowState,
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(start = start, end = end),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                content = rowContent,
            )
        } else {
            EdgeStep(start, end) {
                LazyRow(
                    state = rowState,
                    modifier = Modifier.fillMaxWidth().focusRestorer().edgeFade(rowState, start, end, ground = Tone.background),
                    contentPadding = PaddingValues(start = start, end = end, top = Tv.FocusClearance, bottom = Tv.FocusClearance),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    content = rowContent,
                )
            }
        }
    }
}

@Composable
private fun MyContentCard(
    collection: MyContentCollection,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val s = LocalStrings.current
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(Corner.Large)
    val accent = remember(collection.kind) { accentForCollection(collection.kind) }
    val title = labelForCollection(collection.kind, s)
    val provider = labelForProvider(collection.provider, s)

    Card(
        onClick = onClick,
        shape = shape,
        colors = CardDefaults.cardColors(containerColor = Tone.surface, contentColor = Tone.text),
        modifier = modifier
            .width(172.dp)
            .border(1.dp, if (focused) Tone.accent else Tone.outline, shape)
            .onFocusChanged { focused = it.isFocused }
            .focusRing(focused, shape),
    ) {
        Box(Modifier.fillMaxWidth().height(98.dp)) {
            val cover = collection.cover
            if (cover != null) {
                OnlineArt(cover, Modifier.fillMaxSize()) {
                    MediaArt(cover.miniThumbnail, cover.thumbnailFileId, Modifier.fillMaxSize()) {
                        CollectionIconBackdrop(collection.kind, accent)
                    }
                }
                Box(Modifier.fillMaxSize().background(Scrims.bottomLong(72.dp)))
            } else {
                CollectionIconBackdrop(collection.kind, accent)
            }
            TileBadge(provider, Modifier.align(Alignment.TopStart).padding(6.dp))
            TileBadge(
                s.messages.formatter.number(collection.count),
                Modifier.align(Alignment.BottomEnd).padding(6.dp),
            )
        }
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = Tone.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                s.homeCollectionTitles(collection.count),
                style = MaterialTheme.typography.labelSmall,
                color = Tone.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun CollectionIconBackdrop(kind: CollectionKind, accent: Color) {
    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.linearGradient(
                    listOf(
                        accent.copy(alpha = 0.28f),
                        Tone.surfaceHigh,
                    ),
                ),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            iconForCollection(kind),
            contentDescription = null,
            tint = accent,
            modifier = Modifier.size(34.dp),
        )
    }
}

@Composable
internal fun YourFavoritesSection(
    chats: List<ChatSummary>,
    start: Dp,
    end: Dp,
    onOpenChat: (Long) -> Unit,
    onSeeAllFavorites: () -> Unit,
) {
    if (chats.isEmpty()) return
    val s = LocalStrings.current
    val touch = isTouch()
    val rowState = rememberLazyListState()
    Column(verticalArrangement = Arrangement.spacedBy(if (touch) 10.dp else 4.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(start = start, end = end),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                s.homeRowFavorites,
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                color = Tone.text,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                s.homeSeeAll,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                color = Tone.accent,
                modifier = Modifier
                    .clip(RoundedCornerShape(Corner.Small))
                    .clickable(role = Role.Button, onClick = onSeeAllFavorites)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
        val rowContent: androidx.compose.foundation.lazy.LazyListScope.() -> Unit = {
            items(chats, key = { "fav-${it.id}" }) { chat ->
                var focused by remember { mutableStateOf(false) }
                val shape = RoundedCornerShape(Corner.Large)
                Row(
                    Modifier
                        .width(196.dp)
                        .clip(shape)
                        .background(Tone.surface)
                        .border(1.dp, if (focused) Tone.accent else Tone.outline, shape)
                        .onFocusChanged { focused = it.isFocused }
                        .focusRing(focused, shape)
                        .clickable(role = Role.Button) { onOpenChat(chat.id) }
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ChatAvatar(ChatBrief.of(chat), size = 44.dp)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            chat.title,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = Tone.text,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            s.homeProviderTelegram,
                            style = MaterialTheme.typography.labelSmall,
                            color = Tone.muted,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
        if (touch) {
            LazyRow(
                state = rowState,
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(start = start, end = end),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                content = rowContent,
            )
        } else {
            EdgeStep(start, end) {
                LazyRow(
                    state = rowState,
                    modifier = Modifier.fillMaxWidth().focusRestorer().edgeFade(rowState, start, end, ground = Tone.background),
                    contentPadding = PaddingValues(start = start, end = end, top = Tv.FocusClearance, bottom = Tv.FocusClearance),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    content = rowContent,
                )
            }
        }
    }
}

@Composable
internal fun CollectionEntriesOverlay(
    title: String,
    entries: List<ShelfEntry>,
    watch: SeriesWatch,
    start: Dp,
    end: Dp,
    bottom: Dp,
    chatTitle: (Long) -> String,
    onPlay: (MediaItem, String) -> Unit,
    onHold: (MediaItem, String) -> Unit,
    onOpenSeries: (Series) -> Unit,
    onClose: () -> Unit,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val s = LocalStrings.current
    val touch = isTouch()
    BackHandler { onClose() }
    val poster = remember(entries) { SeriesShelf.posterKeys(entries).isNotEmpty() }
    val grid = rememberAheadGridState()
    val firstTile = remember { FocusRequester() }
    if (!touch && entries.isNotEmpty()) {
        LaunchedEffect(Unit) {
            withFrameNanos { }
            runCatching { firstTile.requestFocus() }
        }
    }
    val cellWidth = if (poster) 126.dp else if (touch) 200.dp else 176.dp
    val gap = if (touch) 10.dp else 12.dp

    Column(
        Modifier
            .fillMaxSize()
            .background(Tone.background)
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
            .then(if (touch) Modifier.statusBarsPadding() else Modifier.padding(top = TV_BAR_HEIGHT)),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = if (touch) 4.dp else start, end = end).heightIn(min = 56.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                if (touch) {
                    IconButton(onClick = onClose) {
                        Icon(TmIcons.ArrowBack, contentDescription = s.commonBack, tint = Tone.text)
                    }
                }
                Text(
                    title,
                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Tone.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = if (touch) 4.dp else 0.dp),
                )
            }
            if (actionLabel != null && onAction != null) {
                TmSecondaryButton(onClick = onAction) {
                    Text(actionLabel)
                }
            }
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(cellWidth),
            state = grid,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = start,
                end = end,
                top = if (touch) 8.dp else Tv.FocusClearance,
                bottom = bottom + if (touch) 24.dp else Tv.FocusClearance,
            ),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(if (touch) 16.dp else gap + Tv.FocusClearance),
        ) {
            items(entries.size, key = { entries[it].key }) { index ->
                val entry = entries[index]
                val focusMod = if (index == 0) Modifier.focusRequester(firstTile) else Modifier
                when (entry) {
                    is ShelfEntry.File -> MediaCard(
                        item = entry.item,
                        watched = watch.point(entry.item),
                        finished = watch.finished(entry.item),
                        onClick = {
                            val source = if (entry.item.identity is MediaIdentity.TorBox) "TorBox" else chatTitle(entry.item.chatId)
                            onPlay(entry.item, source)
                        },
                        onLongClick = {
                            val source = if (entry.item.identity is MediaIdentity.TorBox) "TorBox" else chatTitle(entry.item.chatId)
                            onHold(entry.item, source)
                        },
                        dense = touch,
                        poster = poster,
                        modifier = Modifier.fillMaxWidth().then(focusMod),
                    )
                    is ShelfEntry.Show -> {
                        val progress = remember(entry.series, watch) { watch.progress(entry.series) }
                        val next = remember(progress, watch) {
                            (progress.next ?: entry.series.episodes.firstOrNull())?.let { watch.pick(it, progress) }
                        }
                        SeriesCard(
                            series = entry.series,
                            progress = progress,
                            fresh = remember(entry.series, watch) { watch.newEpisodes(entry.series) > 0 },
                            onClick = { onOpenSeries(entry.series) },
                            dense = touch,
                            poster = poster,
                            modifier = Modifier.fillMaxWidth().warmUpOnIntent(next).then(focusMod),
                        )
                    }
                }
            }
        }
    }
}

internal fun labelForCollection(kind: CollectionKind, s: Strings): String = when (kind) {
    CollectionKind.NewlyAdded -> s.homeMyContentNewlyAdded
    CollectionKind.Movies -> s.homeMyContentMovies
    CollectionKind.Series -> s.homeMyContentSeries
    CollectionKind.TelegramLibrary -> s.homeMyContentTelegram
    CollectionKind.TorBoxLibrary -> s.homeMyContentTorbox
    CollectionKind.ContinueWatching -> s.homeMyContentContinue
    CollectionKind.Downloads -> s.homeMyContentDownloads
    CollectionKind.WatchLater -> s.homeMyContentWatchLater
}

private fun labelForProvider(provider: CollectionProvider, s: Strings): String = when (provider) {
    CollectionProvider.Telegram -> s.homeProviderTelegram
    CollectionProvider.TorBox -> s.homeProviderTorbox
    CollectionProvider.Unified -> s.homeProviderUnified
    CollectionProvider.Device -> s.homeProviderDevice
}

private fun iconForCollection(kind: CollectionKind): ImageVector = when (kind) {
    CollectionKind.NewlyAdded -> TmIcons.Trailer
    CollectionKind.Movies -> TmIcons.PlayCircle
    CollectionKind.Series -> TmIcons.Episodes
    CollectionKind.TelegramLibrary -> TmIcons.Chats
    CollectionKind.TorBoxLibrary -> TmIcons.FolderOpen
    CollectionKind.ContinueWatching -> TmIcons.History
    CollectionKind.Downloads -> TmIcons.Download
    CollectionKind.WatchLater -> TmIcons.Bookmark
}

private fun accentForCollection(kind: CollectionKind): Color = when (kind) {
    CollectionKind.NewlyAdded -> Color(0xFF3E63DD)
    CollectionKind.Movies -> Color(0xFFE11D48)
    CollectionKind.Series -> Color(0xFF7C3AED)
    CollectionKind.TelegramLibrary -> Color(0xFF0284C7)
    CollectionKind.TorBoxLibrary -> Color(0xFF059669)
    CollectionKind.ContinueWatching -> Color(0xFFD97706)
    CollectionKind.Downloads -> Color(0xFF0D9488)
    CollectionKind.WatchLater -> Color(0xFF6366F1)
}
