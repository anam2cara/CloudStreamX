package com.lagradost.cloudstream3.ui.player

import android.os.SystemClock
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.removeKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey
import com.lagradost.cloudstream3.utils.DataStoreHelper.currentAccount
import java.util.UUID

/**
 * Local, bounded playback history. It records observable player events rather than assuming that
 * a provider is healthy merely because it returned a URL.
 *
 * Raw media URLs, headers, and referers are deliberately never persisted; signed URLs can contain
 * temporary credentials.
 */
data class PlaybackHealthRecord(
    val id: String,
    val startedAtMs: Long,
    val providerName: String,
    val serverName: String,
    val linkName: String,
    val quality: Int?,
    val linkType: String?,
    val outcome: String,
    val startupTimeMs: Long? = null,
    val bufferingCount: Int = 0,
    val bufferingDurationMs: Long = 0L,
    val finishedAtMs: Long? = null,
    val failureDomain: String? = null,
    val failureMessage: String? = null,
    /** Owning plugin file path, used to avoid mixing statistics between extensions. */
    val sourcePlugin: String? = null
)

data class PlaybackSourceStats(
    val providerName: String,
    val serverName: String,
    val attempts: Int,
    val firstFrameCount: Int,
    val failedBeforeFirstFrameCount: Int,
    val failedAfterFirstFrameCount: Int,
    val averageStartupTimeMs: Long?,
    val totalBufferingMs: Long
)

object PlaybackHealthTracker {
    const val OUTCOME_IN_PROGRESS = "IN_PROGRESS"
    const val OUTCOME_PLAYING = "PLAYING"
    const val OUTCOME_COMPLETED = "COMPLETED"
    const val OUTCOME_STOPPED = "STOPPED"
    const val OUTCOME_SOURCE_SWITCHED = "SOURCE_SWITCHED"
    const val OUTCOME_INTERRUPTED = "INTERRUPTED"
    const val OUTCOME_FAILED_BEFORE_FIRST_FRAME = "FAILED_BEFORE_FIRST_FRAME"
    const val OUTCOME_FAILED_AFTER_START = "FAILED_AFTER_START"

    private const val HISTORY_KEY = "playback_health_history_v1"
    private const val MAX_HISTORY_RECORDS = 300

    private data class ActiveAttempt(
        val storageKey: String,
        var record: PlaybackHealthRecord,
        val startedElapsedMs: Long,
        var firstFrameElapsedMs: Long? = null,
        var bufferingStartedElapsedMs: Long? = null,
        var bufferingCount: Int = 0,
        var totalBufferingMs: Long = 0L
    )

    private val activeAttempts = mutableMapOf<String, ActiveAttempt>()

    private fun storageKey(): String = "$currentAccount/$HISTORY_KEY"

    private fun cleanLabel(value: String?, fallback: String): String =
        value
            ?.replace(Regex("[\\r\\n\\t]"), " ")
            ?.trim()
            ?.take(100)
            ?.takeIf { it.isNotEmpty() }
            ?: fallback

    private fun readRecords(key: String): MutableList<PlaybackHealthRecord> =
        getKey<Array<PlaybackHealthRecord>>(key)?.toMutableList() ?: mutableListOf()

    private fun writeRecords(key: String, records: List<PlaybackHealthRecord>) {
        setKey(key, records.sortedBy { it.startedAtMs }.takeLast(MAX_HISTORY_RECORDS).toTypedArray())
    }

    private fun saveRecord(key: String, record: PlaybackHealthRecord) {
        val records = readRecords(key)
        val index = records.indexOfFirst { it.id == record.id }
        if (index >= 0) {
            records[index] = record
        } else {
            records.add(record)
        }
        writeRecords(key, records)
    }

    private fun normalizeStaleRecords(key: String) {
        val records = readRecords(key)
        var changed = false
        val now = System.currentTimeMillis()
        for (index in records.indices) {
            val record = records[index]
            val stillActiveHere = activeAttempts[record.id]?.storageKey == key
            if (!stillActiveHere &&
                (record.outcome == OUTCOME_IN_PROGRESS || record.outcome == OUTCOME_PLAYING)
            ) {
                records[index] = record.copy(
                    outcome = OUTCOME_INTERRUPTED,
                    finishedAtMs = record.finishedAtMs ?: now
                )
                changed = true
            }
        }
        if (changed) writeRecords(key, records)
    }

    @Synchronized
    fun startAttempt(
        providerName: String,
        serverName: String,
        linkName: String,
        quality: Int?,
        linkType: String?,
        sourcePlugin: String? = null
    ): String {
        val key = storageKey()
        normalizeStaleRecords(key)

        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val record = PlaybackHealthRecord(
            id = id,
            startedAtMs = now,
            providerName = cleanLabel(providerName, "Unknown provider"),
            serverName = cleanLabel(serverName, "Unknown source"),
            linkName = cleanLabel(linkName, "Unknown link"),
            quality = quality,
            linkType = cleanLabel(linkType, "unknown"),
            outcome = OUTCOME_IN_PROGRESS,
            sourcePlugin = sourcePlugin?.take(500)
        )
        activeAttempts[id] = ActiveAttempt(
            storageKey = key,
            record = record,
            startedElapsedMs = SystemClock.elapsedRealtime()
        )
        saveRecord(key, record)
        return id
    }

