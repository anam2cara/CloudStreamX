package com.lagradost.cloudstream3.sourcehealth

import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Result of one playback attempt.
 *
 * CANCELLED is tracked for diagnostics but is not treated as a successful or failed
 * playback attempt. This prevents user navigation and lifecycle cancellation from
 * poisoning source reliability statistics.
 */
enum class PlaybackOutcome {
    SUCCESS,
    FAILURE,
    TIMEOUT,
    CANCELLED,
}

/**
 * One measured playback attempt. elapsedMs must be measured with a monotonic clock.
 */
data class PlaybackObservation(
    val outcome: PlaybackOutcome,
    val elapsedMs: Long,
) {
    init {
        require(elapsedMs >= 0L) { "elapsedMs must not be negative" }
    }
}

/**
 * Stable identifiers for the hierarchy used by the statistics ledger.
 *
 * pluginId should identify the installed plugin; providerId should identify the
 * MainAPI provider; serverId should be a canonical server identifier, preferably
 * a normalized host rather than a display label.
 */
data class SourceIdentity(
    val pluginId: String,
    val providerId: String,
    val serverId: String,
) {
    init {
        require(pluginId.isNotBlank()) { "pluginId must not be blank" }
        require(providerId.isNotBlank()) { "providerId must not be blank" }
        require(serverId.isNotBlank()) { "serverId must not be blank" }
    }
}

/**
 * Tunable, explicit scoring and evidence thresholds.
 *
 * Default score = 85% observed playback success rate + 15% latency score.
 * Latency score = 100 * exp(-meanSuccessfulLatencyMs / latencyScaleMs).
 *
 * Recommendation eligibility is deliberately stricter than score calculation:
 * at least minimumAttempts completed attempts and minimumConfidencePercent
 * evidence precision are required. This class does not select or reorder sources.
 */
data class SourceHealthConfig(
    val reliabilityWeight: Double = 0.85,
    val latencyWeight: Double = 0.15,
    val latencyScaleMs: Double = 5_000.0,
    val minimumAttempts: Long = 20L,
    val minimumConfidencePercent: Double = 80.0,
) {
    init {
        require(reliabilityWeight.isFinite() && reliabilityWeight >= 0.0) {
            "reliabilityWeight must be finite and non-negative"
        }
        require(latencyWeight.isFinite() && latencyWeight >= 0.0) {
            "latencyWeight must be finite and non-negative"
        }
        require(kotlin.math.abs(reliabilityWeight + latencyWeight - 1.0) < 1e-9) {
            "reliabilityWeight and latencyWeight must sum to 1"
        }
        require(latencyScaleMs.isFinite() && latencyScaleMs > 0.0) {
            "latencyScaleMs must be finite and positive"
        }
        require(minimumAttempts > 0L) { "minimumAttempts must be positive" }
        require(
            minimumConfidencePercent.isFinite() &&
                minimumConfidencePercent in 0.0..100.0
        ) { "minimumConfidencePercent must be between 0 and 100" }
    }

    companion object {
        val Default = SourceHealthConfig()
    }
}

/**
 * Immutable counters for one statistics scope.
 *
 * attempts = successes + failures + timeouts. Cancelled attempts are tracked
 * separately and are excluded from reliability and confidence calculations.
 * Latency is measured only for successful attempts.
 */
data class SourceHealthStats(
    val attempts: Long = 0L,
    val successes: Long = 0L,
    val failures: Long = 0L,
    val timeouts: Long = 0L,
    val cancellations: Long = 0L,
    val successfulLatencySamples: Long = 0L,
    val averageSuccessLatencyMs: Double? = null,
) {
    init {
        require(attempts >= 0L && successes >= 0L && failures >= 0L && timeouts >= 0L) {
            "Attempt counters must be non-negative"
        }
        require(cancellations >= 0L && successfulLatencySamples >= 0L) {
            "Diagnostic counters must be non-negative"
        }
        require(attempts == successes + failures + timeouts) {
            "attempts must equal successes + failures + timeouts"
        }
        require(successfulLatencySamples == successes) {
            "Each successful attempt must contribute exactly one latency sample"
        }
        require(
            (averageSuccessLatencyMs == null) == (successfulLatencySamples == 0L)
        ) { "Average latency must be null only when there are no successful samples" }
        require(
            averageSuccessLatencyMs == null ||
                (averageSuccessLatencyMs.isFinite() && averageSuccessLatencyMs >= 0.0)
        ) { "Average successful latency must be finite and non-negative" }
    }

    companion object {
        val Empty = SourceHealthStats()
    }
}

