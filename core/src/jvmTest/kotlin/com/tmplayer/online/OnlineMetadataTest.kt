package com.tmplayer.online

import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * The metadata rules over a fake network: matching films, shows and anime, the safe "no match",
 * a 429, a refused key, the cache and its TTL, the purge, and the language fallback. Nothing here
 * reaches the internet.
 */
class OnlineMetadataTest {

    /** Answers by the first rule whose text the URL (or the POST body) contains; records every request. */
    private class FakeHttp : HttpTransport {
        val requests = mutableListOf<HttpRequest>()
        val rules = mutableListOf<Pair<(HttpRequest) -> Boolean, (HttpRequest) -> HttpResponse>>()

        fun on(part: String, code: Int = 200, headers: Map<String, String> = emptyMap(), body: () -> String) {
            rules += { r: HttpRequest -> part in r.url || (r.body?.contains(part) == true) } to { _: HttpRequest ->
                HttpResponse(code, headers, body().toByteArray())
            }
        }

        fun count(part: String) = requests.count { part in it.url || it.body?.contains(part) == true }

        override suspend fun send(request: HttpRequest): HttpResponse {
            requests += request
            val rule = rules.firstOrNull { it.first(request) } ?: return HttpResponse(404, body = "{}".toByteArray())
            return rule.second(request)
        }
    }

    private var clock = 1_800_000_000_000L
    private val http = FakeHttp()
    private val dir: File = Files.createTempDirectory("tm-meta").toFile()

    private fun metadata(
        key: String = "build-key",
        lang: String = "en",
        enabled: Boolean = true,
        omdbKey: String = "",
        cache: MetadataCache = MetadataCache(File(dir, "cache"), now = { clock }),
    ): OnlineMetadata {
        val store = MetadataStore(File(dir, "metadata.properties"))
        store.update { it.copy(enabled = enabled) }
        return OnlineMetadata(
            buildKey = key,
            omdbKey = omdbKey,
            store = store,
            cache = cache,
            appVersion = "test",
            http = http,
            now = { clock },
            sleep = { clock += it },
            language = { lang },
        )
    }

    private fun query(name: String, caption: String? = null) = MetaQuery.of(name, caption) ?: error("no query for $name")

    // ---- canned answers ---------------------------------------------------------------------

    private val bunnySearch = """{"results":[{"id":10378,"title":"Big Buck Bunny","original_title":"Big Buck Bunny",
        "release_date":"2008-04-10","overview":"A giant rabbit has had enough.","poster_path":"/bbb.jpg","backdrop_path":"/bbb-wide.jpg"}]}"""

    private val harbourSearch = """{"results":[{"id":555,"name":"Harbour Notes","original_name":"Harbour Notes",
        "first_air_date":"2021-03-01","overview":"A town by the sea.","poster_path":"/hn.jpg","backdrop_path":"/hn-wide.jpg"}]}"""

    private val harbourEpisode = """{"name":"The Storm","overview":"The storm reaches the harbour.","still_path":"/hn-1-2.jpg"}"""

    private val frieren = """{"data":{"Page":{"media":[{"id":154587,"format":"TV","seasonYear":2023,
        "title":{"romaji":"Sousou no Frieren","english":"Frieren: Beyond Journey's End","native":"x"},
        "synonyms":[],"description":"An elf mage<br>outlives her friends.","coverImage":{"large":"https://s4.anilist.co/f.jpg"},
        "bannerImage":"https://s4.anilist.co/fb.jpg"}]}}}"""

    // ---- matching ---------------------------------------------------------------------------

    private fun cloud(name: String, transfer: String, fileId: Long = 4, markers: String = "") =
        com.tmplayer.torbox.TorBoxMedia(com.tmplayer.torbox.TorBoxFile(
            torrentId = 12, fileId = fileId, name = name, size = 100, added = "", ready = true,
            transferName = transfer, metadataMarkers = markers,
        )).toMediaItem()

    @Test
    fun weeklyDiscoveryKeepsTmdbOrderAndOmitsPeopleAndUnratedScores() = runBlocking {
        http.on("trending/all/week") {
            """{"total_pages":3,"results":[
                {"id":44,"media_type":"person","name":"Actor"},
                {"id":12,"media_type":"tv","name":"Show","vote_average":7.5,"vote_count":20},
                {"id":12,"media_type":"movie","title":"Movie","vote_average":9.0,"vote_count":0},
                {"id":13,"media_type":"movie","title":"Another title","adult":true},
                {"id":12,"media_type":"tv","name":"Duplicate"}
            ]}"""
        }
        val metadata = metadata(lang = "fr-FR")
        val results = (1..2).map { async { metadata.discover(DiscoveryFeed.Weekly) } }.map { it.await() }
        assertEquals(results.first(), results.last())
        val first = results.first()!!
        assertEquals(listOf(MetaKind.Show, MetaKind.Film), first.titles.map { it.kind })
        assertEquals(listOf(7.5, null), first.titles.map { it.rating })
        assertEquals(3, first.totalPages)
        assertEquals(1, http.count("trending/all/week"))
        metadata.discover(DiscoveryFeed.Weekly, page = 2)
        assertTrue(http.requests.any { it.url.contains("language=fr-FR&page=2") })
    }

    @Test
    fun movieGenresAndDiscoveryUseTmdbIds() = runBlocking {
        http.on("genre/movie/list") { """{"genres":[{"id":28,"name":"Action"}]}""" }
        http.on("discover/movie") { bunnySearch }
        val metadata = metadata()
        val genre = metadata.movieGenres().single()
        assertEquals(28, genre.id)
        assertEquals("Action", genre.name)
        assertEquals("10378", metadata.discover(DiscoveryFeed.Genre, genre = genre.id)?.titles?.single()?.candidate?.id)
        assertTrue(http.requests.any { it.url.contains("with_genres=28") })
    }