    @Synchronized
    fun markFirstFrame(id: String) {
        val attempt = activeAttempts[id] ?: return
        if (attempt.firstFrameElapsedMs != null) return

        val now = SystemClock.elapsedRealtime()
        attempt.firstFrameElapsedMs = now
        attempt.record = attempt.record.copy(
            outcome = OUTCOME_PLAYING,
            startupTimeMs = (now - attempt.startedElapsedMs).coerceAtLeast(0L),
            bufferingCount = attempt.bufferingCount,
            bufferingDurationMs = attempt.totalBufferingMs
        )
        saveRecord(attempt.storageKey, attempt.record)
    }

    @Synchronized
    fun setBuffering(id: String, isBuffering: Boolean) {
        val attempt = activeAttempts[id] ?: return
        val now = SystemClock.elapsedRealtime()

        if (isBuffering) {
            if (attempt.bufferingStartedElapsedMs != null) return
            attempt.bufferingStartedElapsedMs = now
            attempt.bufferingCount += 1
        } else {
            val bufferingStarted = attempt.bufferingStartedElapsedMs ?: return
            attempt.totalBufferingMs += (now - bufferingStarted).coerceAtLeast(0L)
            attempt.bufferingStartedElapsedMs = null
        }

        attempt.record = attempt.record.copy(
            bufferingCount = attempt.bufferingCount,
            bufferingDurationMs = attempt.totalBufferingMs
        )
        saveRecord(attempt.storageKey, attempt.record)
    }

    @Synchronized
    fun finishAttempt(
        id: String,
        outcome: String = OUTCOME_STOPPED,
        error: Throwable? = null
    ) {
        val attempt = activeAttempts.remove(id) ?: return
        val nowElapsed = SystemClock.elapsedRealtime()
        attempt.bufferingStartedElapsedMs?.let { started ->
            attempt.totalBufferingMs += (nowElapsed - started).coerceAtLeast(0L)
            attempt.bufferingStartedElapsedMs = null
        }

        val finalOutcome = when {
            error != null && attempt.firstFrameElapsedMs == null -> OUTCOME_FAILED_BEFORE_FIRST_FRAME
            error != null -> OUTCOME_FAILED_AFTER_START
            else -> outcome
        }
        val record = attempt.record.copy(
            outcome = finalOutcome,
            startupTimeMs = attempt.firstFrameElapsedMs
                ?.let { (it - attempt.startedElapsedMs).coerceAtLeast(0L) },
            bufferingCount = attempt.bufferingCount,
            bufferingDurationMs = attempt.totalBufferingMs,
            finishedAtMs = System.currentTimeMillis(),
            failureDomain = error?.let { classifyFailure(it) },
            failureMessage = error?.let { sanitizeError(it) }
        )
        saveRecord(attempt.storageKey, record)
    }

    @Synchronized
    fun getHistory(): List<PlaybackHealthRecord> {
        val key = storageKey()
        normalizeStaleRecords(key)
        return readRecords(key).sortedByDescending { it.startedAtMs }
    }

    /** Aggregate stats suitable for future source ranking; this does not change playback order yet. */
    @Synchronized
    fun getSourceStats(): List<PlaybackSourceStats> {
        val completedRecords = getHistory().filter { it.finishedAtMs != null }
        return completedRecords
            .groupBy { it.providerName to it.serverName }
            .map { (key, records) ->
                val startupTimes = records.mapNotNull { it.startupTimeMs }
                PlaybackSourceStats(
                    providerName = key.first,
                    serverName = key.second,
                    attempts = records.size,
                    firstFrameCount = startupTimes.size,
                    failedBeforeFirstFrameCount = records.count {
                        it.outcome == OUTCOME_FAILED_BEFORE_FIRST_FRAME
                    },
                    failedAfterFirstFrameCount = records.count {
                        it.outcome == OUTCOME_FAILED_AFTER_START
                    },
                    averageStartupTimeMs = startupTimes.takeIf { it.isNotEmpty() }
                        ?.average()?.toLong(),
                    totalBufferingMs = records.sumOf { it.bufferingDurationMs }
                )
            }
            .sortedWith(
                compareByDescending<PlaybackSourceStats> { it.attempts }
                    .thenBy { it.averageStartupTimeMs ?: Long.MAX_VALUE }
            )
    }

    @Synchronized
    fun clearHistory() {
        val key = storageKey()
        activeAttempts.entries.removeAll { it.value.storageKey == key }
        removeKey(key)
    }

    private fun classifyFailure(error: Throwable): String {
        val chain = generateSequence(error) { it.cause }
            .take(8)
            .joinToString(" ") { "${it::class.simpleName.orEmpty()} ${it.message.orEmpty()}" }
            .lowercase()

        return when {
            listOf("decoder", "codec", "decoding", "unsupported format").any { chain.contains(it) } ->
                "decoder"
            listOf(
                "network", "timeout", "timed out", "connection", "socket", "unknownhost",
                "dns", "http", "response code", "ssl", "tls", "connection reset",
                "connection refused"
            ).any { chain.contains(it) } -> "network_or_server"
            listOf("manifest", "extractor", "hls", "dash", "playlist", "parser", "malformed")
                .any { chain.contains(it) } -> "stream_source"
            else -> "unknown"
        }
    }

    private fun sanitizeError(error: Throwable): String? {
        val message = generateSequence(error) { it.cause }
            .take(5)
            .mapNotNull { it.message?.takeIf { text -> text.isNotBlank() } }
            .joinToString(": ")
            .replace(Regex("https?://[^\\s)]+"), "<url>")
            .replace(Regex("(?i)(token|signature|auth|key|expires)=([^&\\s]+)"), "${'$'}1=<redacted>")
            .take(220)
        return message.takeIf { it.isNotBlank() } ?: error::class.simpleName
    }
}
