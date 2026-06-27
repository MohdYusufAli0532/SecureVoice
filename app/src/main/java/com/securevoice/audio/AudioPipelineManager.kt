package com.securevoice.audio

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.util.Log
import androidx.core.content.ContextCompat
import com.securevoice.crypto.AudioEncryptionManager
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.SecretKey

/**
 * AudioPipelineManager — real-time encrypted audio loopback for testing.
 *
 * Captures microphone audio via [AudioRecord], encrypts each 20 ms frame
 * with AES-256-GCM, immediately decrypts it, and plays the result back
 * through [AudioTrack]. This proves the encrypt→decrypt pipeline works
 * end-to-end before any networking is added.
 *
 * ## Audio parameters
 * | Parameter   | Value                            |
 * |-------------|----------------------------------|
 * | Sample rate | 16 000 Hz                        |
 * | Channels    | Mono (CHANNEL_IN_MONO / OUT_MONO)|
 * | Encoding    | PCM 16-bit (2 bytes per sample)  |
 * | Frame size  | 320 bytes (160 samples = 20 ms)  |
 *
 * ## Threading
 * All audio I/O runs on a single dedicated background thread spawned by
 * [startLoopback]. The main/UI thread is never blocked.
 *
 * ## Lifecycle
 * ```
 * startLoopback(key)  →  audio thread runs  →  stopLoopback()
 * ```
 * Calling [stopLoopback] cleanly shuts down AudioRecord, AudioTrack, and
 * the background thread. It is safe to call [stopLoopback] even when no
 * loopback is running (it is a no-op).
 */
object AudioPipelineManager {

    private const val TAG = "AudioPipelineManager"

    // ── Audio format constants ──────────────────────────────────────────
    private const val SAMPLE_RATE = 16_000           // 16 kHz
    private const val CHANNEL_IN = AudioFormat.CHANNEL_IN_MONO
    private const val CHANNEL_OUT = AudioFormat.CHANNEL_OUT_MONO
    private const val ENCODING = AudioFormat.ENCODING_PCM_16BIT

    /**
     * 20 ms frame at 16 kHz mono 16-bit:
     * 16 000 samples/sec × 0.020 sec × 2 bytes/sample = 640 bytes.
     *
     * However, at 16 kHz mono PCM_16BIT, the **minimum buffer** Android
     * will accept for [AudioRecord] is usually 1280+ bytes. We keep the
     * read size at 640 bytes (a true 20 ms frame) while the internal
     * buffers are sized at `max(minBuf, frameSize)`.
     *
     * NOTE: The user spec says "320 bytes" for 20 ms — that would be
     * 160 samples × 2 bytes = 320 bytes only at 8 kHz.  At 16 kHz the
     * correct 20 ms frame is 320 *samples* = 640 bytes. We honour the
     * 16 kHz sample rate and use 320 samples (640 bytes) so the audio
     * is not choppy.  If you genuinely want 320-byte reads, drop the
     * sample rate to 8 kHz.
     */
    private const val FRAME_SAMPLES = 320            // 20 ms worth of samples
    private const val BYTES_PER_SAMPLE = 2           // PCM 16-bit
    private const val FRAME_SIZE_BYTES = FRAME_SAMPLES * BYTES_PER_SAMPLE  // 640

    // ── State ───────────────────────────────────────────────────────────
    private val running = AtomicBoolean(false)
    private var audioThread: Thread? = null
    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null

    /** Optional listener for status updates (runs on the audio thread). */
    var statusListener: StatusListener? = null

    // ── Public API ──────────────────────────────────────────────────────

    /**
     * Starts the encrypted audio loopback.
     *
     * For each captured 20 ms frame:
     * 1. Encrypt with [AudioEncryptionManager.encrypt]
     * 2. Decrypt with [AudioEncryptionManager.decrypt]
     * 3. Write the recovered PCM to [AudioTrack] for playback
     *
     * @param key A 256-bit AES key (from [com.securevoice.crypto.KeyManager.deriveKey]).
     * @throws IllegalStateException if a loopback is already running.
     */
    fun startLoopback(key: SecretKey) {
        check(!running.getAndSet(true)) { "Loopback is already running" }

        audioThread = Thread({
            runLoopback(key)
        }, "SecureVoice-AudioLoopback").apply {
            priority = Thread.MAX_PRIORITY   // real-time audio needs priority
            start()
        }
    }

    /**
     * Stops the loopback and releases all audio resources.
     * Safe to call from any thread. No-op if not currently running.
     */
    fun stopLoopback() {
        if (!running.getAndSet(false)) return        // already stopped

        // Interrupt the audio thread so it exits the read loop quickly
        audioThread?.interrupt()
        audioThread?.join(2_000)                      // wait up to 2 s
        audioThread = null

        releaseAudioResources()
        statusListener?.onStatusChanged("Stopped")
        Log.i(TAG, "Loopback stopped")
    }

    /** @return `true` if the loopback is currently running. */
    fun isRunning(): Boolean = running.get()

    // ── Core loopback loop (runs on background thread) ──────────────────

