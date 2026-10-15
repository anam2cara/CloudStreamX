package com.lagradost.cloudstream3.utils

import android.os.SystemClock
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.mvvm.logError
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.random.Random

object TestingUtils {

    open class TestResult(val success: Boolean) {
        companion object {
            val Pass = TestResult(true)
            val Fail = TestResult(false)
        }
    }

    class Logger {
        enum class LogLevel {
            Normal,
            Warning,
            Error;
        }

        data class Message(val level: LogLevel, val message: String) {
            override fun toString(): String {
                val level = when (this.level) {
                    LogLevel.Normal -> ""
                    LogLevel.Warning -> "Warning: "
                    LogLevel.Error -> "Error: "
                }
                return "$level$message"
            }
        }

        private val messageLog = mutableListOf<Message>()

        fun getRawLog(): List<Message> = messageLog

        fun log(message: String) {
            messageLog.add(Message(LogLevel.Normal, message))
        }

        fun warn(message: String) {
            messageLog.add(Message(LogLevel.Warning, message))
        }

        fun error(message: String) {
            messageLog.add(Message(LogLevel.Error, message))
        }
    }
    
    private fun fail(message: String): Nothing = throw AssertionError(message)
    private fun assertTrue(message: String, condition: Boolean) { if (!condition) fail(message) }
    private fun assertNotNull(message: String, value: Any?) { if (value == null) fail(message) }

    class TestResultList(val results: List<SearchResponse>) : TestResult(true)
    class TestResultLoad(val extractorData: String, val shouldLoadLinks: Boolean) : TestResult(true)

    class TestResultProvider(
        success: Boolean,
        val log: List<Logger.Message>,
        val exception: Throwable?,
        val durationMs: Long = 0L,
        val failedStage: String? = null
    ) : TestResult(success)

    @Throws(AssertionError::class, CancellationException::class)
    suspend fun testHomepage(
        api: MainAPI,
        logger: Logger
    ): TestResult {
        if (api.hasMainPage) {
            try {
                val f = api.mainPage.first()
                val homepage =
                    api.getMainPage(1, MainPageRequest(f.name, f.data, f.horizontalImages))
                when {
                    homepage == null -> {
                        logger.error("Provider ${api.name} did not correctly load homepage!")
                    }

                    homepage.items.isEmpty() -> {
                        logger.warn("Provider ${api.name} does not contain any homepage rows!")
                    }

                    homepage.items.any { it.list.isEmpty() } -> {
                        logger.warn("Provider ${api.name} does not have any items in a homepage row!")
                    }
                }
                val homePageList = homepage?.items?.flatMap { it.list } ?: emptyList()
                return TestResultList(homePageList)
            } catch (e: Throwable) {
                when (e) {
                    is NotImplementedError -> {
                        fail("Provider marked as hasMainPage, while in reality is has not been implemented")
                    }

                    is CancellationException -> {
                        throw e
                    }

                    else -> {
                        e.message?.let { logger.warn("Exception thrown when loading homepage: \"$it\"") }
                    }
                }
            }
        }
        return TestResult.Pass
    }

    @Throws(AssertionError::class, CancellationException::class)
    private suspend fun testSearch(
        api: MainAPI,
        testQueries: List<String>,
        logger: Logger,
    ): TestResult {
        val searchResults = testQueries.firstNotNullOfOrNull { query ->
            try {
                logger.log("Searching for: $query")
                api.search(query, 1)?.items?.takeIf { it.isNotEmpty() }
            } catch (e: Throwable) {
                if (e is NotImplementedError) {
                    fail("Provider has not implemented search()")
                } else if (e is CancellationException) {
                    throw e
                }
                logError(e)
                null
            }
        }

        return if (searchResults.isNullOrEmpty()) {
            fail("Api ${api.name} did not return any search responses")
            TestResult.Fail // Should not be reached
        } else {
            TestResultList(searchResults)
        }
    }


