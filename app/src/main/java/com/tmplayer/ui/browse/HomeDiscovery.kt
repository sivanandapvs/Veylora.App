package com.tmplayer.ui.browse

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.tmplayer.data.Thumbnails
import com.tmplayer.i18n.Strings
import com.tmplayer.online.DiscoveryFeed
import com.tmplayer.online.DiscoveryGenre
import com.tmplayer.online.DiscoveryPage
import com.tmplayer.online.DiscoveryTitle
import com.tmplayer.online.MetaKind
import com.tmplayer.online.OnlineMetadata
import com.tmplayer.ui.components.TmAlertDialog
import com.tmplayer.ui.i18n.LocalStrings
import com.tmplayer.ui.theme.Tone
import com.tmplayer.ui.theme.focusRing

private val wantedGenres = listOf(28, 12, 16, 35, 80, 18, 14, 27, 9648, 10749, 878, 53)

internal fun LazyListScope.homeDiscovery(online: OnlineMetadata, language: String, start: Dp, end: Dp) {
    for (feed in DiscoveryFeed.entries.filterNot { it == DiscoveryFeed.Genre }) {
        item(key = "tmdb-${feed.name}") {
            DiscoveryShelf(online, feed, language, start, end)
        }
    }
    item(key = "tmdb-genres") {
        val s = LocalStrings.current
        val genres by produceState<List<DiscoveryGenre>>(emptyList(), online, language) { value = online.movieGenres() }
        var selected by remember { mutableStateOf<DiscoveryGenre?>(null) }
        if (genres.isNotEmpty()) {
            Text(s.discoveryGenres, Modifier.padding(start = start), style = MaterialTheme.typography.titleLarge)
            LazyRow(
                contentPadding = PaddingValues(start = start, end = end, top = 4.dp, bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val byId = genres.associateBy { it.id }
                items(wantedGenres.mapNotNull(byId::get), key = { it.id }) { genre ->
                    OutlinedButton(onClick = { selected = genre }) { Text(genre.name) }
                }
            }
        }
        selected?.let { genre ->
            DiscoveryBrowser(online, DiscoveryFeed.Genre, language, genre.name, genre.id) { selected = null }
        }
    }
}

private data class PageLoad(val result: DiscoveryPage?)

@Composable
private fun DiscoveryShelf(online: OnlineMetadata, feed: DiscoveryFeed, language: String, start: Dp, end: Dp) {
    val s = LocalStrings.current
    var attempt by remember { mutableIntStateOf(0) }
    val loaded by produceState<PageLoad?>(null, online, feed, language, attempt) {
        value = null
        value = PageLoad(online.discover(feed))
    }
    var browsing by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<DiscoveryTitle?>(null) }
    val title = feed.label(s)
    Row(
        Modifier.fillMaxWidth().padding(start = start, end = end),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(title, style = MaterialTheme.typography.titleLarge)
        if ((loaded?.result?.totalPages ?: 0) > 0) {
            TextButton(onClick = { browsing = true }) { Text(s.discoveryBrowse) }
        }
    }
    val titles = loaded?.result?.titles.orEmpty()
    if (titles.isEmpty()) {
        DiscoveryStatus(loaded, Modifier.padding(start = start, end = end)) { attempt++ }
    } else {
        DiscoveryPosters(if (feed == DiscoveryFeed.Weekly) titles.take(10) else titles.take(12),
            start, end, ranked = feed == DiscoveryFeed.Weekly) { selected = it }
    }
    selected?.let { DiscoveryDetails(it, onClose = { selected = null }) }
    if (browsing) DiscoveryBrowser(online, feed, language, title) { browsing = false }
}

@Composable
private fun DiscoveryBrowser(
    online: OnlineMetadata, feed: DiscoveryFeed, language: String, label: String, genre: Int? = null, onClose: () -> Unit,
) {
    val s = LocalStrings.current
    var page by remember { mutableIntStateOf(1) }
    var attempt by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf<DiscoveryTitle?>(null) }
    val loaded by produceState<PageLoad?>(null, online, feed, language, genre, page, attempt) {
        value = null
        value = PageLoad(online.discover(feed, page, genre))
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier.fillMaxWidth(0.9f).clip(MaterialTheme.shapes.extraLarge)
                .background(Tone.surface).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(label, style = MaterialTheme.typography.headlineSmall)
                TextButton(onClick = onClose) { Text(s.commonClose) }
            }
            val titles = loaded?.result?.titles.orEmpty()
            if (titles.isEmpty()) {
                DiscoveryStatus(loaded) { attempt++ }
            } else {
                key(page) { DiscoveryPosters(titles, 6.dp, 6.dp, ranked = false) { selected = it } }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(enabled = page > 1, onClick = { page-- }) { Text(s.discoveryPrevious) }
                Text(s.messages.formatter.number(page))
                OutlinedButton(enabled = page < (loaded?.result?.totalPages ?: 0), onClick = { page++ }) { Text(s.discoveryNext) }
            }
        }
    }
    selected?.let { DiscoveryDetails(it, onClose = { selected = null }) }
}

