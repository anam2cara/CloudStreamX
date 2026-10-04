package com.lagradost.cloudstream3.ui.settings

import android.content.Context

/**
 * CloudStreamX phone-only layout policy.
 *
 * TV/emulator layouts are intentionally retired. Keeping a single layout mode
 * removes a large amount of branching and prevents accidental TV/emulator UI
 * selection on Android phones.
 */
object Globals {
    var beneneCount = 0

    const val PHONE: Int = 0b001
    /** Retained only for source compatibility; never selected by the phone-only policy. */
    const val TV: Int = 0b010
    const val EMULATOR: Int = 0b100
    private var layoutId = PHONE

    fun Context.updateTv() {
        layoutId = PHONE
    }

    /** Returns true when the device is physically in landscape orientation. */
    fun isLandscape(): Boolean {
        val orientation = android.content.res.Resources.getSystem().configuration.orientation
        return orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    }

    fun isLayout(flags: Int): Boolean {
        return (layoutId and flags) != 0
    }
}
