package com.lagradost.cloudstream3.ui.settings

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources

object Globals {
    var beneneCount = 0

    // Kept for source compatibility with older code paths. This build always uses PHONE.
    const val PHONE: Int = 0b001
    const val TV: Int = 0b010
    const val EMULATOR: Int = 0b100

    private var layoutId: Int = PHONE

    fun Context.updateTv() {
        // Phone-only private build. Ignore any stale layout preference.
        layoutId = PHONE
    }

    /** Returns true if the current orientation is landscape. */
    fun isLandscape(): Boolean =
        Resources.getSystem().configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    /** Returns true only for PHONE in this private build. */
    fun isLayout(flags: Int): Boolean {
        return (layoutId and flags) != 0
    }
}