    @Throws(AssertionError::class, CancellationException::class)
    private suspend fun testLoad(
        api: MainAPI,
        result: SearchResponse,
        logger: Logger
    ): TestResult {
        try {
            if (result.apiName != api.name) {
                logger.warn("Wrong apiName on SearchResponse: ${api.name} != ${result.apiName}")
            }

            val loadResponse = api.load(result.url)

            if (loadResponse == null) {
                logger.error("Returned null loadResponse on ${result.url} on ${api.name}")
                return TestResult.Fail
            }

            if (loadResponse.apiName != api.name) {
                logger.warn("Wrong apiName on LoadResponse: ${api.name} != ${loadResponse.apiName}")
            }

            if (!api.supportedTypes.contains(loadResponse.type)) {
                logger.warn("Api ${api.name} on load does not contain any of the supportedTypes: ${loadResponse.type}")
            }

            val url = when (loadResponse) {
                is AnimeLoadResponse -> {
                    val gotNoEpisodes =
                        loadResponse.episodes.keys.isEmpty() || loadResponse.episodes.keys.any { loadResponse.episodes[it].isNullOrEmpty() }

                    if (gotNoEpisodes) {
                        logger.error("Api ${api.name} got no episodes on ${loadResponse.url}")
                        return TestResult.Fail
                    }

                    (loadResponse.episodes[loadResponse.episodes.keys.firstOrNull()])?.firstOrNull()?.data
                }

                is MovieLoadResponse -> {
                    val gotNoEpisodes = loadResponse.dataUrl.isBlank()
                    if (gotNoEpisodes) {
                        logger.error("Api ${api.name} got no movie on ${loadResponse.url}")
                        return TestResult.Fail
                    }

                    loadResponse.dataUrl
                }

                is TvSeriesLoadResponse -> {
                    val gotNoEpisodes = loadResponse.episodes.isEmpty()
                    if (gotNoEpisodes) {
                        logger.error("Api ${api.name} got no episodes on ${loadResponse.url}")
                        return TestResult.Fail
                    }
                    loadResponse.episodes.firstOrNull()?.data
                }

                is LiveStreamLoadResponse -> {
                    loadResponse.dataUrl
                }

                else -> {
                    logger.error("Unknown load response: ${loadResponse::class.qualifiedName}")
                    return TestResult.Fail
                }
            } ?: return TestResult.Fail

            return TestResultLoad(url, loadResponse.type != TvType.CustomMedia)

//            val loadTest = testLoadResponse(api, load, logger)
//            if (loadTest is TestResultLoad) {
//                testLinkLoading(api, loadTest.extractorData, logger).success
//            } else {
//                false
//            }
//            if (!validResults) {
//                logger("Api ${api.name} did not load on the first search results: ${smallSearchResults.map { it.name }}")
//            }

//            return TestResult(validResults)
        } catch (e: Throwable) {
            if (e is NotImplementedError) {
                fail("Provider has not implemented load()")
            }
            throw e
        }
    }

    @Throws(AssertionError::class, CancellationException::class)
    private suspend fun testLinkLoading(
        api: MainAPI,
        url: String?,
        logger: Logger
    ): TestResult {
        assertNotNull("Api ${api.name} has invalid url on episode", url)
        if (url == null) return TestResult.Fail // Should never trigger

        var linksLoaded = 0
        try {
            val success = api.loadLinks(url, false, {}) { link ->
                logger.log("Video loaded: ${link.name}")
                assertTrue(
                    "Api ${api.name} returns link with invalid url ${link.url}",
                    link.url.length > 4
                )
                linksLoaded++
            }
            if (success) {
                logger.log("Links loaded: $linksLoaded")
                return TestResult(linksLoaded > 0)
            } else {
                fail("Api ${api.name} returns false on loadLinks() with $linksLoaded links loaded")
            }
        } catch (e: Throwable) {
            when (e) {
                is NotImplementedError -> {
                    fail("Provider has not implemented loadLinks()")
                }

                else -> {
                    logger.error("Failed link loading on ${api.name} using data: $url")
                    throw e
                }
            }
        }
        return TestResult.Pass
    }

    private const val MAX_CONCURRENT_PROVIDER_TESTS = 3
    private const val PROVIDER_TEST_TIMEOUT_MS = 45_000L
    private val providerTestSemaphore = Semaphore(MAX_CONCURRENT_PROVIDER_TESTS)

