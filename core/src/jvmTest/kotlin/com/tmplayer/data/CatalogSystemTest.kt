package com.tmplayer.data

import com.tmplayer.torbox.TorBoxSource
import java.time.LocalDate
import kotlin.test.*
import kotlinx.coroutines.test.runTest

class CatalogSystemTest {
    private val today = LocalDate.parse("2026-12-05")
    private val film = CatalogTitle("-100:12", CatalogType.Movies, "Example", year = 2025)

    @Test
    fun allAutomaticDefinitionsHaveUniqueStableIds() {
        assertEquals(12, Catalogs.automatic.count { it.group == CatalogGroup.Language })
        assertEquals(2, Catalogs.automatic.count { it.group == CatalogGroup.Smart })
        assertEquals(11, Catalogs.automatic.count { it.group == CatalogGroup.OTT })
        assertEquals(Catalogs.all.size, Catalogs.all.map { it.id }.toSet().size)
    }

    @Test
    fun ottProviderShelvesAreEnabledByDefault() {
        val ottIds = Catalogs.automatic.filter { it.group == CatalogGroup.OTT }.map { it.id }.toSet()
        assertEquals(11, ottIds.size)
        assertTrue(Catalogs.defaultEnabled.containsAll(ottIds))
        assertEquals("IN", CatalogPreferences().region)
    }

    @Test
    fun classificationUsesLanguageCountryAndAnimeMetadata() {
        fun tags(title: CatalogTitle) = CatalogClassification.memberships(title, 7.0, today)
        assertEquals(setOf("bollywood"), tags(film.copy(language = "hi", countries = setOf("IN"))))
        assertEquals(setOf("hollywood"), tags(film.copy(language = "en", countries = setOf("US"))))
        assertTrue(tags(film.copy(language = "en", countries = setOf("GB"))).isEmpty())
        assertEquals(setOf("telugu", "south-indian"), tags(film.copy(language = "te")))
        assertEquals(setOf("tamil", "south-indian"), tags(film.copy(language = "ta")))
        assertEquals(setOf("malayalam", "south-indian"), tags(film.copy(language = "ml")))
        assertEquals(setOf("kannada", "south-indian"), tags(film.copy(language = "kn")))
        assertEquals(setOf("bengali"), tags(film.copy(language = "bn")))
        assertEquals(setOf("japanese", "anime"), tags(film.copy(language = "ja", countries = setOf("JP"), genres = setOf("Animation"))))
        assertEquals(setOf("anime"), tags(film.copy(anime = true)))
        assertEquals(setOf("korean", "k-drama"), tags(film.copy(type = CatalogType.Series, language = "ko", countries = setOf("KR"), genres = setOf("Drama"))))
        assertEquals(setOf("japanese"), tags(film.copy(language = "ja", genres = setOf("Animation"))))
        assertTrue(tags(film.copy(title = "Netflix Hindi Anime 2025")).isEmpty())
    }

    @Test
    fun providerAliasesUseExactNormalizedNames() {
        val names = setOf(" Amazon  Prime Video ", "JioHotstar", "Disney+ Hotstar", "HBO Max", "Apple TV+", "JioCinema", "Sony LIV")
        val title = film.copy(providers = names + setOf("Netflix Studios", "Amazon Video", "HBO Max Amazon Channel"))
        assertEquals(setOf("prime-video", "hotstar", "hbo", "apple-tv", "jiocinema", "sonyliv"),
            CatalogClassification.memberships(title, 7.0, today))
        assertNull(CatalogClassification.provider("Hulu Production"))
    }

    @Test
    fun dateRatingOrderingMediaTypeAndDeduplication() {
        val first = film.copy(rating = 8.0, votes = 50, releases = setOf("2026-10-02"), workKey = "Tmdb|Film|1")
        val duplicate = first.copy(sourceKey = "-100:99", votes = 25)
        val second = film.copy(sourceKey = "-100:13", workKey = "-100:13", title = "Later", rating = 6.9, releases = setOf("2026-12-01"))
        val series = film.copy(sourceKey = "-100:14", workKey = "-100:14", type = CatalogType.Series, rating = 9.0,
            releases = setOf("2026-01-04", "2026-12-05", "2027-01-04", "2026-02-30"))
        val future = film.copy(sourceKey = "-100:15", workKey = "-100:15", releases = setOf("2027-01-01", "2025"))
        val browse = CatalogBrowse("owner", CatalogPreferences(), emptyList(), listOf(first, duplicate, second, series, future), today)
        assertEquals(listOf(first), browse.query("top-rated", CatalogType.Movies))
        assertEquals(listOf(series), browse.query("top-rated", CatalogType.Series))
        assertEquals(listOf(series, second, first), browse.query("latest-releases", CatalogType.Both))
        assertEquals(listOf(second), browse.query("latest-releases", CatalogType.Movies, "later"))
        assertEquals(today, series.release(today))
    }