@Composable
private fun DiscoveryStatus(loaded: PageLoad?, modifier: Modifier = Modifier, onRetry: () -> Unit) {
    val s = LocalStrings.current
    Row(modifier.heightIn(min = 64.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            when {
                loaded == null -> s.commonLoading
                loaded.result == null -> s.discoveryError
                else -> s.discoveryEmpty
            },
            color = Tone.muted,
        )
        if (loaded != null && loaded.result == null) TextButton(onClick = onRetry) { Text(s.commonTryAgain) }
    }
}

@Composable
private fun DiscoveryPosters(
    titles: List<DiscoveryTitle>, start: Dp, end: Dp, ranked: Boolean, onSelect: (DiscoveryTitle) -> Unit,
) {
    val formatter = LocalStrings.current.messages.formatter
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(start = start, end = end, top = 6.dp, bottom = 6.dp),
    ) {
        itemsIndexed(titles, key = { _, title -> "${title.kind}:${title.candidate.id}" }) { index, title ->
            Row(verticalAlignment = Alignment.Bottom) {
                if (ranked) {
                    Text(formatter.number(index + 1), color = Tone.accent,
                        style = MaterialTheme.typography.displayLarge.copy(fontSize = 64.sp, drawStyle = Stroke(width = 2f)))
                }
                val name = title.candidate.names.first()
                var focused by remember { mutableStateOf(false) }
                val shape = MaterialTheme.shapes.large
                Card(onClick = { onSelect(title) }, shape = shape, modifier = Modifier.width(124.dp)
                    .onFocusChanged { focused = it.isFocused }.focusRing(focused, shape)) {
                    DiscoveryArt(title.candidate.posterUrl, ratio = 2f / 3, name = name)
                    Column(Modifier.padding(8.dp)) {
                        Text(name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                        Text(title.facts(LocalStrings.current), color = Tone.muted,
                            style = MaterialTheme.typography.labelSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun DiscoveryArt(url: String?, ratio: Float, name: String) {
    val online = OnlineMetadata.current
    val image by produceState(url?.let { Thumbnails.peekOnline(it, 480) }, url, online) {
        if (value == null && url != null && online != null) value = Thumbnails.online(url, 480) { online.image(url) }
    }
    Box(Modifier.fillMaxWidth().aspectRatio(ratio).background(Tone.background), contentAlignment = Alignment.Center) {
        val art = image
        if (art != null) Image(art, contentDescription = null, modifier = Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        else Text(name, Modifier.padding(10.dp), maxLines = 3, overflow = TextOverflow.Ellipsis, color = Tone.muted)
    }
}

@Composable
private fun DiscoveryDetails(title: DiscoveryTitle, onClose: () -> Unit) {
    val s = LocalStrings.current
    val uri = LocalUriHandler.current
    val kind = if (title.kind == MetaKind.Film) "movie" else "tv"
    val name = title.candidate.names.first()
    TmAlertDialog(
        onDismissRequest = onClose,
        title = { Text(name) },
        text = {
            Column(Modifier.heightIn(max = 350.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DiscoveryArt(title.candidate.backdropUrl, 16f / 9, name)
                Text(title.facts(s))
                if (title.candidate.overview.isNotBlank()) Text(title.candidate.overview)
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text(s.commonClose) } },
        confirmButton = {
            TextButton(onClick = {
                runCatching { uri.openUri("https://www.themoviedb.org/$kind/${title.candidate.id}") }
            }) { Text(s.discoveryOpenTmdb) }
        },
    )
}

private fun DiscoveryTitle.facts(strings: Strings): String {
    val formatter = strings.messages.formatter
    return listOfNotNull(
        if (kind == MetaKind.Film) strings.discoveryMovie else strings.discoveryTv,
        candidate.year?.let(formatter::number),
        rating?.let { "${formatter.decimal(it, 1)}/10" },
    ).joinToString(" ? ")
}

private fun DiscoveryFeed.label(s: Strings): String = when (this) {
    DiscoveryFeed.Weekly -> s.discoveryTopTen
    DiscoveryFeed.TrendingMovies -> s.discoveryTrendingMovies
    DiscoveryFeed.TrendingShows -> s.discoveryTrendingShows
    DiscoveryFeed.PopularMovies -> s.discoveryPopularMovies
    DiscoveryFeed.PopularShows -> s.discoveryPopularShows
    DiscoveryFeed.Upcoming -> s.discoveryUpcoming
    DiscoveryFeed.Genre -> s.discoveryGenres
}
