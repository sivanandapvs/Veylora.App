package com.tmplayer.ui.browse

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.tmplayer.data.HomeCollections
import com.tmplayer.data.Thumbnails
import com.tmplayer.data.TopTenFilter
import com.tmplayer.i18n.Strings
import com.tmplayer.online.DiscoveryFeed
import com.tmplayer.online.DiscoveryGenre
import com.tmplayer.online.DiscoveryPage
import com.tmplayer.online.DiscoveryTitle
import com.tmplayer.online.MetaExtras
import com.tmplayer.online.MetaInfo
import com.tmplayer.online.MetaKind
import com.tmplayer.online.MetaProvider
import com.tmplayer.online.OnlineMetadata
import com.tmplayer.ui.components.SkeletonBox
import com.tmplayer.ui.components.TileBadge
import com.tmplayer.ui.components.TmAlertDialog
import com.tmplayer.ui.components.TmButton
import com.tmplayer.ui.components.TmSecondaryButton
import com.tmplayer.ui.components.rememberShimmer
import com.tmplayer.ui.i18n.LocalStrings
import com.tmplayer.ui.icons.TmIcons
import com.tmplayer.ui.online.MetaScoresRow
import com.tmplayer.ui.online.rememberMetaExtras
import com.tmplayer.ui.theme.Corner
import com.tmplayer.ui.theme.Floating
import com.tmplayer.ui.theme.FloatingTone
import com.tmplayer.ui.theme.Motion
import com.tmplayer.ui.theme.Scrims
import com.tmplayer.ui.theme.Tone
import com.tmplayer.ui.theme.floatingBorder
import com.tmplayer.ui.theme.focusRing
import com.tmplayer.ui.theme.rememberReducedMotion
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Real TMDB movie genre IDs across Action, Adventure, Animation, Comedy, Crime, Drama, Fantasy, Horror, Mystery, Romance, Sci-Fi, Thriller. */
private val wantedGenres = listOf(28, 12, 16, 35, 80, 18, 14, 27, 9648, 10749, 878, 53)

private const val DISCOVERY_HERO_ADVANCE_MS = 6_000L

internal fun LazyListScope.homeDiscovery(
    online: OnlineMetadata,
    language: String,
    start: Dp,
    end: Dp,
    catalogHome: CatalogHome? = null,
) {
    item(key = "tmdb-top-ten") {
        DiscoveryTopTenShelf(online, language, start, end, catalogHome)
    }
    item(key = "tmdb-genres") {
        DiscoveryGenresShelf(online, language, start, end, catalogHome)
    }
    item(key = "tmdb-recommended") {
        DiscoveryRecommendedShelf(online, language, start, end, catalogHome)
    }
    for (feed in listOf(
        DiscoveryFeed.TrendingMovies,
        DiscoveryFeed.TrendingShows,
        DiscoveryFeed.PopularMovies,
        DiscoveryFeed.PopularShows,
        DiscoveryFeed.Upcoming,
    )) {
        item(key = "tmdb-${feed.name}") {
            DiscoveryShelf(online, feed, language, start, end, catalogHome)
        }
    }
}

private data class PageLoad(val result: DiscoveryPage?)

/**
 * Fallback cinematic Hero Carousel backed by real TMDB Trending Movies & TV Shows
 * when the local starred chats have not supplied hero candidates yet.
 */
