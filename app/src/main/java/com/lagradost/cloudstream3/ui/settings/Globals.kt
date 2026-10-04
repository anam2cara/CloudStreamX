package com.lagradost.cloudstream3.ui.settings

/**
 * CloudStreamX phone-only layout policy.
 *
 * TV/emulator layout modes have been removed. The app now has one UI policy:
 * phone layout, with normal landscape adaptation handled independently.
 */
object Globals {
    var beneneCount = 0

    /** Single supported layout mode. */
    const val PHONE: Int = 0b001

    /** Returns true when the device is physically in landscape orientation. */
    fun isLandscape(): Boolean {
        val orientation = android.content.res.Resources.getSystem().configuration.orientation
        return orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    }
}