data class SuccessRateInterval(
    val lower95: Double,
    val upper95: Double,
)

/**
 * Calculated metrics for a source scope.
 *
 * confidencePercent is an evidence-precision indicator, not the probability that
 * a source is good and not a replacement for the Wilson 95% interval. It is
 * defined as 100 * (1 - interval width), so it rises as the observed success-rate
 * interval becomes narrower with more evidence.
 */
data class SourceHealthSummary(
    val score: Double,
    val successRate: Double,
    val latencyScore: Double,
    val averageSuccessLatencyMs: Double?,
    val successRateInterval: SuccessRateInterval,
    val confidencePercent: Double,
    val isRecommendationEligible: Boolean,
)

/**
 * Pure scoring implementation. It has no Android, network, persistence, or
 * recommendation-selection dependencies and can therefore be unit-tested alone.
 */
object SourceHealthScorer {
    private const val WILSON_Z_95 = 1.959963984540054

    fun evaluate(
        stats: SourceHealthStats,
        config: SourceHealthConfig = SourceHealthConfig.Default,
    ): SourceHealthSummary? {
        if (stats.attempts == 0L) return null

        val successRate = stats.successes.toDouble() / stats.attempts.toDouble()
        val latencyScore = stats.averageSuccessLatencyMs?.let { average ->
            100.0 * exp(-average / config.latencyScaleMs)
        } ?: 0.0

        val score = (
            config.reliabilityWeight * (successRate * 100.0) +
                config.latencyWeight * latencyScore
            ).coerceIn(0.0, 100.0)

        val interval = wilsonInterval(stats.successes, stats.attempts)
        val confidencePercent = (
            (1.0 - (interval.upper95 - interval.lower95)) * 100.0
            ).coerceIn(0.0, 100.0)

        return SourceHealthSummary(
            score = score,
            successRate = successRate,
            latencyScore = latencyScore,
            averageSuccessLatencyMs = stats.averageSuccessLatencyMs,
            successRateInterval = interval,
            confidencePercent = confidencePercent,
            isRecommendationEligible = stats.attempts >= config.minimumAttempts &&
                confidencePercent >= config.minimumConfidencePercent,
        )
    }

    private fun wilsonInterval(successes: Long, attempts: Long): SuccessRateInterval {
        val n = attempts.toDouble()
        val p = successes.toDouble() / n
        val z = WILSON_Z_95
        val zSquared = z * z
        val denominator = 1.0 + zSquared / n
        val center = (p + zSquared / (2.0 * n)) / denominator
        val margin = (
            z * sqrt(
                (p * (1.0 - p) / n) +
                    (zSquared / (4.0 * n * n))
            ) / denominator
            )

        return SuccessRateInterval(
            lower95 = (center - margin).coerceIn(0.0, 1.0),
            upper95 = (center + margin).coerceIn(0.0, 1.0),
        )
    }
}

/**
 * Thread-safe in-memory statistics ledger.
 *
 * Every observation updates three separate buckets:
 * - plugin: all providers and servers belonging to this plugin;
 * - provider: this provider within this plugin;
 * - server: this server within this provider and plugin.
 *
 * A server observation does not update sibling server buckets. Reusing a provider
 * or server name under another plugin/provider also does not merge the buckets.
 * The ledger is intentionally not wired to recommendation selection or persistent
 * storage in this stage.
 */
class SourceHealthLedger {
    private data class ProviderKey(
        val pluginId: String,
        val providerId: String,
    )

    private data class ServerKey(
        val pluginId: String,
        val providerId: String,
        val serverId: String,
    )

    private class MutableStats {
        var attempts = 0L
            private set
        var successes = 0L
            private set
        var failures = 0L
            private set
        var timeouts = 0L
            private set
        var cancellations = 0L
            private set
        var successfulLatencySamples = 0L
            private set
        private var averageSuccessLatencyMs: Double? = null