@Composable
internal fun DiscoveryHeroCarousel(
    online: OnlineMetadata,
    language: String,
    height: Dp,
    under: Dp,
    start: Dp,
    end: Dp,
    touch: Boolean,
    active: Boolean,
    onFocused: (Boolean) -> Unit = {},
    playFocus: FocusRequester? = null,
    header: (@Composable () -> Unit)? = null,
    catalogHome: CatalogHome? = null,
) {
    val s = LocalStrings.current
    val still = rememberReducedMotion() || Motion.reduced
    var attempt by remember { mutableIntStateOf(0) }
    val loaded by produceState<PageLoad?>(null, online, language, attempt) {
        value = null
        value = PageLoad(online.discover(DiscoveryFeed.Weekly))
    }
    val heroes = remember(loaded) {
        loaded?.result?.titles.orEmpty()
            .filter { !it.candidate.backdropUrl.isNullOrBlank() || !it.candidate.posterUrl.isNullOrBlank() }
            .take(5)
    }
    var selected by remember { mutableStateOf<DiscoveryTitle?>(null) }

    LaunchedEffect(heroes) {
        if (loaded != null) HomeFirstPaint.markReady()
    }

    Box(
        Modifier
            .fillMaxWidth()
            .height(height)
            .onFocusChanged { onFocused(it.hasFocus) },
    ) {
        if (loaded == null) {
            val shimmer = rememberShimmer()
            SkeletonBox(shimmer, Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(Scrims.bottomLong(160.dp)))
            header?.let {
                Box(Modifier.align(Alignment.TopStart).fillMaxWidth()) { it() }
            }
            return@Box
        }
        if (heroes.isEmpty()) {
            DiscoveryStatus(loaded, Modifier.align(Alignment.CenterStart).padding(start = start, end = end)) { attempt++ }
            header?.let {
                Box(Modifier.align(Alignment.TopStart).fillMaxWidth()) { it() }
            }
            return@Box
        }

        if (touch) {
            val pager = rememberPagerState(pageCount = { heroes.size })
            val dragged by pager.interactionSource.collectIsDraggedAsState()
            val scope = rememberCoroutineScope()
            LaunchedEffect(active, dragged, still, heroes.size, pager.currentPage) {
                if (!active || dragged || still || heroes.size < 2) return@LaunchedEffect
                delay(DISCOVERY_HERO_ADVANCE_MS)
                pager.animateScrollToPage((pager.currentPage + 1) % heroes.size)
            }
            val currentHero = heroes.getOrNull(pager.currentPage) ?: heroes.first()
            val heroMatch = remember(currentHero, catalogHome?.titles) {
                catalogHome?.matchLibrary(
                    tmdbId = currentHero.candidate.id,
                    kind = currentHero.kind,
                    title = currentHero.candidate.names.firstOrNull().orEmpty(),
                    year = currentHero.candidate.year,
                )
            }
            val heroScope = rememberCoroutineScope()
            var heroOpening by remember(currentHero) { mutableStateOf(false) }
            val uriHandler = LocalUriHandler.current
            HorizontalPager(
                state = pager,
                modifier = Modifier.fillMaxSize(),
                key = { "${heroes[it].kind}:${heroes[it].candidate.id}" },
            ) { page ->
                val title = heroes[page]
                val match = remember(title, catalogHome?.titles) {
                    catalogHome?.matchLibrary(
                        tmdbId = title.candidate.id,
                        kind = title.kind,
                        title = title.candidate.names.firstOrNull().orEmpty(),
                        year = title.candidate.year,
                    )
                }
                DiscoveryHeroArt(
                    title = title,
                    inLibrary = match != null,
                    under = under,
                    start = start,
                    end = end,
                    bottomReserve = 108.dp,
                )
            }
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(start = start, end = end, bottom = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (heroMatch != null && catalogHome != null) {
                        DiscoveryHeroCta(
                            label = if (heroOpening) s.commonLoading else s.commonPlay,
                            primary = true,
                            icon = TmIcons.Play,
                            onClick = {
                                if (!heroOpening) heroScope.launch {
                                    heroOpening = true
                                    try {
                                        if (!catalogHome.playDiscoveryTitle(heroMatch)) selected = currentHero
                                    } finally {
                                        heroOpening = false
                                    }
                                }
                            },
                        )
                    } else {
                        DiscoveryHeroCta(
                            label = s.discoveryOpenTmdb,
                            primary = true,
                            icon = TmIcons.OpenExternal,
                            onClick = {
                                val kindPath = if (currentHero.kind == MetaKind.Film) "movie" else "tv"
                                runCatching { uriHandler.openUri("https://www.themoviedb.org/$kindPath/${currentHero.candidate.id}") }
                            },
                        )
                    }
                    DiscoveryHeroInfoCircle(
                        contentDescription = s.detailOpenDetails,
                        onClick = { selected = currentHero },
                    )
                }
                CarouselDots(
                    count = heroes.size,
                    current = pager.currentPage,
                    onPick = { target -> scope.launch { pager.animateScrollToPage(target) } },
                )
            }
        } else {
            var currentPage by remember(heroes) { mutableIntStateOf(0) }
            LaunchedEffect(active, still, heroes.size, currentPage) {
                if (!active || still || heroes.size < 2) return@LaunchedEffect
                delay(DISCOVERY_HERO_ADVANCE_MS)
                currentPage = (currentPage + 1) % heroes.size
            }
            val currentHero = heroes.getOrNull(currentPage) ?: heroes.first()
            val tvMatch = remember(currentHero, catalogHome?.titles) {
                catalogHome?.matchLibrary(
                    tmdbId = currentHero.candidate.id,
                    kind = currentHero.kind,
                    title = currentHero.candidate.names.firstOrNull().orEmpty(),
                    year = currentHero.candidate.year,
                )
            }
            val tvScope = rememberCoroutineScope()
            var tvOpening by remember(currentHero) { mutableStateOf(false) }
            Crossfade(targetState = currentHero, label = "discoveryHero") { title ->
                val match = remember(title, catalogHome?.titles) {
                    catalogHome?.matchLibrary(
                        tmdbId = title.candidate.id,
                        kind = title.kind,
                        title = title.candidate.names.firstOrNull().orEmpty(),
                        year = title.candidate.year,
                    )
                }
                DiscoveryHeroArt(
                    title = title,
                    inLibrary = match != null,
                    under = under,
                    start = start,
                    end = end,
                    bottomReserve = 100.dp,
                )
            }
            header?.let {
                Box(Modifier.align(Alignment.TopStart).fillMaxWidth()) { it() }
            }
            Row(
                Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = start, bottom = 28.dp)
                    .onPreviewKeyEvent { event ->
                        if (event.type != KeyEventType.KeyDown || heroes.size < 2) return@onPreviewKeyEvent false
                        when (event.key) {
                            Key.DirectionRight -> {
                                currentPage = (currentPage + 1) % heroes.size
                                true
                            }
                            Key.DirectionLeft if currentPage > 0 -> {
                                currentPage -= 1
                                true
                            }
                            else -> false
                        }
                    },
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (tvMatch != null && catalogHome != null) {
                    DiscoveryHeroCta(
                        label = if (tvOpening) s.commonLoading else s.commonPlay,
                        primary = true,
                        icon = TmIcons.Play,
                        modifier = if (playFocus != null) Modifier.focusRequester(playFocus) else Modifier,
                        onClick = {
                            if (!tvOpening) tvScope.launch {
                                tvOpening = true
                                try {
                                    if (!catalogHome.playDiscoveryTitle(tvMatch)) selected = currentHero
                                } finally {
                                    tvOpening = false
                                }
                            }
                        },
                    )
                    DiscoveryHeroCta(
                        label = s.detailOpenDetails,
                        primary = false,
                        icon = TmIcons.Info,
                        onClick = { selected = currentHero },
                    )
                } else {
                    val uriHandler = LocalUriHandler.current
                    DiscoveryHeroCta(
                        label = s.detailOpenDetails,
                        primary = true,
                        icon = TmIcons.Info,
                        modifier = if (playFocus != null) Modifier.focusRequester(playFocus) else Modifier,
                        onClick = { selected = currentHero },
                    )
                    DiscoveryHeroCta(
                        label = s.discoveryOpenTmdb,
                        primary = false,
                        icon = TmIcons.OpenExternal,
                        onClick = {
                            val kindPath = if (currentHero.kind == MetaKind.Film) "movie" else "tv"
                            runCatching { uriHandler.openUri("https://www.themoviedb.org/$kindPath/${currentHero.candidate.id}") }
                        },
                    )
                }
            }
            CarouselDots(
                count = heroes.size,
                current = currentPage,
                onPick = { currentPage = it },
                focusable = false,
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = end, bottom = 36.dp),
            )
        }
    }

    selected?.let { DiscoveryDetails(it, catalogHome = catalogHome, onClose = { selected = null }) }
}

