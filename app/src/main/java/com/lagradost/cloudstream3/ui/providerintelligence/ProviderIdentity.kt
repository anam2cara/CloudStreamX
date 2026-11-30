package com.lagradost.cloudstream3.ui.providerintelligence

import com.lagradost.cloudstream3.MainAPI

/**
 * Stable identity for a provider instance.
 * Name alone is not unique because cloned providers may share a class.
 */
data class ProviderIdentity(
    val providerClass: String,
    val pluginSource: String?,
    val name: String,
    val mainUrl: String,
    val language: String,
) {
    companion object {
        fun from(api: MainAPI): ProviderIdentity {
            return ProviderIdentity(
                providerClass = api::class.qualifiedName ?: api.javaClass.name,
                pluginSource = api.sourcePlugin?.trim()?.takeIf { it.isNotEmpty() },
                name = api.name.trim(),
                mainUrl = api.mainUrl.trim().trimEnd('/'),
                language = api.lang.trim().lowercase(),
            )
        }
    }
}