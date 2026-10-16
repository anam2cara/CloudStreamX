package com.lagradost.cloudstream3.ui.settings.extensions

import org.junit.Assert.assertEquals
import org.junit.Test

class ProviderHealthRulesTest {
    @Test
    fun successfulTestIsNotClassifiedAsFailure() {
        assertEquals(
            ProviderHealthRules.SUCCESS,
            ProviderHealthRules.classifyTestFailure(true, "HTTP 503 timeout")
        )
    }

    @Test
    fun connectionAndDnsFailuresAreExternal() {
        val diagnostics = listOf(
            "UnknownHostException: unable to resolve host",
            "SocketTimeoutException: Read timed out",
            "Connection reset by peer",
            "SSLHandshakeException"
        )

        diagnostics.forEach { message ->
            assertEquals(
                message,
                ProviderHealthRules.NETWORK_OR_SERVER,
                ProviderHealthRules.classifyTestFailure(false, message)
            )
        }
    }

    @Test
    fun httpAndAntiBotResponsesAreNotCountedAsProviderBugs() {
        val diagnostics = listOf(
            "HTTP 404 Not Found",
            "Response code 503",
            "429 Too Many Requests",
            "Cloudflare captcha",
            "Access denied"
        )

        diagnostics.forEach { message ->
            assertEquals(
                message,
                ProviderHealthRules.NETWORK_OR_SERVER,
                ProviderHealthRules.classifyTestFailure(false, message)
            )
        }
    }

    @Test
    fun providerContractFailuresRemainProviderFailures() {
        val diagnostics = listOf(
            "Provider has not implemented loadLinks()",
            "Provider did not return any search responses",
            "No tested result passed content and link checks"
        )

        diagnostics.forEach { message ->
            assertEquals(
                message,
                ProviderHealthRules.PROVIDER,
                ProviderHealthRules.classifyTestFailure(false, message)
            )
        }
    }
}
