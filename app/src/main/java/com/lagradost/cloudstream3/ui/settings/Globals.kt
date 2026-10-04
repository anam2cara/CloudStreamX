package com.lagradost.cloudstream3.ui.settings

/**
 * CloudStreamX phone-only runtime policy.
 *
 * The legacy TV/emulator constants remain temporarily for source compatibility,
 * but this policy never selects them on supported phone devices.
 */
object Globals {
    var beneneCount = 0

    const val PHONE: Int = 0b001
    const val TV: Int = 0b010
    const val EMULATOR: Int = 0b100

    private var layoutId = PHONE

    fun android.content.Context.updateTv() {
        layoutId = PHONE
    }

    fun isLandscape(): Boolean {
        val orientation = android.content.res.Resources.getSystem().configuration.orientation
        return orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    }

    fun isLayout(flags: Int): Boolean {
        return (layoutId and flags) != 0
    }
}