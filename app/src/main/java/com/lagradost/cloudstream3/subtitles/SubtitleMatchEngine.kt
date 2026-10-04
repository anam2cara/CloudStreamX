package com.lagradost.cloudstream3.subtitles

import com.lagradost.cloudstream3.subtitles.AbstractSubtitleEntities.SubtitleEntity
import com.lagradost.cloudstream3.subtitles.AbstractSubtitleEntities.SubtitleSearch
import com.lagradost.cloudstream3.utils.Levenshtein
import com.lagradost.cloudstream3.utils.SubtitleHelper

/**
 * Deterministic subtitle-result ranking.
 *
 * The engine deliberately prefers metadata that identifies the exact episode over
 * fuzzy title similarity. Conflicting season/episode metadata is rejected.
 */
object SubtitleMatchEngine {
    private val noiseTokenRegex = Regex(
        """(?i)\b(?:\d{3,4}p|\d{4}p|4k|2160p|1440p|1080p|720p|480p|\d{3}p|x264|x265|h264|h265|hevc|av1|aac|ddp?|dd\+|dts|truehd|atmos|web[- .]?dl|web[- .]?rip|webrip|bluray|brrip|dvdrip|hdtv|remux|proper|repack|extended|uncut|limited|complete|multi|dubbed|subbed)\b"""
    )

    private val seasonEpisodeRegexes = listOf(
        Regex("""(?i)\bs(\d{1,2})\s*e(\d{1,3})\b"""),
        Regex("""(?i)\b(\d{1,2})x(\d{1,3})\b""")
    )

    private val releaseTokens = listOf(
        "web-dl",
        "webdl",
        "webrip",
        "web-rip",
        "bluray",
        "brrip",
        "dvdrip",
        "hdtv",
        "remux"
    )

    data class ScoredSubtitle(
        val subtitle: SubtitleEntity,
        val score: Int,
        val originalIndex: Int
    )

    fun rank(
        query: SubtitleSearch,
        candidates: List<SubtitleEntity>
    ): List<SubtitleEntity> {
        if (candidates.isEmpty()) return emptyList()

        val scored = candidates.mapIndexedNotNull { index, subtitle ->
            val score = score(query, subtitle) ?: return@mapIndexedNotNull null
            ScoredSubtitle(subtitle, score, index)
        }

        val deduped = LinkedHashMap<String, ScoredSubtitle>()
        for (item in scored) {
            val key = dedupeKey(item.subtitle)
            val old = deduped[key]
            if (old == null || item.score > old.score) {
                deduped[key] = item
            }
        }

        return deduped.values
            .sortedWith(
                compareByDescending<ScoredSubtitle> { it.score }
                    .thenBy { it.originalIndex }
            )
            .map { it.subtitle }
    }

