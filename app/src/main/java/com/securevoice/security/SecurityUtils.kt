package com.securevoice.security

import android.app.Activity
import android.view.WindowManager

/**
 * SecurityUtils — applies device-level security hardening to Activities.
 */
object SecurityUtils {

    /**
     * Prevents screenshots and screen recording on this Activity by setting
     * FLAG_SECURE on the window. This blocks:
     * - Screenshots (power + volume down)
     * - Screen recording / casting
     * - App switcher thumbnails
     * - Accessibility service screen capture
     *
     * Call this in onCreate() BEFORE setContentView().
     */
    fun applyScreenshotPrevention(activity: Activity) {
        activity.window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )
    }

    /**
     * Zeros out a ByteArray in-place. Use for key material cleanup.
     */
    fun zeroize(data: ByteArray?) {
        data?.fill(0)
    }

    /**
     * Zeros out a CharArray in-place. Use for passphrase cleanup.
     */
    fun zeroize(data: CharArray?) {
        data?.fill('\u0000')
    }
}