@Composable
private fun rememberDiscoveryExtras(title: DiscoveryTitle): Pair<MetaInfo, MetaExtras?> {
    val info = remember(title) {
        MetaInfo(
            provider = MetaProvider.Tmdb,
            id = title.candidate.id,
            kind = title.kind,
            title = title.candidate.names.firstOrNull().orEmpty(),
            year = title.candidate.year,
            overview = title.candidate.overview,
            posterUrl = title.candidate.posterUrl,
            backdropUrl = title.candidate.backdropUrl,
        )
    }
    return info to rememberMetaExtras(info)
}

@Composable
private fun BoxScope.DiscoveryHeroArt(
    title: DiscoveryTitle,
    inLibrary: Boolean = false,
    under: Dp,
    start: Dp,
    end: Dp,
    bottomReserve: Dp,
) {
    val s = LocalStrings.current
    val name = title.candidate.names.firstOrNull().orEmpty()
    val backdrop = title.candidate.backdropUrl ?: title.candidate.posterUrl
    Box(Modifier.fillMaxSize()) {
        DiscoveryArt(backdrop, ratio = null, name = name, modifier = Modifier.fillMaxSize())
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(
                            Color.Black.copy(alpha = 0.55f),
                            Color.Transparent,
                            Tone.background.copy(alpha = 0.65f),
                            Tone.background,
                        ),
                    ),
                ),
        )
        Box(
            Modifier
                .fillMaxWidth()
                .height(under + 72.dp)
                .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.55f), Color.Transparent))),
        )
        Column(
            Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(start = start, end = end, bottom = bottomReserve),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val (_, extras) = rememberDiscoveryExtras(title)
            val facts = remember(title, extras, s) { discoveryFactsLine(title, extras, s) }
            Box(
                Modifier
                    .clip(CircleShape)
                    .background(Tone.accent.copy(alpha = 0.18f))
                    .border(1.dp, Tone.accent.copy(alpha = 0.5f), CircleShape)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(
                    if (inLibrary) s.discoveryInLibrary else s.discoveryHeroEyebrow,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Tone.accent,
                )
            }
            Text(
                name,
                style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                color = Tone.text,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                facts,
                style = MaterialTheme.typography.bodyMedium,
                color = Tone.text.copy(alpha = 0.9f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            extras?.let { MetaScoresRow(it, maxLines = 1, limit = 3, centered = false, logoHeight = 16.dp) }
            if (title.candidate.overview.isNotBlank()) {
                Text(
                    title.candidate.overview,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Tone.muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun DiscoveryHeroCta(
    label: String,
    primary: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector = if (primary) TmIcons.Info else TmIcons.OpenExternal,
) {
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val fill by animateColorAsState(
        when {
            focused -> Tone.focusFill
            primary -> Tone.accent
            else -> Tone.surfaceHigh.copy(alpha = 0.85f)
        },
        Motion.standard(Motion.Fast),
        label = "heroCtaFill",
    )
    val ink by animateColorAsState(
        when {
            focused -> Tone.onFocusFill
            primary -> Tone.onAccent
            else -> Tone.text
        },
        Motion.standard(Motion.Fast),
        label = "heroCtaInk",
    )
    Row(
        modifier
            .heightIn(min = 46.dp)
            .clip(CircleShape)
            .background(fill)
            .then(if (!primary && !focused) Modifier.border(1.dp, Tone.outline, CircleShape) else Modifier)
            .clickable(interactionSource = interactions, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(18.dp))
        Text(label, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold), color = ink, maxLines = 1)
    }
}

@Composable
private fun DiscoveryHeroInfoCircle(
    contentDescription: String,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .size(46.dp)
            .clip(CircleShape)
            .background(Tone.surfaceHigh.copy(alpha = 0.72f))
            .border(1.dp, Tone.outline, CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Icon(TmIcons.Info, contentDescription = null, tint = Tone.text, modifier = Modifier.size(22.dp))
    }
}

@Composable
private fun DiscoveryTopTenShelf(
    online: OnlineMetadata,
    language: String,
    start: Dp,
    end: Dp,
    catalogHome: CatalogHome? = null,
) {
    val s = LocalStrings.current
    var filter by remember { mutableStateOf(TopTenFilter.All) }
    val feed = remember(filter) { HomeCollections.topTenFeed(filter) }
    var attempt by remember { mutableIntStateOf(0) }
    val loaded by produceState<PageLoad?>(null, online, feed, language, attempt) {
        value = null
        value = PageLoad(online.discover(feed))
    }
    var browsing by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<DiscoveryTitle?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(start = start, end = end),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    s.discoveryTopTen,
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = Tone.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if ((loaded?.result?.totalPages ?: 0) > 0) {
                TextButton(onClick = { browsing = true }) { Text(s.discoveryBrowse) }
            }
        }
        Row(
            Modifier.padding(start = start, end = end),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TopTenFilterPill(s.discoveryFilterAll, filter == TopTenFilter.All) { filter = TopTenFilter.All }
            TopTenFilterPill(s.discoveryFilterMovies, filter == TopTenFilter.Movies) { filter = TopTenFilter.Movies }
            TopTenFilterPill(s.discoveryFilterShows, filter == TopTenFilter.Shows) { filter = TopTenFilter.Shows }
        }
        val titles = loaded?.result?.titles.orEmpty()
        if (titles.isEmpty()) {
            DiscoveryStatus(loaded, Modifier.padding(start = start, end = end)) { attempt++ }
        } else {
            DiscoveryPosters(titles.take(10), start, end, ranked = true) { selected = it }
        }
    }
    selected?.let { DiscoveryDetails(it, catalogHome = catalogHome, onClose = { selected = null }) }
    if (browsing) DiscoveryBrowser(online, feed, language, s.discoveryTopTen, ranked = true, catalogHome = catalogHome) { browsing = false }
}

@Composable
private fun TopTenFilterPill(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val fill by animateColorAsState(
        when {
            active -> Tone.accent
            focused -> Tone.surfaceHigh
            else -> Tone.surface
        },
        Motion.standard(Motion.Fast),
        label = "topTenPillFill",
    )
    val ink = if (active) Tone.onAccent else Tone.text
    Box(
        Modifier
            .clip(CircleShape)
            .background(fill)
            .border(1.dp, if (active) Tone.accent else Tone.outline, CircleShape)
            .onFocusChanged { focused = it.isFocused }
            .focusRing(focused, CircleShape)
            .clickable(role = Role.Tab, onClick = onClick)
            .semantics { selected = active }
            .padding(horizontal = 14.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium),
            color = ink,
            maxLines = 1,
        )
    }
}

@Composable
private fun DiscoveryGenresShelf(
    online: OnlineMetadata,
    language: String,
    start: Dp,
    end: Dp,
    catalogHome: CatalogHome? = null,
) {
    val s = LocalStrings.current
    val genres by produceState<List<DiscoveryGenre>>(emptyList(), online, language) { value = online.movieGenres() }
    var selected by remember { mutableStateOf<DiscoveryGenre?>(null) }
    val shownGenres = remember(genres) {
        val byId = genres.associateBy { it.id }
        wantedGenres.mapNotNull(byId::get)
    }
    if (shownGenres.isEmpty()) return

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            s.discoveryGenres,
            Modifier.padding(start = start, end = end),
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
            color = Tone.text,
        )
        LazyRow(
            contentPadding = PaddingValues(start = start, end = end, top = 4.dp, bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            itemsIndexed(shownGenres, key = { _, genre -> genre.id }) { index, genre ->
                GenreCollectionCard(genre = genre, accentIndex = index, onClick = { selected = genre })
            }
        }
    }
    selected?.let { genre ->
        DiscoveryBrowser(online, DiscoveryFeed.Genre, language, genre.name, genre.id, catalogHome = catalogHome) { selected = null }
    }
}

