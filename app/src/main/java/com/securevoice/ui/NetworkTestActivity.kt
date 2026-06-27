package com.securevoice.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.securevoice.R
import com.securevoice.network.UDPStreamManager
import kotlinx.coroutines.*

/**
 * NetworkTestActivity — test UI for raw UDP audio streaming between two
 * devices on the same Wi-Fi network.
 *
 * ## Usage
 * - **Phone A (Receiver)**: enter local port → tap "Receive Audio"
 * - **Phone B (Sender)**: enter Phone A's IP + port → tap "Send Audio"
 * - Phone B speaks → Phone A hears the audio in real time over UDP.
 *
 * No encryption is used in this phase — audio travels as raw PCM.
 */
class NetworkTestActivity : AppCompatActivity(), UDPStreamManager.StatusListener {

    // ── Views ───────────────────────────────────────────────────────────
    private lateinit var peerIpInput: EditText
    private lateinit var peerPortInput: EditText
    private lateinit var localPortInput: EditText
    private lateinit var sendButton: Button
    private lateinit var receiveButton: Button
    private lateinit var stopButton: Button
    private lateinit var statusText: TextView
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
            Toast.makeText(this, "Mic access is required to send audio", Toast.LENGTH_LONG).show()
        }
    }

    // ── Lifecycle ───────────────────────────────────────────────────────

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_network_test)

        // Bind views
        peerIpInput   = findViewById(R.id.peer_ip_input)
        peerPortInput = findViewById(R.id.peer_port_input)
        localPortInput = findViewById(R.id.local_port_input)
        sendButton    = findViewById(R.id.btn_send)
        receiveButton = findViewById(R.id.btn_receive)
        stopButton    = findViewById(R.id.btn_stop_network)
        statusText    = findViewById(R.id.network_status_text)
        statsText     = findViewById(R.id.stats_text)

        UDPStreamManager.statusListener = this

        // Default port
        localPortInput.setText(UDPStreamManager.DEFAULT_PORT.toString())
        peerPortInput.setText(UDPStreamManager.DEFAULT_PORT.toString())

        // ── Send button ─────────────────────────────────────────────────
        sendButton.setOnClickListener {
            val ip = peerIpInput.text.toString().trim()
            val portStr = peerPortInput.text.toString().trim()

            if (ip.isEmpty()) { peerIpInput.error = "Enter peer IP"; return@setOnClickListener }
            val port = portStr.toIntOrNull()
            if (port == null || port !in 1..65535) {
                peerPortInput.error = "Invalid port"; return@setOnClickListener
            }

            // Need mic permission to capture audio
            withMicPermission {
                try {
                    UDPStreamManager.startSending(ip, port, key = null)
                    setButtonsForRunning("Sending")
                    startStatsUpdater()
                } catch (e: Exception) {
                    updateStatus("❌ ${e.message}")
                }
            }
        }

        // ── Receive button ──────────────────────────────────────────────
        receiveButton.setOnClickListener {
            val portStr = localPortInput.text.toString().trim()
            val port = portStr.toIntOrNull()
            if (port == null || port !in 1..65535) {
                localPortInput.error = "Invalid port"; return@setOnClickListener
            }

            try {
                UDPStreamManager.startReceiving(port, key = null)
                setButtonsForRunning("Receiving")
                startStatsUpdater()
            } catch (e: Exception) {
                updateStatus("❌ ${e.message}")
            }
        }

        // ── Stop button ─────────────────────────────────────────────────
        stopButton.setOnClickListener {
            UDPStreamManager.stop()
            stopStatsUpdater()
            setButtonsForStopped()
        }

        setButtonsForStopped()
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

    // ── StatusListener callbacks ────────────────────────────────────────

    override fun onStatusChanged(status: String) {
        runOnUiThread { updateStatus(status) }
    }

    override fun onError(message: String) {
        runOnUiThread {
            updateStatus("❌ $message")
            stopStatsUpdater()
            setButtonsForStopped()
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
                val drop = UDPStreamManager.packetsDropped.get()
                statsText.text = "📊 Sent: $sent  |  Recv: $recv  |  Dropped: $drop"
                delay(500)
            }
        }
    }

    private fun stopStatsUpdater() {
        statsJob?.cancel()
        statsJob = null
    }

    // ── UI helpers ──────────────────────────────────────────────────────

    private fun updateStatus(status: String) {
        statusText.text = status
    }

    private fun setButtonsForRunning(mode: String) {
        sendButton.isEnabled = false
        receiveButton.isEnabled = false
        stopButton.isEnabled = true
        peerIpInput.isEnabled = false
        peerPortInput.isEnabled = false
        localPortInput.isEnabled = false
        updateStatus("$mode…")
    }

    private fun setButtonsForStopped() {
        sendButton.isEnabled = true
        receiveButton.isEnabled = true
        stopButton.isEnabled = false
        peerIpInput.isEnabled = true
        peerPortInput.isEnabled = true
        localPortInput.isEnabled = true
        updateStatus("Ready")
        statsText.text = "📊 Sent: 0  |  Recv: 0  |  Dropped: 0"
    }
}
