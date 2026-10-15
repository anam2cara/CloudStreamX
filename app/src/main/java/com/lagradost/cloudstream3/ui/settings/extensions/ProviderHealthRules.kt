package com.lagradost.cloudstream3.ui.settings.extensions

import java.util.Locale

/**
 * Conservative classification for provider diagnostics.
 *
 * Network, CDN, access-control, and HTTP failures should not count as evidence that the
 * provider implementation itself is broken.
 */
internal object ProviderHealthRules {
    const val SUCCESS = "success"
    const val NETWORK_OR_SERVER = "network_or_server"
    const val PROVIDER = "provider"

    fun classifyTestFailure(success: Boolean, diagnostics: String): String {
        if (success) return SUCCESS

        val text = diagnostics.lowercase(Locale.ROOT)
        val externalFailureSignals = listOf(
            "unknownhost",
            "sockettimeout",
            "connectexception",
            "sslhandshake",
            "timed out",
            "timeout",
            "failed to connect",
            "connection reset",
            "connection refused",
            "network is unreachable",
            "unable to resolve host",
            "couldn't resolve host",
            "dns",
            "http 4",
            "http 5",
            "http error",
            "response code 4",
            "response code 5",
            "status code 4",
            "status code 5",
            "404 not found",
            "403 forbidden",
            "429 too many requests",
            "rate limit",
            "too many requests",
            "forbidden",
            "access denied",
            "service unavailable",
            "bad gateway",
            "gateway timeout",
            "cloudflare",
            "captcha"
        )

        return if (externalFailureSignals.any { signal -> text.contains(signal) }) {
            NETWORK_OR_SERVER
        } else {
            PROVIDER
        }
    }
}
