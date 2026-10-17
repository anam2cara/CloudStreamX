package com.lagradost.cloudstream3.utils

import com.lagradost.cloudstream3.utils.AppUtils.parseJson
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
}
