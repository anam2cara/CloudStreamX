package com.lagradost.cloudstream3.ui.player

import org.junit.Assert.assertFalse
import org.junit.Test

class PlaybackHealthTrackerSanitizationTest {
    @Test
    fun `redacts non HTTP media URI schemes from error summaries`() {
        val rawMessage = "Failed rtmp://cdn.example/live/master.m3u8?token=secret-token " +
            "magnet:?xt=urn:btih:0123456789ABCDEF file:///data/user/0/app/private.m3u8"
        val summary = PlaybackHealthTracker.safeErrorSummary(IllegalStateException(rawMessage)).orEmpty()

        assertFalse(summary.contains("rtmp://"))
        assertFalse(summary.contains("cdn.example"))
        assertFalse(summary.contains("magnet:?"))
        assertFalse(summary.contains("0123456789ABCDEF"))
        assertFalse(summary.contains("file:///"))
        assertFalse(summary.contains("/data/user/0"))
        assertFalse(summary.contains("secret-token"))
    }
}