    @Test
    fun torBoxConsidersBothNamesAndKeepsTheMatchAfterARename() = runBlocking {
        http.on("search/movie?query=Big+Buck+Bunny") { bunnySearch }
        http.on("search/movie?query=An+Unrelated+Filename") { """{"results":[]}""" }
        http.on("movie/10378") { """{"id":10378,"title":"Big Buck Bunny","release_date":"2008-04-10"}""" }
        val item = cloud("An.Unrelated.Filename.2008.1080p.AV1.mkv", "Big.Buck.Bunny.2008.4K.DDP5.1-GRP")
        val online = metadata()
        val first = kotlinx.coroutines.coroutineScope {
            val pending = List(2) { async { online.lookup(item.metaQuery!!) } }
            pending.map { it.await() }
        }
        val info = (first[0] as MetaResult.Found).info
        assertEquals(first[0], first[1])
        assertEquals("10378", info.id)
        assertEquals("2008-04-10", info.date)
        assertNull(info.posterUrl)
        assertEquals(1, http.count("search/movie?query=Big+Buck+Bunny"))
        assertEquals(1, http.count("search/movie?query=An+Unrelated+Filename"))
        val renamed = cloud("video.720p.mkv", "")
        assertEquals(item.id, renamed.id)
        val calls = http.requests.size
        assertEquals(first[0], metadata(key = "").lookup(renamed.metaQuery!!))
        assertEquals(calls, http.requests.size)
        assertNotEquals(item.id, cloud(item.fileName, "", fileId = 5).id)
    }

    @Test
    fun torBoxResolvesAnImdbShowAndUsesItsOwnTmdbEpisode() = runBlocking {
        val item = cloud("S02E03.2160p.HEVC.Atmos.mkv", "Harbour.Notes.2021.S02.1080p", markers = "{imdb-tt1234567}")
        val query = item.metaQuery!!
        assertEquals("Harbour Notes", query.title)
        assertEquals(2021, query.year)
        assertEquals(2, query.season)
        assertEquals(3, query.episode)
        assertEquals("tt1234567", query.imdbId)
        http.on("/find/tt1234567") { harbourSearch.replace("\"results\"", "\"tv_results\"") }
        http.on("tv/555/season/2/episode/3") { harbourEpisode.dropLast(1) + ""","air_date":"2023-05-04","runtime":46}""" }
        http.on("tv/555") { """{"id":555,"name":"Harbour Notes","first_air_date":"2021-03-01"}""" }
        val online = metadata()
        val info = (online.lookup(query) as MetaResult.Found).info
        assertEquals(MetaKind.Show, info.kind)
        assertEquals("Harbour Notes", info.title)
        assertEquals("The Storm", info.episode?.name)
        assertEquals("2023-05-04", info.episode?.airDate)
        assertEquals(46, info.episode?.runtimeMin)
        assertNull((online.lookup(query.showOnly()) as MetaResult.Found).info.episode)
        assertEquals(0, http.count("tvmaze"))
        assertEquals(0, http.count("search/"))
        assertEquals(1, http.count("/find/tt1234567"))
    }

    @Test
    fun torBoxDeclinesAnEqualMovieAndShowAndAcceptsAManualPick() = runBlocking {
        http.on("search/movie") { bunnySearch }
        http.on("search/tv") { bunnySearch.replace("\"title\"", "\"name\"").replace("\"release_date\"", "\"first_air_date\"").replace("10378", "7") }
        http.on("movie/10378") { """{"id":10378,"title":"Big Buck Bunny"}""" }
        val item = cloud("Big.Buck.Bunny.2008.480p.x265.AAC.mkv", "Big.Buck.Bunny.2008")
        val query = item.metaQuery!!
        val online = metadata()
        assertEquals(MetaResult.NoMatch, online.lookup(query))
        val correction = com.tmplayer.data.VideoCorrection(pick = com.tmplayer.data.PosterPick(
            10378, posterUrl = "https://image.tmdb.org/t/p/w342/picked.jpg",
        ), title = "My title")
        val key = com.tmplayer.data.VideoCorrections.keyName(item)
        assertEquals(item.id, com.tmplayer.data.VideoCorrections.idOf(key))
        val pick = com.tmplayer.data.VideoCorrection.decode(correction.encode()).pick!!
        assertEquals(correction.pick, pick)
        val found = online.lookup(pick.forcing(query)) as MetaResult.Found
        assertEquals("10378", found.info.id)
    }

    @Test
    fun torBoxMatchesASeasonByTitleEvenWhenTheYearIsForTheSeason() = runBlocking {
        val item = cloud("Harbour.Notes.S02E03.1080p.mkv", "Harbour.Notes.2023.S02.1080p")
        http.on("search/tv") {
            harbourSearch.replace(
                """{"results":[""",
                """{"results":[{"id":771,"name":"Harbor Notes","first_air_date":"2023-06-01"},""",
            )
        }
        http.on("tv/555/season/2/episode/3") { harbourEpisode }
        http.on("tv/555") { """{"id":555,"name":"Harbour Notes","first_air_date":"2021-03-01"}""" }
        val info = (metadata().lookup(item.metaQuery!!) as MetaResult.Found).info
        assertEquals("555", info.id)
        assertEquals(2021, info.year)
        assertEquals("The Storm", info.episode?.name)
        assertEquals(0, http.count("search/movie"))
    }

