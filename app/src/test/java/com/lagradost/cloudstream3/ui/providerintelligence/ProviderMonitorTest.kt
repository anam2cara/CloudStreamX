package com.lagradost.cloudstream3.ui.providerintelligence

import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.utils.ExtractorLink

import java.net.UnknownHostException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderMonitorTest {

    private fun newIdentity() = ProviderIdentity(
        providerClass = "ProviderMonitorTest",
        pluginSource = UUID.randomUUID().toString(),
        name = "Test Provider",
        mainUrl = "https://example.com",
        language = "en",
    )

    private fun stats(
        identity: ProviderIdentity,
        operation: ProviderOperation,
    ): ProviderOperationSnapshot {
        return ProviderMonitor.snapshot()
            .single { it.identity == identity }
            .operations.getValue(operation)
    }

    @Test
    fun `records successful results and duration`() = runBlocking {
        val identity = newIdentity()

        val result = ProviderMonitor.track(
            identity = identity,
            operation = ProviderOperation.SEARCH,
            resultCount = { it.size },
        ) {
            listOf("A", "B")
        }

        val snapshot = stats(identity, ProviderOperation.SEARCH)

        assertEquals(2, result.size)
        assertEquals(1L, snapshot.attempts)
        assertEquals(1L, snapshot.successes)
        assertEquals(0L, snapshot.failures)
        assertEquals(2L, snapshot.totalResults)
        assertTrue(snapshot.lastDurationMs >= 0L)
    }

    @Test
    fun `records empty result separately from failure`() = runBlocking {
        val identity = newIdentity()

        ProviderMonitor.track(
            identity = identity,
            operation = ProviderOperation.SEARCH,
            resultCount = { it.size },
        ) {
            emptyList<String>()
        }

        val snapshot = stats(identity, ProviderOperation.SEARCH)

        assertEquals(1L, snapshot.attempts)
        assertEquals(1L, snapshot.successes)
        assertEquals(1L, snapshot.emptyResults)
        assertEquals(0L, snapshot.failures)
    }

    @Test
    fun `classifies network exception`() = runBlocking {
        val identity = newIdentity()
        var exceptionPropagated = false

        try {
            ProviderMonitor.track<String>(
                identity,
                ProviderOperation.LOAD,
            ) {
                throw UnknownHostException("test network failure")
            }
        } catch (_: UnknownHostException) {
            exceptionPropagated = true
        }

        val snapshot = stats(identity, ProviderOperation.LOAD)

        assertTrue(exceptionPropagated)
        assertEquals(1L, snapshot.failures)
        assertEquals(
            ProviderFailureCategory.NETWORK,
            snapshot.lastFailureCategory,
        )
    }

    @Test
    fun `records timeout separately`() = runBlocking {
        val identity = newIdentity()
        var timeoutPropagated = false

        try {
            ProviderMonitor.track<Long>(
                identity,
                ProviderOperation.LOAD,
            ) {
                withTimeout(1L) {
                    delay(100L)
                    1L
                }
            }
        } catch (_: TimeoutCancellationException) {
            timeoutPropagated = true
        }

        val snapshot = stats(identity, ProviderOperation.LOAD)

        assertTrue(timeoutPropagated)
        assertEquals(1L, snapshot.failures)
        assertEquals(1L, snapshot.timeouts)
        assertEquals(
            ProviderFailureCategory.TIMEOUT,
            snapshot.lastFailureCategory,
        )
    }

    @Test
    fun `cancellation does not count as provider failure`() = runBlocking {
        val identity = newIdentity()

        val job = launch {
            ProviderMonitor.track<Int>(
                identity,
                ProviderOperation.SEARCH,
            ) {
                throw CancellationException("test cancellation")
            }
        }

        job.join()

        val snapshot = stats(identity, ProviderOperation.SEARCH)

        assertTrue(job.isCancelled)
        assertEquals(1L, snapshot.attempts)
        assertEquals(1L, snapshot.cancellations)
        assertEquals(0L, snapshot.failures)
    }

    @Test
    fun `false loadLinks result is unsuccessful but not exception`() = runBlocking {
        val identity = newIdentity()

        val result = ProviderMonitor.track(
            identity = identity,
            operation = ProviderOperation.LOAD_LINKS,
            completion = { succeeded, _ ->
                if (succeeded) ProviderCompletion.SUCCESS
                else ProviderCompletion.UNSUCCESSFUL
            },
        ) {
            false
        }

        val snapshot = stats(identity, ProviderOperation.LOAD_LINKS)

        assertFalse(result)
        assertEquals(1L, snapshot.attempts)
        assertEquals(1L, snapshot.unsuccessful)
        assertEquals(0L, snapshot.failures)
        assertEquals(0L, snapshot.successes)
    }

    @Test
    fun `successful loadLinks without links records empty result`() = runBlocking {
        val identity = newIdentity()

        val result = ProviderMonitor.track(
            identity = identity,
            operation = ProviderOperation.LOAD_LINKS,
            resultCount = { 0 },
            completion = { succeeded, count ->
                when {
                    !succeeded -> ProviderCompletion.UNSUCCESSFUL
                    count == 0 -> ProviderCompletion.EMPTY_RESULT
                    else -> ProviderCompletion.SUCCESS
                }
            },
        ) {
            true
        }

        val snapshot = stats(identity, ProviderOperation.LOAD_LINKS)

        assertTrue(result)
        assertEquals(1L, snapshot.successes)
        assertEquals(1L, snapshot.emptyResults)
        assertEquals(0L, snapshot.unsuccessful)
        assertEquals(0L, snapshot.failures)
    }

    @Test
    fun `APIRepository records false loadLinks as unsuccessful`() = runBlocking {
        val unique = UUID.randomUUID().toString()

        val provider = object : MainAPI() {
            override var name = "Monitor Integration $unique"
            override var mainUrl = "https://monitor-$unique.example"
            override var lang = "en"

            override suspend fun loadLinks(
                data: String,
                isCasting: Boolean,
                subtitleCallback: (SubtitleFile) -> Unit,
                callback: (ExtractorLink) -> Unit,
            ): Boolean = false
        }

        val identity = ProviderIdentity.from(provider)
        val repository = APIRepository(provider)

        val result = repository.loadLinks(
            data = "test-valid-data",
            isCasting = false,
            subtitleCallback = {},
            callback = {},
        )

        val snapshot = stats(identity, ProviderOperation.LOAD_LINKS)

        assertFalse(result)
        assertEquals(1L, snapshot.attempts)
        assertEquals(1L, snapshot.unsuccessful)
        assertEquals(0L, snapshot.failures)
        assertEquals(0L, snapshot.emptyResults)
        assertEquals(0L, snapshot.successes)
    }

    @Test
    fun `concurrent requests preserve exact counters`() = runBlocking {
        val identity = newIdentity()
        val requestCount = 64

        coroutineScope {
            repeat(requestCount) {
                launch {
                    ProviderMonitor.track(
                        identity,
                        ProviderOperation.SEARCH,
                    ) {
                        1
                    }
                }
            }
        }

        val snapshot = stats(identity, ProviderOperation.SEARCH)

        assertEquals(requestCount.toLong(), snapshot.attempts)
        assertEquals(requestCount.toLong(), snapshot.successes)
        assertEquals(0L, snapshot.failures)
    }
}