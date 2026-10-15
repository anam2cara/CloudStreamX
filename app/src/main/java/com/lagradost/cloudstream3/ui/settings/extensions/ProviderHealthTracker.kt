package com.lagradost.cloudstream3.ui.settings.extensions

import android.content.Context
import androidx.core.content.ContextCompat
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey
import com.lagradost.cloudstream3.ui.player.PlaybackHealthRecord
import com.lagradost.cloudstream3.ui.player.PlaybackHealthTracker
import com.lagradost.cloudstream3.utils.DataStoreHelper.currentAccount
import com.lagradost.cloudstream3.utils.TestingUtils
import java.util.Locale

/**
 * Combines provider diagnostics with observed playback. A successful link extraction alone is
 * never reported as "stable" or "optimal"; those states require real first-frame measurements.
 */
object ProviderHealthTracker {
    enum class Level {
        OPTIMAL,
        STABLE,
        BROKEN,
        TEST_PASSED,
        RETEST,
        LIMITED,
        UNKNOWN,
        NO_PROVIDER,
        NOT_INSTALLED
    }

    data class ProviderAssessment(
        val providerName: String,
        val level: Level,
        val playbackAttempts: Int = 0,
        val successfulStarts: Int = 0,
        val averageStartupMs: Long? = null
    )

    data class ExtensionAssessment(
        val level: Level,
        val providers: List<ProviderAssessment>
    )

    private data class ProviderTestRecord(
        val providerName: String,
        val sourcePlugin: String?,
        val passed: Boolean,
        val completedAtMs: Long,
        val durationMs: Long,
        val failedStage: String?,
        val failureCategory: String
    )

    private const val HISTORY_KEY = "provider_health_test_history_v1"
    private const val MAX_TEST_RECORDS = 600
    private const val TEST_RECENCY_MS = 30L * 24L * 60L * 60L * 1000L
    private const val PLAYBACK_CACHE_MS = 1500L

    private var cachedTests: List<ProviderTestRecord>? = null
    private var cachedTestsKey: String? = null
    private var cachedPlayback: List<PlaybackHealthRecord> = emptyList()
    private var cachedPlaybackAtMs = 0L
    private var cachedPlaybackAccount: String? = null

    private fun storageKey(): String = "$currentAccount/$HISTORY_KEY"

    private fun readTestRecords(): List<ProviderTestRecord> {
        val key = storageKey()
        cachedTests?.takeIf { cachedTestsKey == key }?.let { return it }
        val records = getKey<Array<ProviderTestRecord>>(key)?.toList() ?: emptyList()
        cachedTests = records
        cachedTestsKey = key
        return records
    }

    private fun playbackHistory(): List<PlaybackHealthRecord> {
        val now = System.currentTimeMillis()
        val accountKey = currentAccount.toString()
        if (cachedPlaybackAccount == accountKey &&
            now - cachedPlaybackAtMs < PLAYBACK_CACHE_MS &&
            cachedPlaybackAtMs != 0L
        ) {
            return cachedPlayback
        }
        return PlaybackHealthTracker.getHistory().also {
            cachedPlayback = it
            cachedPlaybackAtMs = now
            cachedPlaybackAccount = accountKey
        }
    }

    @Synchronized
    fun recordTestResult(api: MainAPI, result: TestingUtils.TestResultProvider) {
        val now = System.currentTimeMillis()
        val diagnosticText = buildString {
            append(result.exception?.javaClass?.simpleName.orEmpty())
            append(' ')
            append(result.exception?.message.orEmpty())
            append(' ')
            result.log.forEach { append(it.message).append(' ') }
        }.lowercase(Locale.ROOT)

        val classifiedFailureCategory = ProviderHealthRules.classifyTestFailure(
            result.success,
            diagnosticText
        )

        val record = ProviderTestRecord(
            providerName = api.name.take(100),
            sourcePlugin = api.sourcePlugin?.takeIf { it.isNotBlank() }?.take(500),
            passed = result.success,
            completedAtMs = now,
            durationMs = result.durationMs.coerceAtLeast(0L),
            failedStage = result.failedStage?.take(40),
            failureCategory = classifiedFailureCategory
        )

        val records = readTestRecords().toMutableList()
        records.add(record)
        val bounded = records
            .filter { it.completedAtMs >= now - TEST_RECENCY_MS }
            .takeLast(MAX_TEST_RECORDS)
        val key = storageKey()
        setKey(key, bounded.toTypedArray())
        cachedTests = bounded
        cachedTestsKey = key
    }