    @Test
    fun torBoxBacksOffAfterATemporaryFailure() = runBlocking {
        http.on("search/movie", code = 503) { "{}" }
        val query = cloud("Big.Buck.Bunny.2008.mkv", "").metaQuery!!
        val online = metadata()
        assertEquals(MetaResult.Unavailable, online.lookup(query))
        assertEquals(2, http.count("search/movie"))
        assertEquals(MetaResult.Unavailable, online.lookup(query))
        assertEquals(2, http.count("search/movie"))
        clock += 31_000
        assertEquals(MetaResult.Unavailable, online.lookup(query))
        assertEquals(4, http.count("search/movie"))
    }

    @Test
    fun torBoxTypedTmdbLinkSkipsTextSearch() = runBlocking {
        val item = cloud("Episode.S02E03.mkv", "Unknown", markers = "https://www.themoviedb.org/tv/555-harbour")
        http.on("tv/555") { """{"id":555,"name":"Harbour Notes"}""" }
        val query = item.metaQuery!!
        assertEquals(555, query.tmdbId)
        assertEquals(MetaKind.Show, query.explicitKind)
        assertEquals("555", (metadata().lookup(query.showOnly()) as MetaResult.Found).info.id)
        val renamedWithoutMarker = cloud("video.mkv", "").metaQuery!!
        assertEquals("555", (metadata(key = "").lookup(renamedWithoutMarker) as MetaResult.Found).info.id)
        assertEquals(0, http.count("search/"))
        assertEquals(0, http.count("movie/"))
    }

    @Test
    fun aFilmIsMatchedByTitleAndYear() = runBlocking {
        http.on("search/movie") { bunnySearch }
        val result = metadata().lookup(query("Big.Buck.Bunny.2008.1080p.BluRay.x264.mkv"))
        val info = (result as MetaResult.Found).info
        assertEquals(MetaProvider.Tmdb, info.provider)
        assertEquals(MetaKind.Film, info.kind)
        assertEquals("Big Buck Bunny", info.title)
        assertEquals(2008, info.year)
        assertEquals("A giant rabbit has had enough.", info.overview)
        assertEquals("https://image.tmdb.org/t/p/w342/bbb.jpg", info.posterUrl)
        assertEquals("https://image.tmdb.org/t/p/w780/bbb-wide.jpg", info.backdropUrl)
        val sent = http.requests.single().url
        assertTrue(sent, "query=Big+Buck+Bunny" in sent && "year=2008" in sent && "language=en-US" in sent)
        assertTrue("the key travels as api_key", "api_key=build-key" in sent)
    }

    @Test
    fun aReadTokenTravelsAsABearerHeaderNotInTheAddress() = runBlocking {
        http.on("search/movie") { bunnySearch }
        val token = "eyJ" + "a".repeat(60)
        metadata(key = token).lookup(query("Big Buck Bunny (2008).mp4"))
        val sent = http.requests.single()
        assertFalse(token in sent.url)
        assertEquals("Bearer $token", sent.headers["Authorization"])
    }

    @Test
    fun aYearOneOffIsStillTakenAfterASecondSearchWithoutIt() = runBlocking {
        http.on("year=2009") { """{"results":[]}""" }
        http.on("search/movie") { bunnySearch }
        val result = metadata().lookup(query("Big.Buck.Bunny.2009.mkv"))
        assertTrue(result is MetaResult.Found)
        assertEquals(2, http.count("search/movie"))
    }

    @Test
    fun aSeriesEpisodeTakesTheShowAndItsEpisodeFromTmdb() = runBlocking {
        http.on("search/tv") { harbourSearch }
        http.on("tv/555/season/2/episode/3") { harbourEpisode }
        val info = (metadata().lookup(query("Harbour.Notes.S02E03.1080p.WEB-DL.mkv")) as MetaResult.Found).info
        assertEquals(MetaKind.Show, info.kind)
        assertEquals("Harbour Notes", info.title)
        assertEquals("A town by the sea.", info.overview)
        val episode = info.episode ?: error("no episode")
        assertEquals(2, episode.season)
        assertEquals(3, episode.number)
        assertEquals("The Storm", episode.name)
        assertEquals("https://image.tmdb.org/t/p/w300/hn-1-2.jpg", info.wideUrl)
    }

    @Test
    fun withoutAKeyShowsComeFromTvMazeWithTheirEpisodes() = runBlocking {
        http.on("search/shows") { """[{"show":{"id":169,"name":"Harbour Notes","premiered":"2021-03-01","summary":"<p><b>Harbour Notes</b> is set by the sea.</p>",
            "image":{"medium":"https://static.tvmaze.com/hn.jpg"}}}]""" }
        http.on("shows/169/episodebynumber?season=1&number=2") {
            """{"name":"Low Tide","summary":"<p>The boats stay in.</p>","image":{"medium":"https://static.tvmaze.com/e.jpg"}}"""
        }
        val online = metadata(key = "")
        assertEquals(TmdbState.NoKey, online.tmdbState())
        val info = (online.lookup(query("Harbour Notes 1x02.mp4")) as MetaResult.Found).info
        assertEquals(MetaProvider.TvMaze, info.provider)
        assertEquals("Harbour Notes is set by the sea.", info.overview)
        assertEquals("Low Tide", info.episode?.name)
        assertEquals("The boats stay in.", info.episode?.overview)
        assertEquals(0, http.count("themoviedb"))
    }

