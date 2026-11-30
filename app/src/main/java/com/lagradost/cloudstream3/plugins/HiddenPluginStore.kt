package com.lagradost.cloudstream3.plugins

import android.content.Context

object HiddenPluginStore {
    private const val PREFS = "cloudstream_hidden_plugins"
    private const val KEY = "hidden_entries"
    private const val SEPARATOR = "\u001F"

    private fun preferences(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun entry(repositoryUrl: String, internalName: String) =
        "$repositoryUrl$SEPARATOR$internalName"

    fun isHidden(context: Context, repositoryUrl: String, internalName: String): Boolean {
        return preferences(context).getStringSet(KEY, emptySet())
            ?.contains(entry(repositoryUrl, internalName)) == true
    }

    fun hide(context: Context, repositoryUrl: String, internalName: String): Boolean {
        val prefs = preferences(context)
        val entries = prefs.getStringSet(KEY, emptySet()).orEmpty().toMutableSet()

        if (!entries.add(entry(repositoryUrl, internalName))) return true

        return prefs.edit().putStringSet(KEY, entries).commit()
    }

    fun unhide(context: Context, repositoryUrl: String, internalName: String) {
        val prefs = preferences(context)
        val entries = prefs.getStringSet(KEY, emptySet()).orEmpty().toMutableSet()

        if (entries.remove(entry(repositoryUrl, internalName))) {
            prefs.edit().putStringSet(KEY, entries).commit()
        }
    }

    fun restoreRepository(context: Context, repositoryUrl: String): Int {
        val prefs = preferences(context)
        val entries = prefs.getStringSet(KEY, emptySet()).orEmpty().toMutableSet()

        val remaining = entries.filterNot {
            it.substringBefore(SEPARATOR) == repositoryUrl
        }.toSet()

        val restored = entries.size - remaining.size

        if (restored > 0 &&
            !prefs.edit().putStringSet(KEY, remaining).commit()
        ) return 0

        return restored
    }
}
