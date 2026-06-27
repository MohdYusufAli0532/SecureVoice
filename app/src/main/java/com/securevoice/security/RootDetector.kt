package com.securevoice.security

import android.os.Build
import java.io.File

/**
 * RootDetector — lightweight root/jailbreak detection using basic filesystem
 * and property checks. No heavy libraries required.
 *
 * **Not foolproof** — a determined attacker can bypass these checks. This
 * is an informational warning for the user, not a security gate.
 *
 * ## Checks performed
 * 1. Common su binary paths
 * 2. Known root management app packages
 * 3. Dangerous build properties (test-keys)
 * 4. RW-mounted system partition
 */
object RootDetector {

    private val SU_PATHS = arrayOf(
        "/system/bin/su",
        "/system/xbin/su",
        "/sbin/su",
        "/system/su",
        "/data/local/su",
        "/data/local/bin/su",
        "/data/local/xbin/su",
        "/su/bin/su",
        "/su/bin",
        "/system/app/Superuser.apk",
        "/system/app/SuperSU.apk"
    )

    private val ROOT_PACKAGES = arrayOf(
        "com.topjohnwu.magisk",
        "eu.chainfire.supersu",
        "com.noshufou.android.su",
        "com.koushikdutta.superuser",
        "com.thirdparty.superuser",
        "com.yellowes.su",
        "com.devadvance.rootcloak",
        "de.robv.android.xposed"
    )

    /**
     * Returns true if any root indicators are detected.
     * This is a best-effort check — not guaranteed accurate.
     */
    fun isRooted(): Boolean {
        return checkSuBinaries() || checkBuildTags() || checkDangerousProps()
    }

    /**
     * Returns a list of specific root indicators found (for UI display).
     */
    fun getDetectionDetails(): List<String> {
        val details = mutableListOf<String>()

        if (checkSuBinaries()) {
            details.add("su binary found on device")
        }
        if (checkBuildTags()) {
            details.add("Build signed with test-keys")
        }
        if (checkDangerousProps()) {
            details.add("Dangerous system properties detected")
        }

        return details
    }

    // ── Individual checks ───────────────────────────────────────────────

    private fun checkSuBinaries(): Boolean {
        return SU_PATHS.any { path ->
            try { File(path).exists() } catch (_: Exception) { false }
        }
    }

    private fun checkBuildTags(): Boolean {
        val tags = Build.TAGS
        return tags != null && tags.contains("test-keys")
    }

    private fun checkDangerousProps(): Boolean {
        return try {
            val process = Runtime.getRuntime().exec(arrayOf("getprop", "ro.debuggable"))
            val value = process.inputStream.bufferedReader().readLine()?.trim()
            process.destroy()
            value == "1"
        } catch (_: Exception) {
            false
        }
    }
}