    @Test
    fun tvmazeChoosesTheMatchingTitleInsteadOfTheFirstResult() = runBlocking {
        http.on("search/shows") {
            """[{"show":{"id":1,"name":"Harbour Stories","premiered":"2021-01-01"}},
                {"show":{"id":2,"name":"Harbour Notes","premiered":"2021-01-01"}}]"""
        }
        val info = (metadata().lookup(query("Harbour Notes 2023 S02E01.mkv").showOnly()) as MetaResult.Found).info
        assertEquals(MetaProvider.TvMaze, info.provider)
        assertEquals("2", info.id)
        assertEquals(0, http.count("search/tv"))
    }

    @Test
    fun tvmazeEpisodeFallsBackToIndependentlyResolvedTmdbShow() = runBlocking {
        http.on("search/shows") { """[{"show":{"id":169,"name":"Harbour Notes","premiered":"2021-03-01"}}]""" }
        http.on("search/tv") { harbourSearch }
        http.on("tv/555/season/1/episode/2") { harbourEpisode }
        val info = (metadata().lookup(query("Harbour Notes S01E02.mkv")) as MetaResult.Found).info
        assertEquals(MetaProvider.TvMaze, info.provider)
        assertEquals("169", info.id)
        assertEquals("The Storm", info.episode?.name)
    }

    @Test
    fun omdbSuppliesAMovieWhenTmdbHasNoMatch() = runBlocking {
        http.on("search/movie") { """{"results":[]}""" }
        http.on("omdbapi.com") { """{"Response":"True","Type":"movie","Title":"Big Buck Bunny","Year":"2008","imdbID":"tt1234567","Plot":"A rabbit.","Poster":"https://example.com/p.jpg"}""" }
        val info = (metadata(omdbKey = "test").lookup(query("Big Buck Bunny (2008).mkv")) as MetaResult.Found).info
        assertEquals(MetaProvider.Omdb, info.provider)
        assertEquals("tt1234567", info.id)
        assertEquals("A rabbit.", info.overview)
    }

    @Test
    fun animeGoesToAniListFirst() = runBlocking {
        http.on("graphql.anilist.co") { frieren }
        val q = query("[SubsPlease] Sousou no Frieren - 05 (1080p) [ABCD1234].mkv")
        assertTrue("fansub shapes read as anime", q.anime)
        val info = (metadata().lookup(q) as MetaResult.Found).info
        assertEquals(MetaProvider.AniList, info.provider)
        assertEquals("Frieren: Beyond Journey's End", info.title)
        assertEquals("An elf mage\noutlives her friends.", info.overview)
        assertEquals("https://s4.anilist.co/fb.jpg", info.wideUrl)
        assertEquals(0, http.count("themoviedb"))
        assertEquals("one POST to AniList", 1, http.requests.size)
        assertEquals("POST", http.requests.single().method)
    }

    @Test
    fun aForcedTmdbIdSkipsTheSearch() = runBlocking {
        http.on("movie/10378") { bunnySearch.substringAfter("[").substringBeforeLast("]") }
        val info = (metadata().lookup(query("my-copy {tmdb-10378}.mkv")) as MetaResult.Found).info
        assertEquals("10378", info.id)
        assertEquals(0, http.count("search"))
    }

    private val lokiSearch = """{"results":[{"id":84958,"name":"Loki","original_name":"Loki",
        "first_air_date":"2021-06-09","overview":"The god of mischief steps out.","poster_path":"/loki.jpg","backdrop_path":"/loki-wide.jpg"}]}"""

    /** A chat with both seasons of a show whose second season's files carry that season's year. */
    private fun lokiSeries(): com.tmplayer.data.Series {
        var id = 1L
        fun video(name: String) = com.tmplayer.data.MediaItem(
            chatId = 7, messageId = id, fileId = 0, title = name, sizeBytes = 1, durationSec = 60, mimeType = "video/x-matroska",
            thumbnailFileId = 0, miniThumbnail = null, date = (id++).toInt(), fileName = name, caption = "",
        )
        val files = (1..6).map { video("Loki 2021 S01E0$it 1080p BluRay x265 10bit DDP5.1.mkv") } +
            (1..6).map { video("Loki 2023 S02E0$it 1080p BluRay x265 10bit DDP5.1.mkv") }
        return com.tmplayer.data.SeriesShelf.arrange(files)
            .filterIsInstance<com.tmplayer.data.ShelfEntry.Show>().single().series
    }

    @Test
    fun aSeriesTileFindsItsShowWhenTheNewestFileCarriesALaterSeasonsYear() = runBlocking {
        // TMDB files Loki under 2021, so a search filtered to 2023 comes back empty.
        http.on("first_air_date_year=2023") { """{"results":[]}""" }
        http.on("search/tv") { lokiSearch }
        val series = lokiSeries()
        assertEquals("Loki", series.title)
        // The tile and the series page ask with the newest file, the last of season two.
        val q = query(series.cover.fileName).showOnly()
        assertEquals(2023, q.year)
        val info = (metadata().lookup(q) as? MetaResult.Found)?.info ?: error("no match for ${q.title} ${q.year}")
        assertEquals("84958", info.id)
        assertEquals("The god of mischief steps out.", info.overview)
        assertEquals("https://image.tmdb.org/t/p/w342/loki.jpg", info.posterUrl)
    }

    @Test
    fun aSecondSeasonEpisodeFindsItsShowOnTvMazeToo() = runBlocking {
        http.on("search/shows") { """[{"show":{"id":44,"name":"Loki","premiered":"2021-06-09","summary":"<p>The god of mischief.</p>","image":{"medium":"https://static.tvmaze.com/l.jpg"}}}]""" }
        val info = (metadata(key = "").lookup(query(lokiSeries().cover.fileName).showOnly()) as? MetaResult.Found)?.info
        assertEquals("https://static.tvmaze.com/l.jpg", info?.posterUrl)
    }