    @Test
    fun membershipsAndExclusivityFollowTheProfile() {
        val title = film.copy(workKey = "Tmdb|Film|42", providers = setOf("Netflix"))
        val custom = CatalogCustom("curated", "owner", "Curated", members = setOf(title.sourceKey),
            sharedWorks = setOf(title.workKey), exclusiveFrom = setOf("netflix"), searchable = false)
        fun browse(profile: String, catalog: CatalogCustom) =
            CatalogBrowse(profile, CatalogPreferences(), listOf(catalog), listOf(title), today)
        assertEquals(listOf(title), browse("owner", custom).query("curated", CatalogType.Movies))
        assertEquals(0, browse("owner", custom).query("netflix", CatalogType.Movies).size)
        assertEquals(listOf(title), browse("owner", custom.copy(exclusiveFrom = emptySet())).query("netflix", CatalogType.Movies))
        assertEquals(0, browse("other", custom).query("curated", CatalogType.Movies).size)
        assertEquals(listOf(title), browse("other", custom).query("netflix", CatalogType.Movies))
        val selected = custom.copy(visibility = CatalogVisibility.SelectedProfiles, allowedProfiles = setOf("guest"))
        assertEquals(listOf(title), browse("guest", selected).query("curated", CatalogType.Movies))
        assertEquals(0, browse("guest", selected).query("curated", CatalogType.Series).size)
        assertEquals(0, browse("", selected.copy(visibility = CatalogVisibility.Public)).query("curated", CatalogType.Movies).size)
        assertFalse(custom.contains("other", title))
        assertFalse(browse("owner", custom).allowedInSearch(title))
        assertTrue(browse("other", custom).allowedInSearch(title))
        assertTrue(browse("owner", custom.copy(searchable = true)).allowedInSearch(title))
    }

    @Test
    fun catalogOrderingAndVisibilityPersistIndependentlyByMediaType() {
        val ids = Catalogs.all.map { it.id }
        val key = CatalogPreferences.entry("netflix", CatalogType.Movies)
        val prefs = CatalogPreferences(enabled = setOf("netflix", "latest-releases"), hidden = setOf(key), order = listOf(key, key, "garbage"))
        val moved = prefs.move(ids, CatalogType.Series, "netflix/Series", 0)
        val reopened = catalogDecode(catalogJson.encodeToString(moved), CatalogPreferences())
        val browse = CatalogBrowse("owner", reopened, emptyList(), emptyList(), today)
        assertEquals(listOf("latest-releases"), browse.ordered(CatalogType.Movies).map { it.id })
        assertEquals(listOf("netflix", "latest-releases"), browse.ordered(CatalogType.Series).map { it.id })
        assertEquals(ids.size, browse.ordered(CatalogType.Movies, includeHidden = true).map { it.id }.distinct().size)
        assertEquals(moved, moved.move(ids, CatalogType.Series, "no-such-id", 2))
        assertEquals(CatalogPreferences(), catalogDecode(null, CatalogPreferences()))
    }

    @Test
    fun incrementalFullOfflineAndRegionChangesUseStableProviderIdentities() = runTest {
        val telegram = MediaItem(-100, 12, 72, "Example", 10L, 500, "video/mp4", 0, null, 10, "Example.2025.mkv")
        val torBox = telegram.copy(identity = MediaIdentity.TorBox(TorBoxSource.Usenet, 12, 72))
        assertIs<MediaIdentity.Telegram>(MediaIdentity.parse(catalogSource(telegram)))
        assertIs<MediaIdentity.TorBox>(MediaIdentity.parse(catalogSource(torBox)))
        assertNotEquals(catalogSource(telegram), catalogSource(torBox))

        var calls = 0
        var offline = false
        var refreshCalls = 0
        val syncer = CatalogSynchronizer(
            resolve = { _, local, region, refresh ->
                calls++
                if (refresh) refreshCalls++
                if (offline) null else local.copy(
                    providers = if (region == "IN") setOf("Hotstar") else emptySet(),
                    language = "te",
                )
            },
            clock = { 1_000_000 },
        )
        val prefs = CatalogPreferences()
        val inventory = listOf(telegram, telegram.copy(fileId = 73), torBox)
        val first = syncer.sync(inventory, CatalogIndex(), prefs, false)
        assertEquals(2, first.report.processed)
        assertEquals(2, first.counts["hotstar/Movies"])
        val second = syncer.sync(inventory, first, prefs, false)
        assertEquals(2, calls)
        assertEquals(0, second.report.updated)
        val rebuilt = syncer.sync(inventory, second, prefs, true)
        assertEquals(2, refreshCalls)
        offline = true
        val cached = syncer.sync(inventory, rebuilt, prefs, true)
        assertEquals(2, cached.report.errors)
        assertEquals(2, cached.counts["hotstar/Movies"])
        val changed = syncer.sync(listOf(telegram), cached, prefs.copy(region = "US"), true)
        assertEquals(1, changed.titles.size)
        assertNull(changed.counts["hotstar/Movies"])
        assertEquals(1, changed.counts["telugu/Movies"])
    }

    @Test
    fun adoptedProfileReusedForAnotherTelegramAccountHasADifferentPrincipal() {
        val alice = Profile("home", null, telegramId = 100)
        val bob = alice.copy(telegramId = 200)
        val custom = CatalogCustom("private", alice.catalogPrincipal(), "Private", members = setOf(film.sourceKey), searchable = false)
        assertNotEquals(alice.catalogPrincipal(), bob.catalogPrincipal())
        assertFalse(custom.visibleTo(bob.catalogPrincipal()))
        assertFalse(custom.contains(bob.catalogPrincipal(), film))
        assertEquals("", alice.copy(telegramId = 0).catalogPrincipal())
    }
}
