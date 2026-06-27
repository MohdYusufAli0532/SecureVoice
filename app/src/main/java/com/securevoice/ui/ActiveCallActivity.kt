package com.securevoice.ui

import android.content.Context
import android.graphics.Color
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.card.MaterialCardView
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.securevoice.R
import com.securevoice.network.UDPStreamManager
import com.securevoice.security.SecurityUtils
import com.securevoice.signaling.CallManager

class ActiveCallActivity : AppCompatActivity(), UDPStreamManager.StatusListener {

    private lateinit var peerIdText: TextView
    private lateinit var durationText: TextView
    private lateinit var statusBadge: MaterialCardView
    private lateinit var badgeText: TextView
    private lateinit var fingerprintText: TextView
    private lateinit var fabMute: FloatingActionButton
    private lateinit var fabEndCall: FloatingActionButton
    private lateinit var fabSpeaker: FloatingActionButton
    private lateinit var labelMute: TextView
    private lateinit var labelSpeaker: TextView

    private val handler = Handler(Looper.getMainLooper())
    private var callStartTime = 0L
    private var isMuted = false
    private var isSpeakerOn = false

    private val durationUpdater = object : Runnable {
        override fun run() {
            if (callStartTime > 0) {
                val elapsed = (System.currentTimeMillis() - callStartTime) / 1000
                val mins = elapsed / 60
                val secs = elapsed % 60
                durationText.text = String.format("%02d:%02d", mins, secs)
            }
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Security: prevent screenshots of active call screen
        SecurityUtils.applyScreenshotPrevention(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_active_call)

        peerIdText = findViewById(R.id.call_peer_id)
        durationText = findViewById(R.id.call_duration)
        statusBadge = findViewById(R.id.card_status_badge)
        badgeText = findViewById(R.id.badge_status_text)
        fingerprintText = findViewById(R.id.badge_fingerprint)
        fabMute = findViewById(R.id.fab_mute)
        fabEndCall = findViewById(R.id.fab_end_call)
        fabSpeaker = findViewById(R.id.fab_speaker)
        labelMute = findViewById(R.id.label_mute)
        labelSpeaker = findViewById(R.id.label_speaker)

        val peerId = intent.getStringExtra("peer_id") ?: "Unknown"
        peerIdText.text = peerId

        // Register as UDP listener for mode changes
        UDPStreamManager.statusListener = this

        // Start duration timer
        callStartTime = System.currentTimeMillis()
        handler.post(durationUpdater)

        // Mute toggle
        fabMute.setOnClickListener {
            isMuted = !isMuted
            UDPStreamManager.setMuted(isMuted)
            fabMute.setImageResource(if (isMuted) R.drawable.ic_mic_off else R.drawable.ic_mic)
            labelMute.text = if (isMuted) getString(R.string.btn_unmute) else getString(R.string.btn_mute)
            fabMute.backgroundTintList = android.content.res.ColorStateList.valueOf(
                if (isMuted) getColor(R.color.mute_active) else getColor(R.color.md_theme_dark_surfaceContainerHighest)
            )
        }

        // Speaker toggle
        fabSpeaker.setOnClickListener {
            isSpeakerOn = !isSpeakerOn
            val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            audioManager.isSpeakerphoneOn = isSpeakerOn
            labelSpeaker.text = if (isSpeakerOn) "Speaker On" else getString(R.string.btn_speaker)
            fabSpeaker.backgroundTintList = android.content.res.ColorStateList.valueOf(
                if (isSpeakerOn) getColor(R.color.secure_green) else getColor(R.color.md_theme_dark_surfaceContainerHighest)
            )
        }

        // End call
        fabEndCall.setOnClickListener {
            MainActivityRef.activity?.callManager?.endCall()
            finish()
        }

        // Set initial badge to connecting
        badgeText.text = getString(R.string.call_connecting)
    }

    // ── UDPStreamManager.StatusListener ──────────────────────────────

    override fun onStatusChanged(status: String) {
        runOnUiThread { /* status updates handled by badge */ }
    }

    override fun onError(message: String) {
        runOnUiThread {
            badgeText.text = "❌ $message"
        }
    }

    override fun onDecryptModeChanged(mode: UDPStreamManager.DecryptMode) {
        runOnUiThread {
            when (mode) {
                UDPStreamManager.DecryptMode.ENCRYPTED -> {
                    badgeText.text = getString(R.string.call_secure)
                    badgeText.setTextColor(getColor(R.color.secure_green_text))
                    statusBadge.setCardBackgroundColor(getColor(R.color.secure_green_surface))
                    statusBadge.strokeColor = getColor(R.color.secure_green)
                }
                UDPStreamManager.DecryptMode.ALIEN -> {
                    badgeText.text = getString(R.string.call_alien)
                    badgeText.setTextColor(getColor(R.color.alien_red_text))
                    statusBadge.setCardBackgroundColor(getColor(R.color.alien_red_surface))
                    statusBadge.strokeColor = getColor(R.color.alien_red)
                }
                else -> {}
            }
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(durationUpdater)
        UDPStreamManager.statusListener = null
        super.onDestroy()
    }
}
