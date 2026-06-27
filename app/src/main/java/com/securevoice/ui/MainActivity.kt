package com.securevoice.ui

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.navigation.fragment.NavHostFragment
import androidx.navigation.ui.setupWithNavController
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.securevoice.R
import com.securevoice.security.RootDetector
import com.securevoice.security.SecurityUtils
import com.securevoice.signaling.CallManager
import com.securevoice.signaling.CallRequest

/**
 * MainActivity — hosts the bottom navigation with 3 tabs:
 * Dialer, Keys, and Settings.
 *
 * Also registers the device with Firebase and listens for incoming calls.
 */
class MainActivity : AppCompatActivity(), CallManager.CallStateListener {

    lateinit var callManager: CallManager
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        // Security: prevent screenshots and screen recording
        SecurityUtils.applyScreenshotPrevention(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // Root detection warning (one-time per session)
        if (savedInstanceState == null && RootDetector.isRooted()) {
            val details = RootDetector.getDetectionDetails().joinToString("\n• ", prefix = "• ")
            MaterialAlertDialogBuilder(this)
                .setTitle("⚠️ Security Warning")
                .setMessage(
                    "This device appears to be rooted. Root access can compromise " +
                    "the security of your encrypted calls.\n\n" +
                    "Detected:\n$details\n\n" +
                    "SecureVoice will still work, but a rooted device is a higher-risk environment."
                )
                .setPositiveButton("I Understand", null)
                .setCancelable(true)
                .show()
        }

        // Set up navigation
        val navHostFragment = supportFragmentManager
            .findFragmentById(R.id.nav_host_container) as NavHostFragment
        val navController = navHostFragment.navController

        val bottomNav = findViewById<BottomNavigationView>(R.id.bottom_nav)
        bottomNav.setupWithNavController(navController)

        // Initialize CallManager
        callManager = CallManager(this)
        callManager.callStateListener = this
        callManager.register()

        MainActivityRef.activity = this
    }

    override fun onDestroy() {
        MainActivityRef.activity = null
        callManager.destroy()
        super.onDestroy()
    }

    // ── CallManager.CallStateListener ────────────────────────────────

    override fun onCallState(state: CallManager.CallState, message: String) {
        when (state) {
            CallManager.CallState.RINGING -> {
                // Outgoing call ringing — launch ActiveCallActivity
                val intent = Intent(this, ActiveCallActivity::class.java).apply {
                    putExtra("peer_id", message.removePrefix("Calling ").removeSuffix("…"))
                    putExtra("is_outgoing", true)
                }
                startActivity(intent)
            }
            CallManager.CallState.ENDED -> {
                // Call ended — nothing to do here, ActiveCallActivity handles it
            }
            else -> { /* handled by ActiveCallActivity */ }
        }
    }

    override fun onIncomingCall(callRequest: CallRequest) {
        val intent = Intent(this, IncomingCallActivity::class.java).apply {
            putExtra("call_id", callRequest.callId)
            putExtra("caller_id", callRequest.callerId)
            putExtra("caller_ip", callRequest.callerIp)
            putExtra("port", callRequest.port)
            putExtra("salt_base64", callRequest.saltBase64)
        }
        startActivity(intent)
    }

    override fun onError(message: String) {
        // Errors shown via Toast or Snackbar
        com.google.android.material.snackbar.Snackbar.make(
            findViewById(R.id.nav_host_container), message,
            com.google.android.material.snackbar.Snackbar.LENGTH_LONG
        ).show()
    }
}