    @Synchronized
    fun getProviderAssessment(providerName: String, pluginPath: String?): ProviderAssessment {
        val name = providerName.trim()
        val tests = readTestRecords()
            .asSequence()
            .filter { it.providerName.equals(name, ignoreCase = true) }
            .filter { it.sourcePlugin == pluginPath }
            .filter { it.completedAtMs >= System.currentTimeMillis() - TEST_RECENCY_MS }
            .sortedByDescending { it.completedAtMs }
            .take(10)
            .toList()

        val playback = playbackHistory()
            .asSequence()
            .filter { it.providerName.equals(name, ignoreCase = true) }
            // Keep playback evidence attached to the owning extension when names overlap.
            .filter { it.sourcePlugin == pluginPath }
            .filter { it.finishedAtMs != null }
            .sortedByDescending { it.startedAtMs }
            .filter {
                it.startupTimeMs != null ||
                    it.outcome == PlaybackHealthTracker.OUTCOME_FAILED_BEFORE_FIRST_FRAME
            }
            .take(10)
            .toList()

        val successful = playback.filter {
            it.startupTimeMs != null &&
                it.outcome != PlaybackHealthTracker.OUTCOME_FAILED_AFTER_START
        }
        val failedBeforeFrame = playback.filter {
            it.outcome == PlaybackHealthTracker.OUTCOME_FAILED_BEFORE_FIRST_FRAME
        }
        val averageStartup = successful.mapNotNull { it.startupTimeMs }
            .takeIf { it.isNotEmpty() }
            ?.average()
            ?.toLong()
        val averageBuffering = playback.map { it.bufferingDurationMs }
            .takeIf { it.isNotEmpty() }
            ?.average()
            ?: 0.0
        val successRate = if (playback.isEmpty()) 0.0 else successful.size.toDouble() / playback.size
        val sourceFailures = playback.count {
            it.failureDomain == "stream_source" &&
                (it.outcome == PlaybackHealthTracker.OUTCOME_FAILED_BEFORE_FIRST_FRAME ||
                    it.outcome == PlaybackHealthTracker.OUTCOME_FAILED_AFTER_START)
        }

        if (playback.size >= 3 && sourceFailures >= 3 && successRate < 0.5) {
            return ProviderAssessment(name, Level.BROKEN, playback.size, successful.size, averageStartup)
        }

        if (playback.size >= 5 &&
            successRate >= 0.90 &&
            averageStartup != null && averageStartup <= 5_000L &&
            averageBuffering <= 3_000.0
        ) {
            return ProviderAssessment(name, Level.OPTIMAL, playback.size, successful.size, averageStartup)
        }

        if (playback.size >= 3 &&
            successRate >= 0.70 &&
            averageStartup != null && averageStartup <= 12_000L &&
            averageBuffering <= 10_000.0
        ) {
            return ProviderAssessment(name, Level.STABLE, playback.size, successful.size, averageStartup)
        }

        if (playback.isNotEmpty()) {
            return ProviderAssessment(name, Level.LIMITED, playback.size, successful.size, averageStartup)
        }

        val consecutiveFailures = tests.takeWhile { !it.passed }
        if (consecutiveFailures.size >= 3 &&
            consecutiveFailures.take(3).all { it.failureCategory == "provider" }
        ) {
            return ProviderAssessment(name, Level.BROKEN)
        }

        if (tests.firstOrNull()?.passed == true) {
            return ProviderAssessment(name, Level.TEST_PASSED)
        }

        if (tests.isNotEmpty()) {
            return ProviderAssessment(name, Level.RETEST)
        }

        return ProviderAssessment(name, Level.UNKNOWN)
    }

