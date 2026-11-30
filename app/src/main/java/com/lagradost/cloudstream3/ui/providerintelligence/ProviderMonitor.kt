package com.lagradost.cloudstream3.ui.providerintelligence

import com.lagradost.cloudstream3.ErrorLoadingException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException

enum class ProviderOperation {
    SEARCH,
    QUICK_SEARCH,
    LOAD,
    GET_MAIN_PAGE,
    LOAD_LINKS,
}

enum class ProviderCompletion {
    SUCCESS,
    EMPTY_RESULT,
    UNSUCCESSFUL,
}

enum class ProviderFailureCategory {
    TIMEOUT,
    NETWORK,
    SSL,
    EXTENSION_COMPATIBILITY,
    UNSUPPORTED,
    CONTENT_OR_PROVIDER,
    OTHER,
}

data class ProviderOperationSnapshot(
    val attempts: Long,
    val successes: Long,
    val emptyResults: Long,
    val unsuccessful: Long,
    val failures: Long,
    val cancellations: Long,
    val timeouts: Long,
    val totalDurationMs: Long,
    val lastDurationMs: Long,
    val maxDurationMs: Long,
    val totalResults: Long,
    val totalSecondaryResults: Long,
    val lastFailureCategory: ProviderFailureCategory?,
    val lastUpdatedAtMs: Long,
)

data class ProviderSnapshot(
    val identity: ProviderIdentity,
    val operations: Map<ProviderOperation, ProviderOperationSnapshot>,
)

private class MutableOperationStats {
    var attempts = 0L
    var successes = 0L
    var emptyResults = 0L
    var unsuccessful = 0L
    var failures = 0L
    var cancellations = 0L
    var timeouts = 0L
    var totalDurationMs = 0L
    var lastDurationMs = 0L
    var maxDurationMs = 0L
    var totalResults = 0L
    var totalSecondaryResults = 0L
    var lastFailureCategory: ProviderFailureCategory? = null
    var lastUpdatedAtMs = 0L

    fun updateDuration(durationMs: Long) {
        totalDurationMs += durationMs
        lastDurationMs = durationMs
        maxDurationMs = maxOf(maxDurationMs, durationMs)
        lastUpdatedAtMs = System.currentTimeMillis()
    }

    fun snapshot() = ProviderOperationSnapshot(
        attempts = attempts,
        successes = successes,
        emptyResults = emptyResults,
        unsuccessful = unsuccessful,
        failures = failures,
        cancellations = cancellations,
        timeouts = timeouts,
        totalDurationMs = totalDurationMs,
        lastDurationMs = lastDurationMs,
        maxDurationMs = maxDurationMs,
        totalResults = totalResults,
        totalSecondaryResults = totalSecondaryResults,
        lastFailureCategory = lastFailureCategory,
        lastUpdatedAtMs = lastUpdatedAtMs,
    )
}

/**
 * Passive, in-memory provider monitoring.
 * This component does not rank, disable, retry, or redirect providers.
 */
object ProviderMonitor {
    private val providers =
        ConcurrentHashMap<ProviderIdentity, ConcurrentHashMap<ProviderOperation, MutableOperationStats>>()

    private fun getStats(
        identity: ProviderIdentity,
        operation: ProviderOperation,
    ): MutableOperationStats {
        val operationMap = providers[identity] ?: run {
            val created = ConcurrentHashMap<ProviderOperation, MutableOperationStats>()
            providers.putIfAbsent(identity, created) ?: created
        }

        return operationMap[operation] ?: run {
            val created = MutableOperationStats()
            operationMap.putIfAbsent(operation, created) ?: created
        }
    }

    private fun elapsedMs(startedAtNanos: Long): Long {
        return ((System.nanoTime() - startedAtNanos) / 1_000_000L).coerceAtLeast(0L)
    }