    // ---- no match, safely ---------------------------------------------------------------------

    @Test
    fun aHomeVideoDoesNotTurnIntoSomebodysFilm() = runBlocking {
        // TMDB always finds something for common words; none of it is this video.
        http.on("search/movie") {
            """{"results":[{"id":1,"title":"The Coast","release_date":"1999-01-01","overview":"x","poster_path":"/c.jpg"},
            {"id":2,"title":"Walk the Line","release_date":"2005-01-01","overview":"y","poster_path":"/w.jpg"}]}"""
        }
        val online = metadata()
        val q = query("coast-walk-day-2-1080p.mp4")
        assertEquals(MetaResult.NoMatch, online.lookup(q))
        // Kept, so the next look costs nothing.
        assertEquals(MetaResult.NoMatch, online.lookup(q))
        assertEquals(1, http.count("search/movie"))
    }

    @Test
    fun matchingIsStrict() {
        assertTrue(MetaMatch.accepts("Big Buck Bunny", 2008, listOf("Big Buck Bunny"), 2008))
        assertTrue(MetaMatch.accepts("the office", null, listOf("The Office"), 2005))
        assertTrue("one year apart", MetaMatch.accepts("Night Train", 2019, listOf("Night Train"), 2020))
        assertFalse("years disagree", MetaMatch.accepts("Night Train", 2019, listOf("Night Train"), 1999))
        assertTrue("a later season's year", MetaMatch.accepts("Loki", 2023, listOf("Loki"), 2021, show = true))
        assertFalse("a show's year before its premiere", MetaMatch.accepts("Loki", 2018, listOf("Loki"), 2021, show = true))
        assertFalse("a film's later year", MetaMatch.accepts("Loki", 2023, listOf("Loki"), 2021))
        assertFalse("some words of a show, years apart", MetaMatch.accepts("Harbour Notes Revisited", 2025, listOf("Harbour Notes"), 2021, show = true))
        assertFalse("some words only, no year", MetaMatch.accepts("coast walk day", null, listOf("The Coast"), 1999))
        assertTrue("most words and the year", MetaMatch.accepts("Harbour Notes Revisited", 2021, listOf("Harbour Notes: Revisited"), 2021))
        assertTrue("accents", MetaMatch.accepts("Amelie", 2001, listOf("Amélie"), 2001))
        assertNull("nothing to ask", MetaQuery.of("1080p.mkv"))
    }

    @Test
    fun queriesAreReadFromTheName() {
        val film = query("Night.Train.2019.2160p.BluRay.DV.HDR10.mkv")
        assertEquals("Night Train", film.title)
        assertEquals(2019, film.year)
        assertEquals(MetaKind.Film, film.kind)
        val show = query("Harbour.Notes.S01E04.1080p.WEB-DL.mkv")
        assertEquals(MetaKind.Show, show.kind)
        assertEquals(1, show.season)
        assertEquals(4, show.episode)
        assertFalse(show.anime)
        assertEquals(MetaKind.Show, show.showOnly().kind)
        assertFalse(show.showOnly().wantsEpisode)
        val captioned = query("kitchen_journal_720p_part2.mp4", "Kitchen Journal Ep 2\nNew every Friday")
        assertEquals(MetaKind.Show, captioned.kind)
        assertEquals(10378, query("x {tmdb-10378}.mkv").tmdbId)
    }

    // ---- trouble ------------------------------------------------------------------------------

    @Test
    fun aRateLimitPausesTheProviderAndKeepsNothing() = runBlocking {
        http.on("search/movie", code = 429, headers = mapOf("Retry-After" to "5")) { "{}" }
        val online = metadata()
        val q = query("Big.Buck.Bunny.2008.mkv")
        assertEquals(MetaResult.Unavailable, online.lookup(q))
        assertEquals(1, http.count("search/movie"))
        // Within the five seconds TMDB is not asked again.
        assertEquals(MetaResult.Unavailable, online.lookup(q))
        assertEquals(1, http.count("search/movie"))
        // Afterwards it is, and the answer is kept.
        clock += 6_000
        http.rules.clear()
        http.on("search/movie") { bunnySearch }
        assertTrue(online.lookup(q) is MetaResult.Found)
        assertEquals(2, http.count("search/movie"))
    }

    @Test
    fun aRefusedKeyTurnsTmdbOffButShowsStillComeFromTvMaze() = runBlocking {
        http.on("themoviedb", code = 401) { """{"status_code":7,"status_message":"Invalid API key"}""" }
        http.on("search/shows") { """[{"show":{"id":9,"name":"Harbour Notes","premiered":"2021-01-01","summary":"By the sea."}}]""" }
        val online = metadata()
        assertEquals(MetaResult.Unavailable, online.lookup(query("Big.Buck.Bunny.2008.mkv")))
        assertEquals(TmdbState.AppKeyRefused, online.tmdbState())
        assertEquals(L_KEY_REFUSED, MetaWords.key(online.tmdbState()))
        // Films wait for a key; TMDB is not asked again for the next one.
        val before = http.count("themoviedb")
        assertEquals(MetaResult.Unavailable, online.lookup(query("Sintel.2010.mkv")))
        assertEquals(before, http.count("themoviedb"))
        // A show still finds its poster.
        assertEquals(MetaProvider.TvMaze, (online.lookup(query("Harbour.Notes.S01E01.mkv")) as MetaResult.Found).info.provider)
        // A key of the viewer's own gets a fresh chance.
        online.setOwnKey("mine")
        assertEquals(TmdbState.OwnKey, online.tmdbState())
        // The build's key is tried again after a day.
        online.setOwnKey("")
        assertEquals(TmdbState.AppKey, online.tmdbState())
    }

