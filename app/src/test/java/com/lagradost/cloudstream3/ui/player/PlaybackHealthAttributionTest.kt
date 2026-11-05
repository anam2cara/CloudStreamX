package com.lagradost.cloudstream3.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackHealthAttributionTest {

    @Test
    fun `provider plugin and extractor plugin remain separate`() {
        val record = PlaybackHealthRecord(
            id = "attribution-test",
            startedAtMs = 1L,
            providerName = "Provider A",
            serverName = "Server A",
            linkName = "1080p",
            quality = 1080,
            linkType = "M3U8",
            outcome = PlaybackHealthTracker.OUTCOME_PLAYING,
            sourcePlugin = "provider-plugin.cs3",
            extractorName = "Extractor A",
            extractorPlugin = "extractor-plugin.cs3"
        )

        assertEquals("provider-plugin.cs3", record.sourcePlugin)
        assertEquals("Extractor A", record.extractorName)
        assertEquals("extractor-plugin.cs3", record.extractorPlugin)
    }

    @Test
    fun `legacy record remains valid without extractor metadata`() {
        val record = PlaybackHealthRecord(
            id = "legacy-test",
            startedAtMs = 1L,
            providerName = "Provider A",
            serverName = "Server A",
            linkName = "1080p",
            quality = 1080,
            linkType = "M3U8",
            outcome = PlaybackHealthTracker.OUTCOME_STOPPED,
            sourcePlugin = "old-provider-plugin.cs3"
        )

        assertEquals("old-provider-plugin.cs3", record.sourcePlugin)
        assertNull(record.extractorName)
        assertNull(record.extractorPlugin)
    }
}