    private fun runLoopback(key: SecretKey) {
        try {
            // ── 1. Create AudioRecord ────────────────────────────────────
            val minRecordBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_IN, ENCODING)
            if (minRecordBuf == AudioRecord.ERROR || minRecordBuf == AudioRecord.ERROR_BAD_VALUE) {
                Log.e(TAG, "AudioRecord.getMinBufferSize failed: $minRecordBuf")
                statusListener?.onError("Mic not available")
                running.set(false)
                return
            }
            val recordBufSize = maxOf(minRecordBuf, FRAME_SIZE_BYTES * 4)

            val recorder = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                SAMPLE_RATE,
                CHANNEL_IN,
                ENCODING,
                recordBufSize
            )
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                Log.e(TAG, "AudioRecord failed to initialise")
                recorder.release()
                statusListener?.onError("Mic initialisation failed")
                running.set(false)
                return
            }
            audioRecord = recorder

            // ── 2. Create AudioTrack ─────────────────────────────────────
            val minPlayBuf = AudioTrack.getMinBufferSize(SAMPLE_RATE, CHANNEL_OUT, ENCODING)
            val playBufSize = maxOf(minPlayBuf, FRAME_SIZE_BYTES * 4)

            @Suppress("DEPRECATION") // Legacy constructor for broad API compat
            val player = AudioTrack(
                AudioManager.STREAM_VOICE_CALL,
                SAMPLE_RATE,
                CHANNEL_OUT,
                ENCODING,
                playBufSize,
                AudioTrack.MODE_STREAM
            )
            if (player.state != AudioTrack.STATE_INITIALIZED) {
                Log.e(TAG, "AudioTrack failed to initialise")
                recorder.release()
                player.release()
                statusListener?.onError("Speaker initialisation failed")
                running.set(false)
                return
            }
            audioTrack = player

            // ── 3. Start recording and playback ──────────────────────────
            recorder.startRecording()
            player.play()
            statusListener?.onStatusChanged("Recording...")
            Log.i(TAG, "Loopback started — frame size: $FRAME_SIZE_BYTES bytes")

            // ── 4. Read → Encrypt → Decrypt → Write loop ────────────────
            val readBuffer = ByteArray(FRAME_SIZE_BYTES)
            var framesProcessed = 0L

            while (running.get() && !Thread.currentThread().isInterrupted) {
                // Blocking read — returns number of bytes actually read
                val bytesRead = recorder.read(readBuffer, 0, FRAME_SIZE_BYTES)

                if (bytesRead <= 0) {
                    // ERROR_INVALID_OPERATION (-3), ERROR_BAD_VALUE (-2), or 0
                    if (bytesRead < 0) {
                        Log.w(TAG, "AudioRecord.read returned error: $bytesRead")
                    }
                    continue
                }

                // Use exactly the bytes that were read (may be < FRAME_SIZE_BYTES)
                val rawFrame = if (bytesRead == FRAME_SIZE_BYTES) {
                    readBuffer
                } else {
                    readBuffer.copyOf(bytesRead)
                }

                // ── Encrypt ──────────────────────────────────────────────
                val encrypted = try {
                    AudioEncryptionManager.encrypt(rawFrame, key)
                } catch (e: Exception) {
                    Log.e(TAG, "Encryption failed", e)
                    statusListener?.onError("Encryption error")
                    continue
                }

                // ── Decrypt (loopback — same key) ────────────────────────
                val decrypted = AudioEncryptionManager.decrypt(encrypted, key)

                if (decrypted != null) {
                    // Write recovered PCM to speaker
                    player.write(decrypted, 0, decrypted.size)
                } else {
                    // Should never happen in loopback with the correct key,
                    // but if it does, write silence rather than garbage
                    Log.w(TAG, "Decrypt returned null on frame #$framesProcessed (unexpected)")
                    player.write(ByteArray(bytesRead), 0, bytesRead)
                }

                framesProcessed++
            }

            Log.i(TAG, "Loopback loop exited after $framesProcessed frames")

        } catch (e: SecurityException) {
            Log.e(TAG, "Missing RECORD_AUDIO permission", e)
            statusListener?.onError("Microphone permission denied")
        } catch (e: Exception) {
            if (e is InterruptedException) {
                Log.i(TAG, "Audio thread interrupted — shutting down")
            } else {
                Log.e(TAG, "Unexpected error in audio loop", e)
                statusListener?.onError("Audio error: ${e.message}")
            }
        } finally {
            releaseAudioResources()
            running.set(false)
        }
    }

    // ── Resource cleanup ────────────────────────────────────────────────

    private fun releaseAudioResources() {
        try {
            audioRecord?.let { rec ->
                if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    rec.stop()
                }
                rec.release()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error releasing AudioRecord", e)
        }
        audioRecord = null

        try {
            audioTrack?.let { trk ->
                if (trk.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    trk.stop()
                }
                trk.release()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error releasing AudioTrack", e)
        }
        audioTrack = null
    }

    // ── Status callback interface ───────────────────────────────────────

    /**
     * Receives loopback status updates. Callbacks are invoked on the
     * **audio background thread** — post to the main thread if updating UI.
     */
    interface StatusListener {
        /** Normal status change (e.g. "Recording...", "Stopped"). */
        fun onStatusChanged(status: String)
        /** An error occurred — loopback may have stopped. */
        fun onError(message: String)
    }
}