        fun record(observation: PlaybackObservation) {
            when (observation.outcome) {
                PlaybackOutcome.SUCCESS -> {
                    attempts++
                    successes++
                    successfulLatencySamples++
                    val latency = observation.elapsedMs.toDouble()
                    val oldAverage = averageSuccessLatencyMs
                    averageSuccessLatencyMs = if (oldAverage == null) {
                        latency
                    } else {
                        oldAverage + (latency - oldAverage) /
                            successfulLatencySamples.toDouble()
                    }
                }

                PlaybackOutcome.FAILURE -> {
                    attempts++
                    failures++
                }

                PlaybackOutcome.TIMEOUT -> {
                    attempts++
                    timeouts++
                }

                PlaybackOutcome.CANCELLED -> {
                    cancellations++
                }
            }
        }

        fun snapshot(): SourceHealthStats = SourceHealthStats(
            attempts = attempts,
            successes = successes,
            failures = failures,
            timeouts = timeouts,
            cancellations = cancellations,
            successfulLatencySamples = successfulLatencySamples,
            averageSuccessLatencyMs = averageSuccessLatencyMs,
        )
    }

    private val pluginStats = mutableMapOf<String, MutableStats>()
    private val providerStats = mutableMapOf<ProviderKey, MutableStats>()
    private val serverStats = mutableMapOf<ServerKey, MutableStats>()

    @Synchronized
    fun record(identity: SourceIdentity, observation: PlaybackObservation) {
        pluginStats.getOrPut(identity.pluginId) { MutableStats() }.record(observation)
        providerStats.getOrPut(
            ProviderKey(identity.pluginId, identity.providerId)
        ) { MutableStats() }.record(observation)
        serverStats.getOrPut(
            ServerKey(identity.pluginId, identity.providerId, identity.serverId)
        ) { MutableStats() }.record(observation)
    }

    @Synchronized
    fun pluginStats(pluginId: String): SourceHealthStats =
        pluginStats[pluginId]?.snapshot() ?: SourceHealthStats.Empty

    @Synchronized
    fun providerStats(pluginId: String, providerId: String): SourceHealthStats =
        providerStats[ProviderKey(pluginId, providerId)]?.snapshot()
            ?: SourceHealthStats.Empty

    @Synchronized
    fun serverStats(identity: SourceIdentity): SourceHealthStats =
        serverStats[
            ServerKey(identity.pluginId, identity.providerId, identity.serverId)
        ]?.snapshot() ?: SourceHealthStats.Empty
}

/**
 * A monotonic, absolute deadline shared by sequential extraction/verification steps.
 *
 * Use timeoutMillisForStep() before each step instead of granting every step a fresh
 * full timeout. null means there is no whole-millisecond budget left and no new step
 * should be started. The injected clock keeps deadline behavior deterministic in tests.
 */
class PlaybackDeadline private constructor(
    private val deadlineNanos: Long,
    private val nanoTime: () -> Long,
) {
    fun remainingNanos(): Long {
        val remaining = deadlineNanos - nanoTime()
        return if (remaining > 0L) remaining else 0L
    }

    /** Whole milliseconds remaining; sub-millisecond budgets return zero. */
    fun remainingMillis(): Long = remainingNanos() / NANOS_PER_MILLI

    fun isExpired(): Boolean = remainingNanos() == 0L

    /**
     * Returns the smaller of the remaining overall budget and the per-step cap.
     * Returns null when less than one millisecond remains.
     */
    fun timeoutMillisForStep(maxStepTimeoutMs: Long): Long? {
        require(maxStepTimeoutMs > 0L) { "maxStepTimeoutMs must be positive" }
        val remaining = remainingMillis()
        if (remaining <= 0L) return null
        return minOf(remaining, maxStepTimeoutMs)
    }

    companion object {
        private const val NANOS_PER_MILLI = 1_000_000L

        /**
         * Starts a deadline using System.nanoTime by default. timeoutMs must fit in
         * a signed nanosecond duration; realistic playback deadlines are far smaller.
         */
        fun after(
            timeoutMs: Long,
            nanoTime: () -> Long = System::nanoTime,
        ): PlaybackDeadline {
            require(timeoutMs > 0L) { "timeoutMs must be positive" }
            require(timeoutMs <= Long.MAX_VALUE / NANOS_PER_MILLI) {
                "timeoutMs is too large"
            }
            val deadline = nanoTime() + timeoutMs * NANOS_PER_MILLI
            return PlaybackDeadline(deadline, nanoTime)
        }
    }
}