@Composable
private fun GenreCollectionCard(
    genre: DiscoveryGenre,
    accentIndex: Int,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(Corner.Large)
    val swatch = remember(accentIndex) {
        val palette = listOf(
            Color(0xFF3E63DD),
            Color(0xFF0D9488),
            Color(0xFFD97706),
            Color(0xFFE11D48),
            Color(0xFF7C3AED),
            Color(0xFF0284C7),
        )
        palette[accentIndex % palette.size]
    }
    Box(
        Modifier
            .width(154.dp)
            .height(82.dp)
            .clip(shape)
            .background(
                Brush.linearGradient(
                    listOf(
                        swatch.copy(alpha = 0.24f),
                        Tone.surfaceHigh,
                    ),
                ),
            )
            .border(1.dp, if (focused) Tone.accent else Tone.outline, shape)
            .onFocusChanged { focused = it.isFocused }
            .focusRing(focused, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(14.dp),
    ) {
        Column(
            Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Icon(
                genreIconFor(genre.id),
                contentDescription = null,
                tint = swatch.copy(alpha = 0.95f),
                modifier = Modifier.size(20.dp),
            )
            Text(
                genre.name,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = Tone.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun genreIconFor(genreId: Int) = when (genreId) {
    28, 12, 878 -> TmIcons.PlayCircle
    16, 14 -> TmIcons.Star
    35 -> TmIcons.Favorite
    10749 -> TmIcons.Favorite
    80, 9648, 53 -> TmIcons.Search
    else -> TmIcons.Trailer
}

@Composable
private fun DiscoveryRecommendedShelf(
    online: OnlineMetadata,
    language: String,
    start: Dp,
    end: Dp,
    catalogHome: CatalogHome? = null,
) {
    val s = LocalStrings.current
    var attempt by remember { mutableIntStateOf(0) }
    val loaded by produceState<PageLoad?>(null, online, language, attempt) {
        value = null
        val weekly = online.discover(DiscoveryFeed.Weekly)?.titles.orEmpty()
        val movies = online.discover(DiscoveryFeed.PopularMovies)?.titles.orEmpty()
        val shows = online.discover(DiscoveryFeed.PopularShows)?.titles.orEmpty()
        val interleaved = ArrayList<DiscoveryTitle>(movies.size + shows.size)
        val max = maxOf(movies.size, shows.size)
        for (i in 0 until max) {
            movies.getOrNull(i)?.let(interleaved::add)
            shows.getOrNull(i)?.let(interleaved::add)
        }
        val curated = HomeCollections.recommendations(
            candidates = interleaved,
            excluding = weekly.take(10),
            limit = 12,
        )
        value = if (interleaved.isEmpty()) PageLoad(null) else PageLoad(DiscoveryPage(curated, page = 1, totalPages = 1))
    }
    var selected by remember { mutableStateOf<DiscoveryTitle?>(null) }
    val titles = loaded?.result?.titles.orEmpty()
    if (loaded != null && titles.isEmpty()) return

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            s.discoveryRecommended,
            Modifier.padding(start = start, end = end),
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
            color = Tone.text,
        )
        if (titles.isEmpty()) {
            DiscoveryStatus(loaded, Modifier.padding(start = start, end = end)) { attempt++ }
        } else {
            DiscoveryPosters(titles, start, end, ranked = false) { selected = it }
        }
    }
    selected?.let { DiscoveryDetails(it, catalogHome = catalogHome, onClose = { selected = null }) }
}

@Composable
private fun DiscoveryShelf(
    online: OnlineMetadata,
    feed: DiscoveryFeed,
    language: String,
    start: Dp,
    end: Dp,
    catalogHome: CatalogHome? = null,
) {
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
        Text(
            title,
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
            color = Tone.text,
        )
        if ((loaded?.result?.totalPages ?: 0) > 0) {
            TextButton(onClick = { browsing = true }) { Text(s.discoveryBrowse) }
        }
    }
    val titles = loaded?.result?.titles.orEmpty()
    if (titles.isEmpty()) {
        DiscoveryStatus(loaded, Modifier.padding(start = start, end = end)) { attempt++ }
    } else {
        DiscoveryPosters(titles.take(12), start, end, ranked = false) { selected = it }
    }
    selected?.let { DiscoveryDetails(it, catalogHome = catalogHome, onClose = { selected = null }) }
    if (browsing) DiscoveryBrowser(online, feed, language, title, catalogHome = catalogHome) { browsing = false }
}

@Composable
private fun DiscoveryBrowser(
    online: OnlineMetadata,
    feed: DiscoveryFeed,
    language: String,
    label: String,
    genre: Int? = null,
    ranked: Boolean = false,
    catalogHome: CatalogHome? = null,
    onClose: () -> Unit,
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
            Modifier
                .fillMaxWidth(0.92f)
                .clip(Floating.DialogShape)
                .background(FloatingTone.dialog)
                .border(floatingBorder(), Floating.DialogShape)
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(
                    label,
                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Tone.text,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                TextButton(onClick = onClose) { Text(s.commonClose) }
            }
            val titles = loaded?.result?.titles.orEmpty()
            if (titles.isEmpty()) {
                DiscoveryStatus(loaded) { attempt++ }
            } else {
                key(page) {
                    DiscoveryPosters(titles, 4.dp, 4.dp, ranked = ranked && page == 1) { selected = it }
                }
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TmSecondaryButton(enabled = page > 1, onClick = { page-- }) {
                    Text(s.discoveryPrevious)
                }
                val totalPages = loaded?.result?.totalPages?.takeIf { it > 0 }
                Text(
                    if (totalPages != null) {
                        "${s.messages.formatter.number(page)} / ${s.messages.formatter.number(totalPages)}"
                    } else {
                        s.messages.formatter.number(page)
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = Tone.muted,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
                TmButton(enabled = page < (loaded?.result?.totalPages ?: 0), onClick = { page++ }) {
                    Text(s.discoveryNext)
                }
            }
        }
    }
    selected?.let { DiscoveryDetails(it, catalogHome = catalogHome, onClose = { selected = null }) }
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
    titles: List<DiscoveryTitle>,
    start: Dp,
    end: Dp,
    ranked: Boolean,
    onSelect: (DiscoveryTitle) -> Unit,
) {
    val formatter = LocalStrings.current.messages.formatter
    val s = LocalStrings.current
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(if (ranked) 6.dp else 12.dp),
        contentPadding = PaddingValues(start = start, end = end, top = 6.dp, bottom = 6.dp),
    ) {
        itemsIndexed(titles, key = { _, title -> "${title.kind}:${title.candidate.id}" }) { index, title ->
            Row(verticalAlignment = Alignment.Bottom) {
                if (ranked) {
                    val rankText = formatter.number(index + 1)
                    Box(Modifier.width(if (index >= 9) 62.dp else 44.dp), contentAlignment = Alignment.BottomEnd) {
                        Text(
                            rankText,
                            color = Tone.background,
                            style = MaterialTheme.typography.displayLarge.copy(
                                fontSize = 86.sp,
                                fontWeight = FontWeight.Black,
                                letterSpacing = (-4).sp,
                            ),
                            maxLines = 1,
                        )
                        Text(
                            rankText,
                            color = Tone.accent,
                            style = MaterialTheme.typography.displayLarge.copy(
                                fontSize = 86.sp,
                                fontWeight = FontWeight.Black,
                                letterSpacing = (-4).sp,
                                drawStyle = Stroke(width = 3.5f, join = StrokeJoin.Round),
                            ),
                            maxLines = 1,
                        )
                    }
                }
                val name = title.candidate.names.firstOrNull().orEmpty()
                var focused by remember { mutableStateOf(false) }
                val shape = RoundedCornerShape(Corner.Large)
                Card(
                    onClick = { onSelect(title) },
                    shape = shape,
                    colors = CardDefaults.cardColors(containerColor = Tone.surface, contentColor = Tone.text),
                    modifier = Modifier
                        .width(if (ranked) 132.dp else 128.dp)
                        .then(if (ranked) Modifier.offset(x = (-6).dp) else Modifier)
                        .border(1.dp, if (focused) Tone.accent else Tone.outline, shape)
                        .onFocusChanged { focused = it.isFocused }
                        .focusRing(focused, shape),
                ) {
                    Box {
                        DiscoveryArt(title.candidate.posterUrl, ratio = 2f / 3f, name = name)
                        title.rating?.takeIf { it > 0.0 }?.let { score ->
                            TileBadge(
                                "★ ${formatter.decimal(score, 1)}",
                                Modifier.align(Alignment.TopEnd).padding(6.dp),
                            )
                        }
                    }
                    Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            name,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = Tone.text,
                        )
                        Text(
                            title.facts(s),
                            color = Tone.muted,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DiscoveryArt(
    url: String?,
    ratio: Float?,
    name: String,
    modifier: Modifier = Modifier,
) {
    val online = OnlineMetadata.current
    val image by produceState(url?.let { Thumbnails.peekOnline(it, 480) }, url, online) {
        if (value == null && url != null && online != null) value = Thumbnails.online(url, 480) { online.image(url) }
    }
    Box(
        modifier
            .fillMaxWidth()
            .then(if (ratio != null) Modifier.aspectRatio(ratio) else Modifier)
            .background(Tone.background),
        contentAlignment = Alignment.Center,
    ) {
        val art = image
        if (art != null) {
            Image(art, contentDescription = null, modifier = Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        } else {
            Text(
                name,
                Modifier.padding(10.dp),
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                color = Tone.muted,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun DiscoveryDetails(
    title: DiscoveryTitle,
    catalogHome: CatalogHome? = null,
    onClose: () -> Unit,
) {
    val s = LocalStrings.current
    val uri = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    val kind = if (title.kind == MetaKind.Film) "movie" else "tv"
    val name = title.candidate.names.firstOrNull().orEmpty()
    val (_, extras) = rememberDiscoveryExtras(title)
    val libraryMatch = remember(title, catalogHome?.titles) {
        catalogHome?.matchLibrary(title.candidate.id, title.kind, name, title.candidate.year)
    }
    var resolving by remember(title) { mutableStateOf(false) }
    var unavailable by remember(title) { mutableStateOf(false) }

    TmAlertDialog(
        onDismissRequest = onClose,
        title = { Text(name, color = Tone.text) },
        text = {
            Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(Corner.Small))) {
                    DiscoveryArt(title.candidate.backdropUrl ?: title.candidate.posterUrl, 16f / 9f, name)
                }
                Text(discoveryFactsLine(title, extras, s), color = Tone.accent, style = MaterialTheme.typography.labelLarge)
                extras?.let { MetaScoresRow(it, maxLines = 2, limit = 3, centered = false, logoHeight = 16.dp) }
                if (title.candidate.overview.isNotBlank()) {
                    Text(title.candidate.overview, color = Tone.text, style = MaterialTheme.typography.bodyMedium)
                }
                if (catalogHome != null && (libraryMatch == null || unavailable)) {
                    Text(
                        s.discoveryNotInLibrary,
                        color = Tone.muted,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        },
        dismissButton = { TmSecondaryButton(onClick = onClose) { Text(s.commonClose) } },
        confirmButton = {
            if (libraryMatch != null && catalogHome != null && !unavailable) {
                TmButton(
                    enabled = !resolving,
                    onClick = {
                        scope.launch {
                            resolving = true
                            try {
                                val started = catalogHome.playDiscoveryTitle(libraryMatch)
                                if (started) onClose() else unavailable = true
                            } finally {
                                resolving = false
                            }
                        }
                    },
                ) { Text(if (resolving) s.commonLoading else s.discoveryInLibrary) }
            } else {
                TmButton(onClick = {
                    runCatching { uri.openUri("https://www.themoviedb.org/$kind/${title.candidate.id}") }
                }) { Text(s.discoveryOpenTmdb) }
            }
        },
    )
}

private fun discoveryFactsLine(title: DiscoveryTitle, extras: MetaExtras?, strings: Strings): String {
    val formatter = strings.messages.formatter
    val genres = extras?.genres?.take(2)?.joinToString(", ")?.ifBlank { null }
    val length = if (title.kind == MetaKind.Film) {
        extras?.runtimeMin?.takeIf { it > 0 }?.let { formatter.duration(it * 60L) }
    } else {
        extras?.seasons?.takeIf { it > 0 }?.let { strings.metadataSeasons(it) }
    }
    return listOfNotNull(
        if (title.kind == MetaKind.Film) strings.discoveryMovie else strings.discoveryTv,
        title.candidate.year?.let(formatter::number),
        genres,
        length,
        title.rating?.takeIf { it > 0.0 }?.let { "★ ${formatter.decimal(it, 1)}" },
    ).joinToString(" · ")
}

private fun DiscoveryTitle.facts(strings: Strings): String = discoveryFactsLine(this, null, strings)

private fun DiscoveryFeed.label(s: Strings): String = when (this) {
    DiscoveryFeed.Weekly -> s.discoveryTopTen
    DiscoveryFeed.TrendingMovies -> s.discoveryTrendingMovies
    DiscoveryFeed.TrendingShows -> s.discoveryTrendingShows
    DiscoveryFeed.PopularMovies -> s.discoveryPopularMovies
    DiscoveryFeed.PopularShows -> s.discoveryPopularShows
    DiscoveryFeed.Upcoming -> s.discoveryUpcoming
    DiscoveryFeed.Genre -> s.discoveryGenres
}