    @Test
    fun aDroppedConnectionIsTriedOnceMoreThenLeftUnkept() = runBlocking {
        var calls = 0
        val flaky = object : HttpTransport {
            override suspend fun send(request: HttpRequest): HttpResponse {
                calls++
                throw java.io.IOException("connection reset")
            }
        }
        val store = MetadataStore(File(dir, "flaky.properties")).apply { update { it.copy(enabled = true) } }
        val online = OnlineMetadata("k", store, MetadataCache(File(dir, "flaky"), now = { clock }), "t", flaky, { clock }, { clock += it }, { "en" })
        assertEquals(MetaResult.Unavailable, online.lookup(query("Big.Buck.Bunny.2008.mkv")))
        assertEquals(2, calls)
        assertEquals(0L, online.cacheBytes())
    }

    @Test
    fun switchedOffNothingIsAsked() = runBlocking {
        http.on("search/movie") { bunnySearch }
        val online = metadata(enabled = false)
        assertEquals(MetaResult.Off, online.lookup(query("Big.Buck.Bunny.2008.mkv")))
        assertEquals(MetaResult.Off, online.peek(query("Big.Buck.Bunny.2008.mkv")))
        assertNull(online.image("https://image.tmdb.org/t/p/w342/bbb.jpg"))
        assertTrue(http.requests.isEmpty())
    }

    // ---- the cache ------------------------------------------------------------------------------

    @Test
    fun aSecondLookupIsACacheHitEvenAfterARestart() = runBlocking {
        http.on("search/movie") { bunnySearch }
        val q = query("Big.Buck.Bunny.2008.mkv")
        assertTrue(metadata().lookup(q) is MetaResult.Found)
        val restarted = metadata()
        assertNull("memory starts empty", restarted.peek(q))
        assertTrue(restarted.lookup(q) is MetaResult.Found)
        assertTrue("then it is in memory", restarted.peek(q) is MetaResult.Found)
        assertEquals(1, http.count("search/movie"))
    }

    @Test
    fun episodesOfOneShowShareItsLookup() = runBlocking {
        http.on("search/tv") { harbourSearch }
        http.on("/episode/") { harbourEpisode }
        val online = metadata()
        for (n in 1..4) online.lookup(query("Harbour.Notes.S01E0$n.mkv"))
        assertEquals(1, http.count("search/tv"))
        assertEquals(4, http.count("/episode/"))
    }

    @Test
    fun entriesExpireAfterTheirTtl() = runBlocking {
        http.on("search/movie") { bunnySearch }
        val q = query("Big.Buck.Bunny.2008.mkv")
        metadata().lookup(q)
        clock += MetadataCache.FOUND_TTL_MS + 1
        metadata().lookup(q)
        assertEquals("asked again once stale", 2, http.count("search/movie"))

        http.rules.clear()
        http.on("search/movie") { """{"results":[]}""" }
        val miss = query("Nothing.Like.This.2001.mkv")
        metadata().lookup(miss)
        clock += MetadataCache.MISS_TTL_MS - 1
        metadata().lookup(miss)
        val asked = http.count("Nothing")
        clock += 2
        metadata().lookup(miss)
        assertTrue("a miss is asked again after a week", http.count("Nothing") > asked)
    }

    @Test
    fun noTtlMayPassSixMonths() {
        try {
            MetadataCache(dir, foundTtlMs = MetadataCache.MAX_TTL_MS + 1)
            fail("a TTL past six months was accepted")
        } catch (expected: IllegalArgumentException) {
        }
    }

    @Test
    fun purgeEmptiesTheDiskAndMemory() = runBlocking {
        http.on("search/movie") { bunnySearch }
        http.on("image.tmdb.org") { "jpeg bytes" }
        val online = metadata()
        val q = query("Big.Buck.Bunny.2008.mkv")
        val info = (online.lookup(q) as MetaResult.Found).info
        val poster = online.image(info.posterUrl!!)
        assertNotNull(poster)
        assertEquals("jpeg bytes", poster!!.readText())
        online.image(info.posterUrl!!)
        assertEquals("a poster is fetched once", 1, http.count("image.tmdb.org"))
        assertTrue(online.cacheBytes() > 0)
        online.purge()
        assertEquals(0L, online.cacheBytes())
        assertNull(online.peek(q))
        online.lookup(q)
        assertEquals(2, http.count("search/movie"))
    }

    @Test
    fun picturesComeOnlyFromTheProvidersOwnHosts() = runBlocking {
        http.on("evil.example") { "x" }
        val online = metadata()
        assertNull(online.image("https://evil.example/p.jpg"))
        assertNull(online.image("http://image.tmdb.org/t/p/w342/p.jpg"))
        assertTrue(http.requests.isEmpty())
    }

    // ---- language -------------------------------------------------------------------------------

    @Test
    fun anOverviewMissingInTheUiLanguageFallsBackToEnglish() = runBlocking {
        http.on("search/movie") {
            bunnySearch.replace("A giant rabbit has had enough.", "")
        }
        http.on("movie/10378?language=en-US") { """{"id":10378,"title":"Big Buck Bunny","overview":"In English."}""" }
        val info = (metadata(lang = "ml").lookup(query("Big.Buck.Bunny.2008.mkv")) as MetaResult.Found).info
        assertEquals("In English.", info.overview)
        assertEquals("en-US", info.language)
        assertTrue("asked in Malayalam first", http.requests.first().url.contains("language=ml"))
    }

