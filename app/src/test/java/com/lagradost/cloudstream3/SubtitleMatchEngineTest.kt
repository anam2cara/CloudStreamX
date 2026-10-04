package com.lagradost.cloudstream3

import com.lagradost.cloudstream3.subtitles.AbstractSubtitleEntities.SubtitleEntity
import com.lagradost.cloudstream3.subtitles.AbstractSubtitleEntities.SubtitleSearch
import com.lagradost.cloudstream3.subtitles.SubtitleMatchEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleMatchEngineTest {
    private fun subtitle(name: String, lang: String = "en", season: Int? = null, episode: Int? = null, year: Int? = null) = SubtitleEntity(
        idPrefix = "test", name = name, lang = lang, data = name, source = "Test",
        epNumber = episode, seasonNumber = season, year = year, type = com.lagradost.cloudstream3.TvType.Movie
    )

    @Test
    fun exactEpisodeOutranksNearbyEpisode() {
        val query = SubtitleSearch(query = "The Bear", lang = "en", seasonNumber = 2, epNumber = 3, year = 2023)
        val result = SubtitleMatchEngine.rank(query, listOf(
            subtitle("The Bear S02E04 1080p WEB-DL", season = 2, episode = 4, year = 2023),
            subtitle("The Bear S02E03 1080p WEB-DL", season = 2, episode = 3, year = 2023)
        ))
        assertEquals(1, result.size)
        assertTrue(result.first().name.contains("E03"))
    }

    @Test
    fun conflictingSeasonIsExcluded() {
        val query = SubtitleSearch(query = "Breaking Bad", lang = "en", seasonNumber = 5, epNumber = 1)
        val result = SubtitleMatchEngine.rank(query, listOf(
            subtitle("Breaking Bad S04E01", season = 4, episode = 1),
            subtitle("Breaking Bad S05E01", season = 5, episode = 1)
        ))
        assertEquals(1, result.size)
        assertTrue(result.single().name.contains("S05E01"))
    }

    @Test
    fun sameLanguageVariantOutranksOtherLanguage() {
        val query = SubtitleSearch(query = "Dune", lang = "id")
        val result = SubtitleMatchEngine.rank(query, listOf(
            subtitle("Dune", lang = "en"),
            subtitle("Dune", lang = "id")
        ))
        assertEquals("id", result.first().lang)
    }

    @Test
    fun episodeIsInferredFromSubtitleNameWhenMetadataIsMissing() {
        val query = SubtitleSearch(query = "The Bear", lang = "en", seasonNumber = 2, epNumber = 3)
        val result = SubtitleMatchEngine.rank(query, listOf(
            subtitle("The Bear S02E04 1080p"),
            subtitle("The Bear S02E03 1080p")
        ))
        assertEquals(1, result.size)
        assertTrue(result.first().name.contains("E03"))
    }

}