    fun getDeferredProviderTests(
        scope: CoroutineScope,
        providers: Array<MainAPI>,
        callback: (MainAPI, TestResultProvider) -> Unit
    ) {
        providers.forEach { api ->
            scope.launch {
                val logger = Logger()
                var stage = "homepage"
                var testStartedAt = 0L

                val result = try {
                    // Avoid issuing requests to every installed provider at once.
                    providerTestSemaphore.withPermit {
                        testStartedAt = SystemClock.elapsedRealtime()
                        val passed = withTimeout(PROVIDER_TEST_TIMEOUT_MS) {
                            logger.log("Trying ${api.name}")

                            stage = "homepage"
                            val homepage = testHomepage(api, logger)
                            assertTrue("Homepage failed to load", homepage.success)
                            val homePageList = (homepage as? TestResultList)?.results ?: emptyList()

                            stage = "search"
                            val searchQueries =
                                // Use homepage titles where available; generic terms are a fallback.
                                (homePageList.shuffled(Random).take(3).map { it.name.split(" ").first() } +
                                        listOf("over", "iron", "guy")).take(3)

                            val searchResults = testSearch(api, searchQueries, logger)
                            assertTrue("Failed to get search results", searchResults.success)
                            searchResults as TestResultList

                            // Try up to three candidates. One broken title should not fail an otherwise
                            // usable provider when another candidate can be loaded.
                            var candidatePassed = false
                            var lastCandidateFailedStage = "content"
                            for (searchResponse in searchResults.results.take(3)) {
                                logger.log("Testing search result: ${searchResponse.url}")
                                try {
                                    stage = "content"
                                    val loadResponse = testLoad(api, searchResponse, logger)
                                    val loadResult = loadResponse as? TestResultLoad
                                    if (loadResult == null) {
                                        lastCandidateFailedStage = "content"
                                        continue
                                    }

                                    if (loadResult.shouldLoadLinks) {
                                        stage = "links"
                                        if (!testLinkLoading(api, loadResult.extractorData, logger).success) {
                                            lastCandidateFailedStage = "links"
                                            continue
                                        }
                                    } else {
                                        logger.log("Skipping link loading test for custom media")
                                    }

                                    candidatePassed = true
                                    break
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Throwable) {
                                    lastCandidateFailedStage = stage
                                    logger.warn(
                                        "Skipping candidate after $stage failure: ${e.message ?: e::class.simpleName}"
                                    )
                                }
                            }

                            if (candidatePassed) {
                                stage = "complete"
                                logger.log("Provider ${api.name} passed diagnostic checks")
                                true
                            } else {
                                stage = lastCandidateFailedStage
                                logger.error("No tested result passed content and link checks")
                                false
                            }
                        }

                        TestResultProvider(
                            passed,
                            logger.getRawLog(),
                            null,
                            (SystemClock.elapsedRealtime() - testStartedAt).coerceAtLeast(0L),
                            stage
                        )
                    }
                } catch (e: TimeoutCancellationException) {
                    val elapsed = if (testStartedAt > 0L) {
                        (SystemClock.elapsedRealtime() - testStartedAt).coerceAtLeast(0L)
                    } else {
                        PROVIDER_TEST_TIMEOUT_MS
                    }
                    logger.error("Provider test timed out during $stage after ${elapsed} ms")
                    TestResultProvider(false, logger.getRawLog(), e, elapsed, stage)
                } catch (e: CancellationException) {
                    // Stop really stops the test; it must not be turned into a provider failure.
                    throw e
                } catch (e: Throwable) {
                    val elapsed = if (testStartedAt > 0L) {
                        (SystemClock.elapsedRealtime() - testStartedAt).coerceAtLeast(0L)
                    } else {
                        0L
                    }
                    logger.error("Provider test failed during $stage: ${e.message ?: e::class.simpleName}")
                    TestResultProvider(false, logger.getRawLog(), e, elapsed, stage)
                }

                callback.invoke(api, result)
            }
        }
    }
}
