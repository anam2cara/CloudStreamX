package com.lagradost.cloudstream3.ui.player

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackHealthDestroyOutcomeTest {
    @Test
    fun `normal fragment removal is recorded as stopped`() {
        assertEquals(
            PlaybackHealthTracker.OUTCOME_STOPPED,
            playbackHealthOutcomeForDestroy(isRemoving = true, activityFinishing = false)
        )
    }

    @Test
    fun `finishing activity is recorded as stopped`() {
        assertEquals(
            PlaybackHealthTracker.OUTCOME_STOPPED,
            playbackHealthOutcomeForDestroy(isRemoving = false, activityFinishing = true)
        )
    }

    @Test
    fun `non-removal destruction remains interrupted`() {
        assertEquals(
            PlaybackHealthTracker.OUTCOME_INTERRUPTED,
            playbackHealthOutcomeForDestroy(isRemoving = false, activityFinishing = false)
        )
    }
}
