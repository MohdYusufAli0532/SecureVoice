package com.securevoice.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.securevoice.R
import com.securevoice.crypto.KeyManager
import com.securevoice.network.UDPStreamManager
import kotlinx.coroutines.*

/**
 * IntegrationTestActivity — full encrypted VoIP call test UI.
 *
 * Combines all phases:
 *   - Phase 1: PBKDF2 key derivation from passphrase
 *   - Phase 2: Encrypt → Decrypt pipeline
 *   - Phase 3: UDP streaming
 *   - Phase 4: Alien mode when keys don't match
 *
 * ## UI Elements
 * - Passphrase input + key fingerprint
 * - Peer IP input
 * - **Call** button (starts both sender + receiver simultaneously)
 * - Big mode indicator: 🔒 ENCRYPTED (green) or 👽 ALIEN MODE (red)
 * - Mute toggle button
 * - Live stats
 *
 * ## Test Scenarios
 * 1. Both phones same passphrase → clear audio, green 🔒 ENCRYPTED
 * 2. Phone B wrong passphrase → alien garble on B, red 👽 ALIEN MODE
 * 3. Phone B no passphrase → alien garble on B, red 👽 ALIEN MODE
 */
class IntegrationTestActivity : AppCompatActivity(), UDPStreamManager.StatusListener {

    // ── Views ───────────────────────────────────────────────────────────
    private lateinit var passphraseInput: EditText
    private lateinit var peerIpInput: EditText
    private lateinit var portInput: EditText
    private lateinit var callButton: Button
    private lateinit var hangupButton: Button
    private lateinit var muteButton: Button
    private lateinit var statusText: TextView
    private lateinit var fingerprintText: TextView
    private lateinit var modeIndicator: TextView
    private lateinit var modeContainer: LinearLayout
    private lateinit var statsText: TextView

