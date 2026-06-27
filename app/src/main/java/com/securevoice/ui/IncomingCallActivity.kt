package com.securevoice.ui

import android.content.Context
import android.content.Intent
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.securevoice.R
import com.securevoice.security.SecurityUtils
import com.securevoice.signaling.CallRequest

class IncomingCallActivity : AppCompatActivity() {

    private var ringtone: Ringtone? = null
    private var vibrator: Vibrator? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        // Security: prevent screenshots of incoming call screen
        SecurityUtils.applyScreenshotPrevention(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_incoming_call)

        val callId = intent.getStringExtra("call_id") ?: ""
        val callerId = intent.getStringExtra("caller_id") ?: "Unknown"
        val callerIp = intent.getStringExtra("caller_ip") ?: ""
        val port = intent.getIntExtra("port", 5004)
        val saltBase64 = intent.getStringExtra("salt_base64") ?: ""

        // Display caller info
        findViewById<TextView>(R.id.incoming_caller_id).text = callerId
        findViewById<TextView>(R.id.incoming_fingerprint).text = "Verify passphrase with caller"

        // Start ringing
        startRinging()

        // Accept button
        findViewById<MaterialButton>(R.id.btn_accept_call).setOnClickListener {
            stopRinging()

            val callRequest = CallRequest(
                callId = callId,
                callerId = callerId,
                callerIp = callerIp,
                port = port,
                saltBase64 = saltBase64,
                status = CallRequest.STATUS_RINGING
            )

            // Get passphrase from prefs (set in dialer)
            val prefs = getSharedPreferences("securevoice_call", MODE_PRIVATE)
            val passphrase = prefs.getString("last_passphrase", "") ?: ""

            // Use the MainActivity's CallManager if available
            val mainActivity = MainActivityRef.activity
            if (mainActivity != null) {
                mainActivity.callManager.setPassphrase(passphrase)
                mainActivity.callManager.acceptIncomingCall(callRequest)
            }

            // Launch active call screen
            val intent = Intent(this, ActiveCallActivity::class.java).apply {
                putExtra("peer_id", callerId)
                putExtra("is_outgoing", false)
            }
            startActivity(intent)
            finish()
        }

        // Reject button
        findViewById<MaterialButton>(R.id.btn_reject_call).setOnClickListener {
            stopRinging()
            val mainActivity = MainActivityRef.activity
            mainActivity?.callManager?.rejectIncomingCall(callId)
            finish()
        }
    }

    private fun startRinging() {
        // Play default ringtone
        try {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ringtone = RingtoneManager.getRingtone(this, uri)
            ringtone?.play()
        } catch (_: Exception) {}

        // Vibrate
        try {
            vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            val pattern = longArrayOf(0, 500, 200, 500)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator?.vibrate(VibrationEffect.createWaveform(pattern, 0))
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(pattern, 0)
            }
        } catch (_: Exception) {}
    }

    private fun stopRinging() {
        ringtone?.stop()
        ringtone = null
        vibrator?.cancel()
        vibrator = null
    }

    override fun onDestroy() {
        stopRinging()
        super.onDestroy()
    }
}

/**
 * Simple static reference to MainActivity so IncomingCallActivity can
 * access the CallManager. In production, use a Service or ViewModel.
 */
object MainActivityRef {
    var activity: MainActivity? = null
}