    @Test
    fun anOverviewInTheUiLanguageIsKept() = runBlocking {
        http.on("search/movie") { bunnySearch.replace("A giant rabbit has had enough.", "Un conejo gigante.") }
        val info = (metadata(lang = "es").lookup(query("Big.Buck.Bunny.2008.mkv")) as MetaResult.Found).info
        assertEquals("Un conejo gigante.", info.overview)
        assertEquals("es", info.language)
        // The search, then the title in Spanish with its posters; no English call.
        assertEquals(2, http.requests.size)
        assertEquals(0, http.count("language=en-US"))
    }

    // ---- another language: the English search, and the poster ---------------------------------

    /** Amélie as TMDB answers in Arabic: no Arabic title, so the French original. */
    private val amelieSearchAr = """{"results":[{"id":433763,"title":"Amelie rennt","original_title":"Amelie rennt","original_language":"de",
        "release_date":"2017-09-21","overview":"","poster_path":"/rennt.jpg"},
        {"id":194,"title":"Le Fabuleux Destin d'Amélie Poulain","original_title":"Le Fabuleux Destin d'Amélie Poulain","original_language":"fr",
        "release_date":"2001-04-25","overview":"","poster_path":"/fr-top.jpg","backdrop_path":"/a-wide.jpg"}]}"""

    private val amelieSearchEn = """{"results":[{"id":194,"title":"Amélie","original_title":"Le Fabuleux Destin d'Amélie Poulain","original_language":"fr",
        "release_date":"2001-04-25","overview":"At a tiny Parisian café...","poster_path":"/en-top.jpg","backdrop_path":"/a-wide.jpg"}]}"""

    /** The film in Arabic with its posters: French, English, wordless, a badge and a banner. */
    private val amelieLocalizedAr = """{"id":194,"title":"Le Fabuleux Destin d'Amélie Poulain","original_title":"Le Fabuleux Destin d'Amélie Poulain",
        "original_language":"fr","release_date":"2001-04-25","overview":"","poster_path":"/fr-top.jpg","backdrop_path":"/a-wide.jpg",
        "images":{"posters":[
          {"file_path":"/fr-top.jpg","iso_639_1":"fr","aspect_ratio":0.667,"width":2000,"height":3000,"vote_average":8.36,"vote_count":6},
          {"file_path":"/badge.jpg","iso_639_1":null,"aspect_ratio":1.0,"width":1000,"height":1000,"vote_average":9.0,"vote_count":3},
          {"file_path":"/banner.jpg","iso_639_1":"en","aspect_ratio":1.778,"width":1920,"height":1080,"vote_average":9.5,"vote_count":2},
          {"file_path":"/en-top.jpg","iso_639_1":"en","aspect_ratio":0.667,"width":2000,"height":3000,"vote_average":6.72,"vote_count":9},
          {"file_path":"/none.jpg","iso_639_1":null,"aspect_ratio":0.667,"width":1280,"height":1920,"vote_average":3.33,"vote_count":1}
        ]}}"""

    @Test
    fun aTitleNotFoundInTheUiLanguageIsFoundInEnglishAndShownInIt() = runBlocking {
        http.on("include_adult=false&language=ar") { amelieSearchAr }
        http.on("search/movie") { amelieSearchEn }
        http.on("movie/194?language=ar") { amelieLocalizedAr }
        val info = (metadata(lang = "ar").lookup(query("Amelie.2001.1080p.BluRay.mkv")) as MetaResult.Found).info
        assertEquals("194", info.id)
        assertEquals("Le Fabuleux Destin d'Amélie Poulain", info.title)
        assertEquals("the overview the English search gave, with no third call", "At a tiny Parisian café...", info.overview)
        assertEquals("en-US", info.language)
        // No Arabic poster: the best English or wordless one, not the badge or the banner,
        // and not the French one TMDB itself would name.
        assertEquals("https://image.tmdb.org/t/p/w342/en-top.jpg", info.posterUrl)
        val localized = http.requests.single { "movie/194" in it.url }.url
        assertTrue(localized, "append_to_response=images" in localized && "include_image_language=ar,en,null,fr" in localized)
        assertEquals(0, http.count("movie/194?language=en-US"))
    }