    // ── Stats updater ───────────────────────────────────────────────────
    private var statsJob: Job? = null
    private val uiScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    // ── Permission launcher ─────────────────────────────────────────────
    private var pendingAction: (() -> Unit)? = null

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            pendingAction?.invoke()
            pendingAction = null
        } else {
            updateStatus("⛔ Microphone permission denied")
            Toast.makeText(this, "Mic access is required for calls", Toast.LENGTH_LONG).show()
        }
    }

    // ── Lifecycle ───────────────────────────────────────────────────────

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_integration_test)

        // Bind views
        passphraseInput = findViewById(R.id.integration_passphrase_input)
        peerIpInput     = findViewById(R.id.integration_peer_ip_input)
        portInput       = findViewById(R.id.integration_port_input)
        callButton      = findViewById(R.id.btn_call)
        hangupButton    = findViewById(R.id.btn_hangup)
        muteButton      = findViewById(R.id.btn_mute)
        statusText      = findViewById(R.id.integration_status_text)
        fingerprintText = findViewById(R.id.integration_fingerprint_text)
        modeIndicator   = findViewById(R.id.mode_indicator_text)
        modeContainer   = findViewById(R.id.mode_indicator_container)
        statsText       = findViewById(R.id.integration_stats_text)

        UDPStreamManager.statusListener = this

        // Defaults
        portInput.setText(UDPStreamManager.DEFAULT_PORT.toString())

        // ── Call button ─────────────────────────────────────────────────
        callButton.setOnClickListener {
            val peerIp = peerIpInput.text.toString().trim()
            if (peerIp.isEmpty()) { peerIpInput.error = "Enter peer IP"; return@setOnClickListener }

            val portStr = portInput.text.toString().trim()
            val port = portStr.toIntOrNull()
            if (port == null || port !in 1..65535) {
                portInput.error = "Invalid port"; return@setOnClickListener
            }

            withMicPermission {
                startCall(peerIp, port)
            }
        }

        // ── Hang up button ──────────────────────────────────────────────
        hangupButton.setOnClickListener {
            UDPStreamManager.stop()
            stopStatsUpdater()
            setIdleState()
        }

        // ── Mute button ─────────────────────────────────────────────────
        muteButton.setOnClickListener {
            val nowMuted = !UDPStreamManager.isMuted()
            UDPStreamManager.setMuted(nowMuted)
            muteButton.text = if (nowMuted) "🔇 Unmute" else "🎤 Mute"
            muteButton.setBackgroundResource(
                if (nowMuted) R.drawable.btn_stop_background
                else R.drawable.btn_mute_background
            )
        }

        setIdleState()
    }

    override fun onDestroy() {
        super.onDestroy()
        UDPStreamManager.statusListener = null
        stopStatsUpdater()
        uiScope.cancel()
        if (UDPStreamManager.isSending() || UDPStreamManager.isReceiving()) {
            UDPStreamManager.stop()
        }
    }

    // ── Call logic ──────────────────────────────────────────────────────

    private fun startCall(peerIp: String, port: Int) {
        val passphrase = passphraseInput.text.toString().trim()

        updateStatus("Deriving key…")

        // PBKDF2 is slow — derive on background thread
        uiScope.launch {
            val key = if (passphrase.isNotEmpty()) {
                withContext(Dispatchers.Default) {
                    val salt = KeyManager.generateSalt()
                    KeyManager.deriveKey(passphrase, salt)
                }
            } else {
                null  // No passphrase = no encryption (will trigger alien on receiver)
            }

            // Show fingerprint
            if (key != null) {
                val fp = KeyManager.keyFingerprint(key)
                fingerprintText.text = "🔑 Key: $fp"
                fingerprintText.visibility = View.VISIBLE
            } else {
                fingerprintText.text = "⚠️ No key — alien mode will trigger on receiver"
                fingerprintText.visibility = View.VISIBLE
            }

            try {
                // Start both sender and receiver simultaneously
                // (full-duplex call)
                UDPStreamManager.startSending(peerIp, port, key)
                UDPStreamManager.startReceiving(port, key)

                setInCallState()
                setModeUnknown()
                startStatsUpdater()
            } catch (e: Exception) {
                updateStatus("❌ ${e.message}")
                setIdleState()
            }
        }
    }

    // ── StatusListener callbacks ────────────────────────────────────────

    override fun onStatusChanged(status: String) {
        runOnUiThread { updateStatus(status) }
    }

    override fun onError(message: String) {
        runOnUiThread {
            updateStatus("❌ $message")
            stopStatsUpdater()
            setIdleState()
        }
    }

    override fun onDecryptModeChanged(mode: UDPStreamManager.DecryptMode) {
        runOnUiThread {
            when (mode) {
                UDPStreamManager.DecryptMode.ENCRYPTED -> setModeEncrypted()
                UDPStreamManager.DecryptMode.ALIEN -> setModeAlien()
                UDPStreamManager.DecryptMode.UNKNOWN -> setModeUnknown()
            }
        }
    }

    // ── Permission helper ───────────────────────────────────────────────

    private fun withMicPermission(action: () -> Unit) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            == PackageManager.PERMISSION_GRANTED
        ) {
            action()
        } else {
            pendingAction = action
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    // ── Stats updater ───────────────────────────────────────────────────

    private fun startStatsUpdater() {
        stopStatsUpdater()
        statsJob = uiScope.launch {
            while (isActive) {
                val sent = UDPStreamManager.packetsSent.get()
                val recv = UDPStreamManager.packetsReceived.get()
                val ok   = UDPStreamManager.decryptSuccessCount.get()
                val fail = UDPStreamManager.decryptFailCount.get()
                statsText.text = "📊 Sent: $sent  Recv: $recv  ✅$ok  ❌$fail"
                delay(500)
            }
        }
    }

    private fun stopStatsUpdater() {
        statsJob?.cancel()
        statsJob = null
    }

    // ── Mode indicator UI ───────────────────────────────────────────────

    private fun setModeEncrypted() {
        modeIndicator.text = "🔒 ENCRYPTED"
        modeIndicator.setTextColor(Color.parseColor("#3FB950"))
        val bg = modeContainer.background as? GradientDrawable
        bg?.setStroke(3, Color.parseColor("#238636"))
        bg?.setColor(Color.parseColor("#0D2818"))
        updateStatus("In call — secure")
    }

    private fun setModeAlien() {
        modeIndicator.text = "👽 ALIEN MODE"
        modeIndicator.setTextColor(Color.parseColor("#F85149"))
        val bg = modeContainer.background as? GradientDrawable
        bg?.setStroke(3, Color.parseColor("#DA3633"))
        bg?.setColor(Color.parseColor("#2D1214"))
        updateStatus("In call — WRONG KEY!")
    }

    private fun setModeUnknown() {
        modeIndicator.text = "⏳ Waiting…"
        modeIndicator.setTextColor(Color.parseColor("#8B949E"))
        val bg = modeContainer.background as? GradientDrawable
        bg?.setStroke(3, Color.parseColor("#30363D"))
        bg?.setColor(Color.parseColor("#161B22"))
    }

    // ── UI state helpers ────────────────────────────────────────────────

    private fun updateStatus(status: String) {
        statusText.text = status
    }

    private fun setInCallState() {
        callButton.isEnabled = false
        hangupButton.isEnabled = true
        muteButton.isEnabled = true
        muteButton.text = "🎤 Mute"
        muteButton.setBackgroundResource(R.drawable.btn_mute_background)
        passphraseInput.isEnabled = false
        peerIpInput.isEnabled = false
        portInput.isEnabled = false
        modeContainer.visibility = View.VISIBLE
        updateStatus("Connecting…")
    }

    private fun setIdleState() {
        callButton.isEnabled = true
        hangupButton.isEnabled = false
        muteButton.isEnabled = false
        passphraseInput.isEnabled = true
        peerIpInput.isEnabled = true
        portInput.isEnabled = true
        modeContainer.visibility = View.GONE
        fingerprintText.visibility = View.GONE
        updateStatus("Ready")
        statsText.text = ""
    }
}
