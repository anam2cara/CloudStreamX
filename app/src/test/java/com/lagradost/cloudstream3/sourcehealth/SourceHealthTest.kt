package com.lagradost.cloudstream3.sourcehealth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceHealthTest {
    private val defaultConfig = SourceHealthConfig.Default

    @Test
    fun emptyStatisticsHaveNoScoreOrConfidence() {
        assertNull(SourceHealthScorer.evaluate(SourceHealthStats.Empty))
    }

    @Test
    fun scoreUsesDocumentedReliabilityAndLatencyWeights() {
        val ledger = SourceHealthLedger()
        val source = SourceIdentity("plugin-a", "provider-a", "cdn-a")
        repeat(8) {
            ledger.record(source, PlaybackObservation(PlaybackOutcome.SUCCESS, 1_000L))
        }
        ledger.record(source, PlaybackObservation(PlaybackOutcome.FAILURE, 1_000L))
        ledger.record(source, PlaybackObservation(PlaybackOutcome.TIMEOUT, 1_000L))

        val summary = SourceHealthScorer.evaluate(
            ledger.serverStats(source),
            defaultConfig,
        )

        assertNotNull(summary)
        val expectedLatencyScore = 100.0 * kotlin.math.exp(-1_000.0 / 5_000.0)
        val expectedScore = 0.85 * 80.0 + 0.15 * expectedLatencyScore
        assertEquals(expectedScore, summary!!.score, 0.000001)
        assertEquals(0.8, summary.successRate, 0.000001)
        assertEquals(expectedLatencyScore, summary.latencyScore, 0.000001)
    }

    @Test
    fun longerSuccessfulLatencyLowersScoreWithoutChangingReliability() {
        val fastStats = SourceHealthStats(
            attempts = 10,
            successes = 10,
            successfulLatencySamples = 10,
            averageSuccessLatencyMs = 500.0,
        )
        val slowStats = fastStats.copy(averageSuccessLatencyMs = 4_000.0)

        val fast = SourceHealthScorer.evaluate(fastStats)!!
        val slow = SourceHealthScorer.evaluate(slowStats)!!

        assertEquals(fast.successRate, slow.successRate, 0.0)
        assertTrue(fast.score > slow.score)
    }

    @Test
    fun timeoutIsCountedAsFailedAttemptButKeptAsSeparateCounter() {
        val ledger = SourceHealthLedger()
        val source = SourceIdentity("plugin-a", "provider-a", "cdn-a")
        ledger.record(source, PlaybackObservation(PlaybackOutcome.SUCCESS, 700L))
        ledger.record(source, PlaybackObservation(PlaybackOutcome.TIMEOUT, 3_000L))

        val stats = ledger.serverStats(source)
        assertEquals(2L, stats.attempts)
        assertEquals(1L, stats.successes)
        assertEquals(0L, stats.failures)
        assertEquals(1L, stats.timeouts)
        assertEquals(0.5, SourceHealthScorer.evaluate(stats)!!.successRate, 0.0)
    }

    @Test
    fun confidenceIsBasedOnWilsonIntervalPrecisionAndGatesSmallSamples() {
        val ledger = SourceHealthLedger()
        val source = SourceIdentity("plugin-a", "provider-a", "cdn-a")
        ledger.record(source, PlaybackObservation(PlaybackOutcome.SUCCESS, 500L))

        val oneSample = SourceHealthScorer.evaluate(ledger.serverStats(source))!!
        assertFalse(oneSample.isRecommendationEligible)

        repeat(19) {
            ledger.record(source, PlaybackObservation(PlaybackOutcome.SUCCESS, 500L))
        }
        val twentySamples = SourceHealthScorer.evaluate(ledger.serverStats(source))!!

        assertTrue(twentySamples.confidencePercent > oneSample.confidencePercent)
        assertTrue(twentySamples.confidencePercent >= defaultConfig.minimumConfidencePercent)
        assertTrue(twentySamples.isRecommendationEligible)
        assertTrue(twentySamples.successRateInterval.lower95 <= 1.0)
        assertEquals(1.0, twentySamples.successRateInterval.upper95, 0.000001)
    }

    @Test
    fun cancellationIsTrackedButDoesNotChangeAttemptScoreOrConfidence() {
        val ledger = SourceHealthLedger()
        val source = SourceIdentity("plugin-a", "provider-a", "cdn-a")
        ledger.record(source, PlaybackObservation(PlaybackOutcome.SUCCESS, 500L))
        val before = ledger.serverStats(source)
        val beforeSummary = SourceHealthScorer.evaluate(before)!!

        ledger.record(source, PlaybackObservation(PlaybackOutcome.CANCELLED, 250L))

        val after = ledger.serverStats(source)
        val afterSummary = SourceHealthScorer.evaluate(after)!!
        assertEquals(1L, after.attempts)
        assertEquals(1L, after.cancellations)
        assertEquals(beforeSummary.score, afterSummary.score, 0.0)
        assertEquals(beforeSummary.confidencePercent, afterSummary.confidencePercent, 0.0)
    }

    @Test
    fun pluginProviderAndServerBucketsRemainSeparated() {
        val ledger = SourceHealthLedger()
        val serverA = SourceIdentity("plugin-a", "provider-a", "cdn-a")
        val serverB = SourceIdentity("plugin-a", "provider-a", "cdn-b")
        val otherProvider = SourceIdentity("plugin-a", "provider-b", "cdn-a")
        val otherPlugin = SourceIdentity("plugin-b", "provider-a", "cdn-a")

        ledger.record(serverA, PlaybackObservation(PlaybackOutcome.FAILURE, 200L))
        ledger.record(serverB, PlaybackObservation(PlaybackOutcome.SUCCESS, 400L))
        ledger.record(otherProvider, PlaybackObservation(PlaybackOutcome.TIMEOUT, 2_000L))
        ledger.record(otherPlugin, PlaybackObservation(PlaybackOutcome.SUCCESS, 300L))

        assertEquals(3L, ledger.pluginStats("plugin-a").attempts)
        assertEquals(1L, ledger.pluginStats("plugin-b").attempts)

        assertEquals(2L, ledger.providerStats("plugin-a", "provider-a").attempts)
        assertEquals(1L, ledger.providerStats("plugin-a", "provider-b").attempts)
        assertEquals(1L, ledger.providerStats("plugin-b", "provider-a").attempts)

        assertEquals(1L, ledger.serverStats(serverA).failures)
        assertEquals(1L, ledger.serverStats(serverB).successes)
        assertEquals(1L, ledger.serverStats(otherProvider).timeouts)
        assertEquals(1L, ledger.serverStats(otherPlugin).successes)
    }

    @Test
    fun sameProviderNameInDifferentPluginsDoesNotShareStatistics() {
        val ledger = SourceHealthLedger()
        val pluginA = SourceIdentity("plugin-a", "shared-provider", "cdn")
        val pluginB = SourceIdentity("plugin-b", "shared-provider", "cdn")

        ledger.record(pluginA, PlaybackObservation(PlaybackOutcome.FAILURE, 100L))

        assertEquals(1L, ledger.providerStats("plugin-a", "shared-provider").failures)
        assertEquals(0L, ledger.providerStats("plugin-b", "shared-provider").attempts)
        assertEquals(0L, ledger.serverStats(pluginB).attempts)
    }

    @Test
    fun sameServerNameUnderDifferentProvidersDoesNotShareStatistics() {
        val ledger = SourceHealthLedger()
        val providerA = SourceIdentity("plugin-a", "provider-a", "shared-cdn")
        val providerB = SourceIdentity("plugin-a", "provider-b", "shared-cdn")

        ledger.record(providerA, PlaybackObservation(PlaybackOutcome.TIMEOUT, 100L))

        assertEquals(1L, ledger.serverStats(providerA).timeouts)
        assertEquals(0L, ledger.serverStats(providerB).attempts)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNegativeElapsedTime() {
        PlaybackObservation(PlaybackOutcome.SUCCESS, -1L)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsBlankSourceIdentity() {
        SourceIdentity("plugin-a", " ", "cdn-a")
    }
}

class PlaybackDeadlineTest {
    @Test
    fun sequentialStepsShareOneDecreasingDeadlineBudget() {
        var nowNanos = 10_000L
        val deadline = PlaybackDeadline.after(10L) { nowNanos }

        assertEquals(10L, deadline.remainingMillis())
        assertEquals(6L, deadline.timeoutMillisForStep(20L))

        nowNanos += 4_000_000L
        assertEquals(6L, deadline.remainingMillis())
        assertEquals(3L, deadline.timeoutMillisForStep(3L))

        nowNanos += 3_000_000L
        assertEquals(3L, deadline.remainingMillis())
        assertEquals(3L, deadline.timeoutMillisForStep(20L))
    }

    @Test
    fun deadlineExpiresAtExactBoundaryAndDoesNotStartAnotherStep() {
        var nowNanos = 0L
        val deadline = PlaybackDeadline.after(5L) { nowNanos }

        nowNanos = 4_999_999L
        assertEquals(0L, deadline.remainingMillis())
        assertFalse(deadline.isExpired())
        assertNull(deadline.timeoutMillisForStep(1L))

        nowNanos = 5_000_000L
        assertTrue(deadline.isExpired())
        assertEquals(0L, deadline.remainingNanos())
    }

    @Test
    fun childTimeoutIsClampedToRemainingOverallBudget() {
        var nowNanos = 0L
        val deadline = PlaybackDeadline.after(2_000L) { nowNanos }

        assertEquals(250L, deadline.timeoutMillisForStep(250L))
        nowNanos = 1_800_000_000L
        assertEquals(200L, deadline.timeoutMillisForStep(500L))
        nowNanos = 2_000_000_000L
        assertNull(deadline.timeoutMillisForStep(500L))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonPositiveDeadline() {
        PlaybackDeadline.after(0L) { 0L }
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonPositiveChildTimeout() {
        PlaybackDeadline.after(10L) { 0L }.timeoutMillisForStep(0L)
    }
}
