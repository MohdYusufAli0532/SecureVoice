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
import com.securevoice.audio.AudioPipelineManager
import com.securevoice.crypto.KeyManager

/**
 * LoopbackTestActivity — simple test UI for the encrypted audio loopback.
 *
 * The user enters a passphrase, taps **Start Loopback**, speaks into the mic,
 * and hears themselves back after the audio has been encrypted then decrypted
 * in real time. Tapping **Stop** ends the loopback.
 *
 * This activity also shows the derived key fingerprint so the user can
 * visually verify the key.
 */
class LoopbackTestActivity : AppCompatActivity(), AudioPipelineManager.StatusListener {

    // ── Views ───────────────────────────────────────────────────────────
    private lateinit var passphraseInput: EditText
    private lateinit var startButton: Button
    private lateinit var stopButton: Button
    private lateinit var statusText: TextView
    private lateinit var fingerprintText: TextView

    // ── Permission launcher ─────────────────────────────────────────────
    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            startLoopbackWithPassphrase()
        } else {
            updateStatus("⛔ Microphone permission denied")
            Toast.makeText(
                this,
                "SecureVoice needs microphone access to work",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    // ── Lifecycle ───────────────────────────────────────────────────────

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_loopback_test)

        // Bind views
        passphraseInput = findViewById(R.id.passphrase_input)
        startButton = findViewById(R.id.btn_start)
        stopButton = findViewById(R.id.btn_stop)
        statusText = findViewById(R.id.status_text)
        fingerprintText = findViewById(R.id.fingerprint_text)

        // Set up status listener
        AudioPipelineManager.statusListener = this

        // ── Button handlers ──────────────────────────────────────────────
        startButton.setOnClickListener {
            val passphrase = passphraseInput.text.toString().trim()
            if (passphrase.isEmpty()) {
                passphraseInput.error = "Enter a passphrase"
                return@setOnClickListener
            }

            // Check / request mic permission
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED
            ) {
                startLoopbackWithPassphrase()
            } else {
                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }

        stopButton.setOnClickListener {
            AudioPipelineManager.stopLoopback()
            setButtonsForStopped()
        }

        // Initial state
        setButtonsForStopped()
    }

    override fun onDestroy() {
        super.onDestroy()
        // Clean up if the activity is destroyed while loopback is running
        AudioPipelineManager.statusListener = null
        if (AudioPipelineManager.isRunning()) {
            AudioPipelineManager.stopLoopback()
        }
    }

    // ── Loopback start logic ────────────────────────────────────────────

    private fun startLoopbackWithPassphrase() {
        val passphrase = passphraseInput.text.toString().trim()
        if (passphrase.isEmpty()) return

        updateStatus("Deriving key...")

        // Derive key on a background thread (PBKDF2 is slow by design)
        Thread {
            try {
                val salt = KeyManager.generateSalt()
                val key = KeyManager.deriveKey(passphrase, salt)
                val fingerprint = KeyManager.keyFingerprint(key)

                runOnUiThread {
                    fingerprintText.text = "🔑 Key: $fingerprint"
                    setButtonsForRunning()
                }

                AudioPipelineManager.startLoopback(key)

            } catch (e: Exception) {
                runOnUiThread {
                    updateStatus("❌ Error: ${e.message}")
                    setButtonsForStopped()
                }
            }
        }.start()
    }

    // ── StatusListener callbacks (called on audio thread) ───────────────

    override fun onStatusChanged(status: String) {
        runOnUiThread { updateStatus(status) }
    }

    override fun onError(message: String) {
        runOnUiThread {
            updateStatus("❌ $message")
            setButtonsForStopped()
        }
    }

    // ── UI helpers ──────────────────────────────────────────────────────

    private fun updateStatus(status: String) {
        statusText.text = status
    }

    private fun setButtonsForRunning() {
        startButton.isEnabled = false
        stopButton.isEnabled = true
        passphraseInput.isEnabled = false
    }

    private fun setButtonsForStopped() {
        startButton.isEnabled = true
        stopButton.isEnabled = false
        passphraseInput.isEnabled = true
        updateStatus("Ready")
    }
}
