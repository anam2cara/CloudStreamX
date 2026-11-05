package com.lagradost.cloudstream3.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class PlaybackHealthStatsAggregationTest {

    private fun record(
        id: String,
        sourcePlugin: String? = "provider-plugin-a",
        providerName: String = "Provider A",
        serverName: String = "Server 1",
        extractorPlugin: String? = "extractor-plugin-a",
        extractorName: String? = "Extractor A",
        outcome: String = PlaybackHealthTracker.OUTCOME_STOPPED,
        startupTimeMs: Long? = 1_000L,
        bufferingCount: Int = 0,
        bufferingDurationMs: Long = 0L,
        finishedAtMs: Long? = 100L
    ) = PlaybackHealthRecord(
        id = id,
        startedAtMs = 1L,
        providerName = providerName,
        serverName = serverName,
        linkName = "Test link",
        quality = 1080,
        linkType = "M3U8",
        outcome = outcome,
        startupTimeMs = startupTimeMs,
        bufferingCount = bufferingCount,
        bufferingDurationMs = bufferingDurationMs,
        finishedAtMs = finishedAtMs,
        sourcePlugin = sourcePlugin,
        extractorName = extractorName,
        extractorPlugin = extractorPlugin
    )

    @Test
    fun `creates independent groups for all five identity scopes`() {
        val records = listOf(
            record(
                id = "1",
                sourcePlugin = "provider-a",
                extractorPlugin = "extractor-a",
                serverName = "Server 1"
            ),
            record(
                id = "2",
                sourcePlugin = "provider-a",
                extractorPlugin = "extractor-a",
                serverName = "Server 2"
            ),
            record(
                id = "3",
                sourcePlugin = "provider-b",
                extractorPlugin = "extractor-b",
                serverName = "Server 1"
            ),
            record(
                id = "legacy",
                sourcePlugin = null,
                providerName = "Legacy Provider",
                extractorPlugin = null,
                extractorName = null,
                serverName = "Direct link"
            )
        )

        val stats = aggregatePlaybackSourceStats(records)

        assertEquals(12, stats.size)
        assertEquals(2, stats.count {
            it.scope == PlaybackStatsScope.PROVIDER_PLUGIN
        })
        assertEquals(3, stats.count {
            it.scope == PlaybackStatsScope.PROVIDER
        })
        assertEquals(2, stats.count {
            it.scope == PlaybackStatsScope.EXTRACTOR_PLUGIN
        })
        assertEquals(2, stats.count {
            it.scope == PlaybackStatsScope.EXTRACTOR
        })
        assertEquals(3, stats.count {
            it.scope == PlaybackStatsScope.SERVER
        })

        val providerA = stats.single {
            it.scope == PlaybackStatsScope.PROVIDER &&
                it.sourcePlugin == "provider-a" &&
                it.providerName == "Provider A"
        }
        assertEquals(2, providerA.attempts)

        val extractorA = stats.single {
            it.scope == PlaybackStatsScope.EXTRACTOR &&
                it.extractorPlugin == "extractor-a" &&
                it.extractorName == "Extractor A"
        }
        assertEquals(2, extractorA.attempts)

        val server1 = stats.single {
            it.scope == PlaybackStatsScope.SERVER &&
                it.extractorPlugin == "extractor-a" &&
                it.extractorName == "Extractor A" &&
                it.serverName == "Server 1"
        }
        assertEquals(1, server1.attempts)

        val legacyProvider = stats.single {
            it.scope == PlaybackStatsScope.PROVIDER &&
                it.sourcePlugin == null &&
                it.providerName == "Legacy Provider"
        }
        assertEquals(1, legacyProvider.attempts)
    }

    @Test
    fun `neutral termination is excluded from startup denominator`() {
        val records = listOf(
            record(
                id = "stopped-after-first-frame",
                outcome = PlaybackHealthTracker.OUTCOME_STOPPED,
                startupTimeMs = 1_000L,
                bufferingCount = 1,
                bufferingDurationMs = 500L
            ),
            record(
                id = "failed-before-first-frame",
                outcome = PlaybackHealthTracker.OUTCOME_FAILED_BEFORE_FIRST_FRAME,
                startupTimeMs = null,
                bufferingCount = 1,
                bufferingDurationMs = 200L
            ),
            record(
                id = "failed-after-first-frame",
                outcome = PlaybackHealthTracker.OUTCOME_FAILED_AFTER_START,
                startupTimeMs = 2_000L,
                bufferingCount = 2,
                bufferingDurationMs = 800L
            ),
            record(
                id = "interrupted-before-first-frame",
                outcome = PlaybackHealthTracker.OUTCOME_INTERRUPTED,
                startupTimeMs = null,
                bufferingCount = 1,
                bufferingDurationMs = 300L
            ),
            record(
                id = "still-active",
                outcome = PlaybackHealthTracker.OUTCOME_IN_PROGRESS,
                startupTimeMs = null,
                bufferingCount = 99,
                bufferingDurationMs = 9_000L,
                finishedAtMs = null
            )
        )

        val stats = aggregatePlaybackSourceStats(records).single {
            it.scope == PlaybackStatsScope.SERVER
        }

        assertEquals(4, stats.attempts)
        assertEquals(3, stats.evaluatedStartupAttempts)
        assertEquals(2, stats.firstFrameCount)
        assertEquals(1, stats.failedBeforeFirstFrameCount)
        assertEquals(1, stats.failedAfterFirstFrameCount)
        assertEquals(2, stats.neutralTerminationCount)
        assertEquals(1_500L, stats.averageStartupTimeMs ?: -1L)
        assertEquals(1_800L, stats.totalBufferingMs)
        assertEquals(5, stats.totalBufferingEvents)
    }
    @Test
    fun `negative startup duration is not counted as first frame`() {
        val stats = aggregatePlaybackSourceStats(
            listOf(
                record(
                    id = "negative-startup",
                    outcome = PlaybackHealthTracker.OUTCOME_STOPPED,
                    startupTimeMs = -1L
                )
            )
        ).single {
            it.scope == PlaybackStatsScope.SERVER
        }

        assertEquals(1, stats.attempts)
        assertEquals(0, stats.firstFrameCount)
        assertEquals(0, stats.evaluatedStartupAttempts)
        assertEquals(null, stats.averageStartupTimeMs)
    }
}