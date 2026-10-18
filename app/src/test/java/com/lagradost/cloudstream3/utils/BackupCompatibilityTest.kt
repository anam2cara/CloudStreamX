package com.lagradost.cloudstream3.utils

import com.lagradost.cloudstream3.utils.AppUtils.parseJson
import com.lagradost.cloudstream3.utils.AppUtils.toJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupCompatibilityTest {
    @Test
    fun legacyPlaintextBackupUsesSafeDefaults() {
        val legacy = """
            {
              "datastore": {
                "_Bool": {"example": true},
                "_Int": null,
                "_String": {"value": "legacy"},
                "_Float": null,
                "_Long": null,
                "_StringSet": null
              },
              "settings": {
                "_Bool": null,
                "_Int": null,
                "_String": null,
                "_Float": null,
                "_Long": null,
                "_StringSet": null
              }
            }
        """.trimIndent()

        val parsed = parseJson<BackupUtils.BackupFile>(legacy)

        assertEquals(1, parsed.version)
        assertFalse(parsed.containsSensitiveData)
        assertTrue(parsed.plugins.isEmpty())
        assertTrue(parsed.namedPreferences.isEmpty())
        assertEquals("legacy", parsed.datastore.string?.get("value"))
    }

    @Test
    fun currentBackupVersionCanCarryPluginManifest() {
        val current = BackupUtils.BackupFile(
            datastore = BackupUtils.BackupVars(null, null, null, null, null, null),
            settings = BackupUtils.BackupVars(null, null, null, null, null, null),
            version = 2,
            containsSensitiveData = true,
            plugins = listOf(
                BackupUtils.BackupPlugin(
                    internalName = "Example",
                    pluginUrl = "https://example.invalid/plugin.cs3",
                    repositoryUrl = "https://example.invalid/repo.json",
                )
            ),
        )

        assertEquals(2, current.version)
        assertTrue(current.containsSensitiveData)
        assertEquals("Example", current.plugins.single().internalName)
    }
    @Test
    fun currentBackupRoundTripsNamedPluginPreferences() {
        val pluginPreferences = BackupUtils.BackupVars(
            bool = mapOf("enabled" to true),
            int = mapOf("page_size" to 12),
            string = mapOf(
                "addon_url" to "https://example.invalid/manifest.json",
                "login_credential" to "encrypted-test-value",
            ),
            float = null,
            long = null,
            stringSet = mapOf("providers" to setOf("one", "two")),
        )
        val backup = BackupUtils.BackupFile(
            datastore = BackupUtils.BackupVars(null, null, null, null, null, null),
            settings = BackupUtils.BackupVars(null, null, null, null, null, null),
            version = 3,
            containsSensitiveData = true,
            namedPreferences = mapOf("StremioX" to pluginPreferences),
        )

        val restored = parseJson<BackupUtils.BackupFile>(backup.toJson())
        val prefs = restored.namedPreferences.getValue("StremioX")

        assertEquals("https://example.invalid/manifest.json", prefs.string?.get("addon_url"))
        assertEquals("encrypted-test-value", prefs.string?.get("login_credential"))
        assertEquals(true, prefs.bool?.get("enabled"))
        assertEquals(12, prefs.int?.get("page_size"))
        assertEquals(setOf("one", "two"), prefs.stringSet?.get("providers"))
    }

}
