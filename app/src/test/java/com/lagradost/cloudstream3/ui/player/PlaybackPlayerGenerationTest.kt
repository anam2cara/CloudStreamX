package com.lagradost.cloudstream3.ui.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackPlayerGenerationTest {

    @Test
    fun initialZeroIsNotCurrent() {
        val generation = PlaybackPlayerGeneration()
        assertFalse(generation.isCurrent(0L))
    }

    @Test
    fun newlyIssuedGenerationIsCurrent() {
        val generation = PlaybackPlayerGeneration()
        val current = generation.advance()

        assertTrue(generation.isCurrent(current))
    }

    @Test
    fun advancingInvalidatesPreviousGeneration() {
        val generation = PlaybackPlayerGeneration()

        val first = generation.advance()
        val second = generation.advance()

        assertFalse(generation.isCurrent(first))
        assertTrue(generation.isCurrent(second))
        assertTrue(second > first)
    }

    @Test
    fun multipleAdvancesInvalidateAllOlderGenerations() {
        val generation = PlaybackPlayerGeneration()

        val first = generation.advance()
        val second = generation.advance()
        val third = generation.advance()

        assertFalse(generation.isCurrent(first))
        assertFalse(generation.isCurrent(second))
        assertTrue(generation.isCurrent(third))
    }
    @Test
    fun capturedGenerationIsInvalidatedAfterLifecycleAdvance() {
        val generation = PlaybackPlayerGeneration()
        val captured = generation.advance()

        assertTrue(generation.isCurrent(captured))
        generation.advance()
        assertFalse(generation.isCurrent(captured))
        assertTrue(generation.isCurrent(generation.snapshot()))
    }
}