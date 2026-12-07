package com.tmplayer.online

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class PersistentOnlineCacheTest {

    @Test
    fun `stores metadata in durable root and lazily migrates legacy cache entries`() {
        val cacheRoot = Files.createTempDirectory("tm-meta-cache").toFile()
        val durableRoot = Files.createTempDirectory("tm-meta-durable").toFile()
        val answersRoot = File(durableRoot, "answers")
        val legacyCache = MetadataCache(dir = cacheRoot)

        val key = MetaQuery("Arrival", 2016).cacheKey("en")
        val info = MetaInfo(
            provider = MetaProvider.Tmdb,
            id = "329865",
            kind = MetaKind.Film,
            title = "Arrival",
            year = 2016,
            overview = "Linguist communicates with alien visitors.",
            posterUrl = "https://image.tmdb.org/t/p/w500/x2FJsf1ElAgr63Y3PNPtJrcmpoe.jpg",
        )
        legacyCache.putAnswer(key, MetaResult.Found(info))
        val extrasKey = "Tmdb|Film|329865|en|IN"
        legacyCache.putExtras(
            extrasKey,
            MetaExtras(
                genres = listOf("Drama", "Sci-Fi"),
                runtimeMin = 116,
                rating = 7.9,
                voteCount = 17_000,
                productionCountries = setOf("US"),
                originalLanguage = "en",
            ),
        )

        val upgraded = MetadataCache(
            dir = cacheRoot,
            answersDir = answersRoot,
            durableDir = durableRoot,
        )
        val migratedAnswer = upgraded.answer(key)
        assertTrue(migratedAnswer is MetaResult.Found)
        assertEquals("Arrival", (migratedAnswer as MetaResult.Found).info.title)

        val migratedExtras = upgraded.extras(extrasKey)
        assertNotNull(migratedExtras)
        assertEquals(listOf("Drama", "Sci-Fi"), migratedExtras?.genres)

        // Deleting volatile cacheDir must leave migrated durable answers and extras intact.
        cacheRoot.deleteRecursively()
        assertFalse(cacheRoot.exists())
        assertTrue(upgraded.answer(key) is MetaResult.Found)
        assertEquals(116, upgraded.extras(extrasKey)?.runtimeMin)
        assertEquals(1, upgraded.answers(10).size)
        assertEquals(1, upgraded.allExtras(10).size)
    }
}