    @Test
    fun aPosterInTheUiLanguageComesFirst() = runBlocking {
        http.on("search/movie") { amelieSearchEn }
        http.on("movie/194?language=ar") {
            amelieLocalizedAr.replace(""""file_path":"/none.jpg","iso_639_1":null""", """"file_path":"/ar.jpg","iso_639_1":"ar"""")
        }
        val info = (metadata(lang = "ar").lookup(query("Amelie.2001.mkv")) as MetaResult.Found).info
        assertEquals("https://image.tmdb.org/t/p/w342/ar.jpg", info.posterUrl)
    }

    @Test
    fun aFailedPosterCallKeepsTheSearchsAnswer() = runBlocking {
        http.on("include_adult=false&language=ar") { amelieSearchAr }
        http.on("search/movie") { amelieSearchEn }
        http.on("movie/194?language=ar", code = 500) { "{}" }
        val info = (metadata(lang = "ar").lookup(query("Amelie.2001.mkv")) as MetaResult.Found).info
        assertEquals("https://image.tmdb.org/t/p/w342/en-top.jpg", info.posterUrl)
        assertEquals("Amélie", info.title)
        assertEquals("en-US", info.language)
    }

    @Test
    fun englishAsksOnceWithNoPosterCall() = runBlocking {
        http.on("search/movie") { amelieSearchEn }
        val info = (metadata(lang = "en").lookup(query("Amelie.2001.mkv")) as MetaResult.Found).info
        assertEquals("https://image.tmdb.org/t/p/w342/en-top.jpg", info.posterUrl)
        assertEquals(1, http.requests.size)
    }

    @Test
    fun aMissKeptBeforeTheEnglishSearchIsAskedAgain() {
        val q = query("Amelie.2001.mkv")
        assertEquals("Film-v2|amelie|2001||||en-US", q.cacheKey("en-US"))
        assertEquals("Film-v2|amelie|2001||||ar+en", q.cacheKey("ar"))
    }

    @Test
    fun theFilesAudioLanguagesArePartOfTheKeyOnlyWhenThereAreSome() {
        val tamil = MetaQuery(title = "Idiot", year = 2022, languages = listOf("ta"))
        val hindi = tamil.copy(languages = listOf("hi"))
        val none = tamil.copy(languages = emptyList())
        assertEquals("Film-v2|idiot|2022||||en-US|ta", tamil.cacheKey("en-US"))
        assertEquals("Film-v2|idiot|2022||||ar+en|hi", hindi.cacheKey("ar"))
        assertEquals("Film-v2|idiot|2022||||en-US", none.cacheKey("en-US"))
        assertNotEquals(tamil.cacheKey("en-US"), hindi.cacheKey("en-US"))
    }

    @Test
    fun audioLanguagesInAnyOrderShareOneKey() {
        val a = MetaQuery(title = "Idiot", year = 2022, languages = listOf("ta", "hi"))
        val b = a.copy(languages = listOf("hi", "ta"))
        assertEquals("Film-v2|idiot|2022||||en-US|hi-ta", a.cacheKey("en-US"))
        assertEquals(a.cacheKey("en-US"), b.cacheKey("en-US"))
    }

    @Test
    fun anEpisodeMissingInTheUiLanguageFallsBackToEnglish() = runBlocking {
        http.on("search/tv") { harbourSearch }
        http.on("episode/1?language=pt-BR") { """{"name":"","overview":"","still_path":null}""" }
        http.on("episode/1?language=en-US") { harbourEpisode }
        val info = (metadata(lang = "pt-BR").lookup(query("Harbour.Notes.S01E01.mkv")) as MetaResult.Found).info
        assertEquals("The Storm", info.episode?.name)
        assertEquals("The storm reaches the harbour.", info.episode?.overview)
    }

    @Test
    fun pseudoLocalesAskInEnglish() {
        val online = metadata()
        assertEquals("en-US", online.tmdbLanguage("en-XA"))
        assertEquals("en-US", online.tmdbLanguage(""))
        assertEquals("ml", online.tmdbLanguage("ml"))
        assertEquals("pt-BR", online.tmdbLanguage("pt-BR"))
    }

    @Test
    fun answersAreKeptPerLanguage() = runBlocking {
        http.on("search/movie") { bunnySearch }
        metadata(lang = "en").lookup(query("Big.Buck.Bunny.2008.mkv"))
        metadata(lang = "es").lookup(query("Big.Buck.Bunny.2008.mkv"))
        assertEquals(2, http.count("search/movie"))
    }

    // ---- picking among results --------------------------------------------------------------

    @Test
    fun theExactTitleAndYearIsTakenOverTheFirstResult() = runBlocking {
        http.on("search/movie") {
            """{"results":[
            {"id":1,"title":"Clap Clap","original_title":"Clap Clap","release_date":"2022-01-01","original_language":"en"},
            {"id":2,"title":"Clap","original_title":"Clap","release_date":"2021-05-01","original_language":"en"},
            {"id":3,"title":"Clap","original_title":"Clap","release_date":"2022-03-11","original_language":"te"}]}"""
        }
        val info = (metadata().lookup(query("Clap.2022.1080p.10bit.AMZN.WEBRip.Tamil-Hindi.DDP2.0.x265.HEVC.ESub-iP0OL.mkv")) as MetaResult.Found).info
        assertEquals("3", info.id)
    }

    @Test
    fun ofTwoTitlesOfOneNameAndYearTheOneInTheFilesLanguageIsTaken() = runBlocking {
        http.on("search/movie") {
            """{"results":[
            {"id":10,"title":"Governor","original_title":"Governor","release_date":"2026-02-01","original_language":"en"},
            {"id":11,"title":"Governor","original_title":"Governor","release_date":"2026-06-01","original_language":"hi"}]}"""
        }
        val info = (metadata().lookup(query("Governor (2026) Hindi 1080p WEB-DL x264 AAC.mkv")) as MetaResult.Found).info
        assertEquals("11", info.id)
    }

    @Test
    fun aNameWithNoEpisodeCodeIsFoundAsAShowWhenNoFilmMatches() = runBlocking {
        http.on("search/movie") { """{"results":[]}""" }
        http.on("search/tv") {
            """{"results":[{"id":96648,"name":"Scam 1992","original_name":"Scam 1992","first_air_date":"2020-10-09","original_language":"hi"}]}"""
        }
        val info = (metadata().lookup(query("Scam 1992 (2020) Complete Hindi 720p WEB-DL.mkv")) as MetaResult.Found).info
        assertEquals(MetaKind.Show, info.kind)
        assertEquals("96648", info.id)
    }

    private companion object {
        val L_KEY_REFUSED: String get() = com.tmplayer.i18n.L.metadataKeyAppRefused
    }
}