    private fun score(
        query: SubtitleSearch,
        subtitle: SubtitleEntity
    ): Int? {
        val queryEpisode = extractSeasonEpisode(query.query)
        val resultEpisode = extractSeasonEpisode(subtitle.name)

        val querySeason = query.seasonNumber ?: queryEpisode?.first
        val queryEp = query.epNumber ?: queryEpisode?.second
        val resultSeason = subtitle.seasonNumber ?: resultEpisode?.first
        val resultEp = subtitle.epNumber ?: resultEpisode?.second

        if (hasConflict(querySeason, resultSeason)) return null
        if (hasConflict(queryEp, resultEp)) return null

        val queryTitle = normalizedTitle(query.query)
        val resultTitle = normalizedTitle(subtitle.name)

        var score = 0

        if (queryTitle.isNotBlank() && resultTitle.isNotBlank()) {
            val titleRatio = Levenshtein.partialRatio(
                queryTitle,
                resultTitle
            )
            score += when {
                queryTitle == resultTitle -> 42
                resultTitle.contains(queryTitle) || queryTitle.contains(resultTitle) -> 34
                titleRatio >= 90 -> 30
                titleRatio >= 80 -> 22
                titleRatio >= 70 -> 14
                else -> 0
            }

            val queryTokens = queryTitle.split(' ').filter { it.length > 1 }.toSet()
            val resultTokens = resultTitle.split(' ').filter { it.length > 1 }.toSet()
            if (queryTokens.isNotEmpty()) {
                score += ((queryTokens.intersect(resultTokens).size * 12) / queryTokens.size)
            }
        }

        val requestedLang = normalizedLanguage(query.lang)
        val resultLang = normalizedLanguage(subtitle.lang)
        if (requestedLang != null && resultLang != null) {
            score += when {
                requestedLang == resultLang -> 35
                requestedLang.substringBefore('-') == resultLang.substringBefore('-') -> 25
                else -> 0
            }
        }

        querySeason?.takeIf { it > 0 }?.let { season ->
            score += if (resultSeason == season) 26 else 0
        }

        queryEp?.takeIf { it > 0 }?.let { episode ->
            score += if (resultEp == episode) 26 else 0
        }

        query.year?.takeIf { it > 0 }?.let { year ->
            score += when {
                subtitle.year == year -> 10
                subtitle.year == null -> 0
                else -> -6
            }
        }

        val requestedRelease = releaseFingerprint(query.query)
        val resultRelease = releaseFingerprint(subtitle.name)
        if (requestedRelease.isNotEmpty() && resultRelease.isNotEmpty()) {
            score += if (requestedRelease.any { it in resultRelease }) 8 else 0
        }

        if (subtitle.isHearingImpaired) {
            // Keep HI entries viable, but do not outrank a clearly better
            // episode/language/release match unless the caller asks for them.
            score -= 1
        }

        return score
    }

    private fun extractSeasonEpisode(input: String?): Pair<Int?, Int?>? {
        if (input.isNullOrBlank()) return null

        for (regex in seasonEpisodeRegexes) {
            val match = regex.find(input) ?: continue
            val season = match.groupValues.getOrNull(1)?.toIntOrNull()
            val episode = match.groupValues.getOrNull(2)?.toIntOrNull()
            if (season != null && episode != null) return season to episode
        }
        return null
    }

    private fun hasConflict(requested: Int?, actual: Int?): Boolean {
        return requested != null &&
            requested > 0 &&
            actual != null &&
            actual > 0 &&
            requested != actual
    }

    private fun normalizedLanguage(input: String?): String? {
        if (input.isNullOrBlank()) return null
        return SubtitleHelper.fromCodeToLangTagIETF(input)
            ?: SubtitleHelper.fromLanguageToTagIETF(input, halfMatch = true)
            ?: input.trim().lowercase()
    }

    fun normalizedTitle(input: String?): String {
        if (input.isNullOrBlank()) return ""

        val withEpisodeNoise = seasonEpisodeRegexes.fold(input) { value, regex ->
            regex.replace(value, " ")
        }

        val cleaned = noiseTokenRegex.replace(withEpisodeNoise, " ")
            .replace(Regex("""[\[\]{}()_]+"""), " ")
            .replace(Regex("""[-]+"""), " ")
            .replace(Regex("""[^\p{L}\p{N}]+"""), " ")
            .trim()
            .lowercase()

        return cleaned
            .split(Regex("""\s+"""))
            .filter { it.isNotBlank() && !it.matches(Regex("""\d+""")) }
            .joinToString(" ")
    }

    fun releaseFingerprint(input: String?): Set<String> {
        if (input.isNullOrBlank()) return emptySet()
        val lowered = input.lowercase().replace('_', '.')
        return releaseTokens.filter { token ->
            lowered.contains(token.replace('-', '.')) ||
                lowered.contains(token)
        }.toSet()
    }

    private fun dedupeKey(subtitle: SubtitleEntity): String {
        return listOf(
            subtitle.idPrefix.lowercase(),
            normalizedTitle(subtitle.name),
            normalizedLanguage(subtitle.lang).orEmpty(),
            subtitle.seasonNumber ?: 0,
            subtitle.epNumber ?: 0,
            subtitle.year ?: 0,
            releaseFingerprint(subtitle.name).sorted().joinToString(",")
        ).joinToString("|")
    }
}