    private fun recordCompletion(
        identity: ProviderIdentity,
        operation: ProviderOperation,
        durationMs: Long,
        completion: ProviderCompletion,
        resultCount: Int,
        secondaryResultCount: Int,
    ) {
        val stats = getStats(identity, operation)

        synchronized(stats) {
            stats.attempts++
            stats.updateDuration(durationMs)
            stats.totalResults += resultCount.toLong()
            stats.totalSecondaryResults += secondaryResultCount.toLong()

            when (completion) {
                ProviderCompletion.SUCCESS -> stats.successes++
                ProviderCompletion.EMPTY_RESULT -> {
                    stats.successes++
                    stats.emptyResults++
                }
                ProviderCompletion.UNSUCCESSFUL -> stats.unsuccessful++
            }
        }
    }

    private fun recordFailure(
        identity: ProviderIdentity,
        operation: ProviderOperation,
        durationMs: Long,
        category: ProviderFailureCategory,
    ) {
        val stats = getStats(identity, operation)

        synchronized(stats) {
            stats.attempts++
            stats.failures++
            if (category == ProviderFailureCategory.TIMEOUT) {
                stats.timeouts++
            }
            stats.lastFailureCategory = category
            stats.updateDuration(durationMs)
        }
    }

    private fun recordCancellation(
        identity: ProviderIdentity,
        operation: ProviderOperation,
        durationMs: Long,
    ) {
        val stats = getStats(identity, operation)

        synchronized(stats) {
            stats.attempts++
            stats.cancellations++
            stats.updateDuration(durationMs)
        }
    }

    private fun classify(throwable: Throwable): ProviderFailureCategory {
        var current: Throwable? = throwable

        while (current != null) {
            when (current) {
                is SocketTimeoutException -> return ProviderFailureCategory.TIMEOUT

                is UnknownHostException,
                is ConnectException -> return ProviderFailureCategory.NETWORK

                is SSLHandshakeException -> return ProviderFailureCategory.SSL

                is NoSuchMethodException,
                is NoSuchFieldException,
                is NoSuchMethodError,
                is NoSuchFieldError -> return ProviderFailureCategory.EXTENSION_COMPATIBILITY

                is NotImplementedError -> return ProviderFailureCategory.UNSUPPORTED

                is ErrorLoadingException -> return ProviderFailureCategory.CONTENT_OR_PROVIDER
            }

            current = current.cause
        }

        return ProviderFailureCategory.OTHER
    }

    suspend fun <T> track(
        identity: ProviderIdentity,
        operation: ProviderOperation,
        resultCount: (T) -> Int = { 1 },
        secondaryResultCount: (T) -> Int = { 0 },
        completion: ((T, Int) -> ProviderCompletion)? = null,
        block: suspend () -> T,
    ): T {
        val startedAt = System.nanoTime()

        try {
            val result = block()
            val duration = elapsedMs(startedAt)
            val count = resultCount(result).coerceAtLeast(0)
            val secondaryCount = secondaryResultCount(result).coerceAtLeast(0)

            val outcome = completion?.invoke(result, count)
                ?: if (count == 0) {
                    ProviderCompletion.EMPTY_RESULT
                } else {
                    ProviderCompletion.SUCCESS
                }

            recordCompletion(
                identity = identity,
                operation = operation,
                durationMs = duration,
                completion = outcome,
                resultCount = count,
                secondaryResultCount = secondaryCount,
            )

            return result
        } catch (throwable: Throwable) {
            val duration = elapsedMs(startedAt)

            when (throwable) {
                is TimeoutCancellationException -> {
                    recordFailure(identity, operation, duration, ProviderFailureCategory.TIMEOUT)
                }
                is CancellationException -> {
                    recordCancellation(identity, operation, duration)
                }
                else -> {
                    recordFailure(identity, operation, duration, classify(throwable))
                }
            }

            throw throwable
        }
    }

    /**
     * Returns a consistent snapshot for diagnostics and future UI integration.
     */
    fun snapshot(): List<ProviderSnapshot> {
        return providers.entries.map { providerEntry ->
            val operationSnapshots = providerEntry.value.mapValues { operationEntry ->
                synchronized(operationEntry.value) {
                    operationEntry.value.snapshot()
                }
            }

            ProviderSnapshot(
                identity = providerEntry.key,
                operations = operationSnapshots,
            )
        }.sortedBy { it.identity.name.lowercase() }
    }
}