    @Synchronized
    fun getExtensionAssessment(
        pluginPath: String?,
        isInstalled: Boolean = true
    ): ExtensionAssessment {
        if (!isInstalled) {
            return ExtensionAssessment(Level.NOT_INSTALLED, emptyList())
        }
        if (pluginPath.isNullOrBlank()) {
            return ExtensionAssessment(Level.UNKNOWN, emptyList())
        }

        val providers = APIHolder.allProviders.withLock {
            APIHolder.allProviders
                .filter { it.sourcePlugin == pluginPath }
                .distinctBy { it.name to it.mainUrl }
        }

        if (providers.isEmpty()) {
            return ExtensionAssessment(Level.NO_PROVIDER, emptyList())
        }

        val assessments = providers.map { getProviderAssessment(it.name, pluginPath) }
        val levels = assessments.map { it.level }
        val overall = when {
            levels.all { it == Level.BROKEN } -> Level.BROKEN
            levels.any { it == Level.BROKEN } -> Level.RETEST
            levels.all { it == Level.OPTIMAL } -> Level.OPTIMAL
            levels.all { it == Level.OPTIMAL || it == Level.STABLE } -> Level.STABLE
            levels.any { it == Level.STABLE || it == Level.OPTIMAL } -> Level.RETEST
            levels.any { it == Level.TEST_PASSED } -> Level.TEST_PASSED
            levels.any { it == Level.RETEST } -> Level.RETEST
            levels.any { it == Level.LIMITED } -> Level.LIMITED
            else -> Level.UNKNOWN
        }

        return ExtensionAssessment(overall, assessments)
    }

    fun statusLabel(context: Context, level: Level): String = context.getString(
        when (level) {
            Level.OPTIMAL -> R.string.provider_health_optimal
            Level.STABLE -> R.string.provider_health_stable
            Level.BROKEN -> R.string.provider_health_broken
            Level.TEST_PASSED -> R.string.provider_health_test_passed
            Level.RETEST -> R.string.provider_health_retest
            Level.LIMITED -> R.string.provider_health_limited
            Level.NO_PROVIDER -> R.string.provider_health_no_provider
            Level.UNKNOWN -> R.string.provider_health_unknown
            Level.NOT_INSTALLED -> R.string.provider_health_not_installed
        }
    )

    fun statusColor(context: Context, level: Level): Int {
        val color = when (level) {
            Level.OPTIMAL, Level.STABLE, Level.TEST_PASSED -> R.color.colorTestPass
            Level.BROKEN -> R.color.colorTestFail
            Level.RETEST -> R.color.colorTestWarning
            Level.LIMITED, Level.UNKNOWN, Level.NO_PROVIDER, Level.NOT_INSTALLED -> android.R.color.darker_gray
        }
        return ContextCompat.getColor(context, color)
    }

    fun formatExtensionSummary(
        context: Context,
        assessment: ExtensionAssessment
    ): String {
        if (assessment.providers.isEmpty()) {
            return statusLabel(context, assessment.level)
        }

        fun formatProvider(provider: ProviderAssessment): String {
            val status = statusLabel(context, provider.level)
            val evidence = if (provider.playbackAttempts > 0) {
                context.getString(
                    R.string.provider_health_playback_evidence,
                    provider.playbackAttempts
                )
            } else {
                ""
            }
            return if (evidence.isBlank()) {
                "${provider.providerName}: $status"
            } else {
                "${provider.providerName}: $status ($evidence)"
            }
        }

        return if (assessment.providers.size <= 3) {
            assessment.providers.joinToString(" • ") { formatProvider(it) }
        } else {
            val optimal = assessment.providers.count { it.level == Level.OPTIMAL }
            val stable = assessment.providers.count { it.level == Level.STABLE }
            val broken = assessment.providers.count { it.level == Level.BROKEN }
            val needsRetest = assessment.providers.count { it.level == Level.RETEST }
            context.getString(
                R.string.provider_health_summary_many,
                assessment.providers.size,
                optimal,
                stable,
                broken,
                needsRetest
            )
        }
    }
}
