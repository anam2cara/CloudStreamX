package com.lagradost.cloudstream3.ui.player

import java.util.concurrent.atomic.AtomicLong

internal class PlaybackPlayerGeneration {
    private val current = AtomicLong(0L)

    fun advance(): Long = current.incrementAndGet()
    fun snapshot(): Long = current.get()

    fun isCurrent(generation: Long): Boolean =
        generation != 0L && current.get() == generation
}