package com.securevoice.network

import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.util.Log
import com.securevoice.audio.AlienModeManager
import com.securevoice.crypto.AudioEncryptionManager
import kotlinx.coroutines.*
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.SecretKey

/**
 * UDPStreamManager — encrypted UDP audio streaming between two devices.
 *
 * ## Packet wire format
 * ```
 * [4-byte sequence number (big-endian)][audio payload]
 * ```
 * - When a key is provided: payload = AES-256-GCM encrypted frame
 *   `[12B nonce][ciphertext][16B tag]`
 * - When key is null: payload = raw PCM bytes (Phase 3 compat)
 *
 * ## Alien mode (Phase 4)
 * When the receiver has a key and decryption **fails** (wrong key / no key
 * on sender / tampered data), the encrypted garbage bytes are run through
 * [AlienModeManager.applyAlienEffect] and played directly. This produces
 * a dramatic sci-fi "alien voice" that makes it unmistakably clear the
 * keys do not match.
 *
 * ## Out-of-order / dropped packet handling
 * The receiver tracks the highest sequence number seen. Any packet with a
 * sequence number **lower** than `(highestSeen - JITTER_WINDOW)` is silently
 * dropped as "too late". Packets within the jitter window are played
 * immediately (no jitter buffer — lowest latency).
 *
 * ## Threading
 * Sending and receiving each run in their own coroutine on
 * [Dispatchers.IO]. The caller interacts exclusively through
 * [startSending], [startReceiving], and [stop].
 *
 * ## Lifecycle
 * ```
 * startSending(...)   →  mic capture + encrypt + UDP send loop
 * startReceiving(...) →  UDP receive + decrypt/alien + AudioTrack loop
 * stop()              →  cancels everything, releases resources
 * ```
 */
object UDPStreamManager {

    private const val TAG = "UDPStreamManager"

    // ── Audio format (matches AudioPipelineManager from Phase 2) ────────
    private const val SAMPLE_RATE = 16_000
    private const val CHANNEL_IN = AudioFormat.CHANNEL_IN_MONO
    private const val CHANNEL_OUT = AudioFormat.CHANNEL_OUT_MONO
    private const val ENCODING = AudioFormat.ENCODING_PCM_16BIT
    private const val FRAME_SAMPLES = 320                            // 20 ms
    private const val BYTES_PER_SAMPLE = 2
    private const val FRAME_SIZE_BYTES = FRAME_SAMPLES * BYTES_PER_SAMPLE  // 640

    // ── Packet format ───────────────────────────────────────────────────
    /** 4-byte big-endian unsigned sequence number prepended to every packet. */
    private const val SEQ_HEADER_SIZE = 4

    /** Maximum UDP payload we will ever send (header + encrypted frame). */
    private const val MAX_PACKET_SIZE = SEQ_HEADER_SIZE + FRAME_SIZE_BYTES + 28 + 64 // generous

    /**
     * Jitter window — packets arriving more than this many sequence numbers
     * behind the highest seen are dropped as "too late".
     * 50 frames × 20 ms = 1 second of tolerance.
     */
    private const val JITTER_WINDOW = 50

    /** Default listening port for the receiver. */
    const val DEFAULT_PORT = 5004

    /** Socket receive timeout (ms) — lets us check the `running` flag periodically. */
    private const val SOCKET_TIMEOUT_MS = 500

    /**
     * Number of consecutive decrypt results (success or failure) before
     * emitting a mode-change callback. Avoids UI flicker on single-frame
     * glitches.
     */
    private const val MODE_CHANGE_THRESHOLD = 3

    // ── State ───────────────────────────────────────────────────────────
    private val sending = AtomicBoolean(false)
    private val receiving = AtomicBoolean(false)
    private val muted = AtomicBoolean(false)
    private var scope: CoroutineScope? = null

    private var sendSocket: DatagramSocket? = null
    private var recvSocket: DatagramSocket? = null
    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null

    /** Counters for UI stats. */
    val packetsSent = AtomicLong(0)
    val packetsReceived = AtomicLong(0)
    val packetsDropped = AtomicLong(0)
    val decryptSuccessCount = AtomicLong(0)
    val decryptFailCount = AtomicLong(0)

    /** Optional listener for status updates (invoked on a coroutine thread). */
    var statusListener: StatusListener? = null

    // ── Public API ──────────────────────────────────────────────────────

    /**
     * Starts capturing microphone audio and sending each frame as a
     * UDP packet to [peerIp]:[peerPort].
     *
     * @param peerIp   IPv4 address of the receiving device.
     * @param peerPort UDP port the receiver is listening on.
     * @param key      If non-null, each frame is AES-256-GCM encrypted
     *                 before sending. Pass `null` for raw PCM (Phase 3).
     */
    fun startSending(peerIp: String, peerPort: Int, key: SecretKey? = null) {
        check(!sending.getAndSet(true)) { "Already sending" }
        ensureScope()
        packetsSent.set(0)

        scope!!.launch(Dispatchers.IO) {
            runSender(peerIp, peerPort, key)
        }
    }

    /**
     * Starts listening for incoming UDP audio packets on [localPort] and
     * playing them through the device speaker via [AudioTrack].
     *
     * When [key] is provided and decryption fails, the raw encrypted bytes
     * are passed through [AlienModeManager] and played as alien audio.
     *
     * @param localPort The UDP port to bind to (default [DEFAULT_PORT]).
     * @param key       If non-null, each received frame is decrypted with
     *                  AES-256-GCM. On failure → alien mode. If null → raw PCM.
     */
    fun startReceiving(localPort: Int = DEFAULT_PORT, key: SecretKey? = null) {
        check(!receiving.getAndSet(true)) { "Already receiving" }
        ensureScope()
        packetsReceived.set(0)
        packetsDropped.set(0)
        decryptSuccessCount.set(0)
        decryptFailCount.set(0)

        scope!!.launch(Dispatchers.IO) {
            runReceiver(localPort, key)
        }
    }

    /**
     * Stops all sending and receiving, cancels coroutines, closes sockets,
     * and releases audio resources. Safe to call from any thread.
     * No-op if nothing is running.
     */
    fun stop() {
        val wasSending = sending.getAndSet(false)
        val wasReceiving = receiving.getAndSet(false)
        if (!wasSending && !wasReceiving) return

        // Close sockets first — this unblocks any blocking receive() calls
        sendSocket?.safeClose()
        sendSocket = null
        recvSocket?.safeClose()
        recvSocket = null

        // Cancel all coroutines
        scope?.cancel()
        scope = null

        // Release audio hardware
        releaseAudioRecord()
        releaseAudioTrack()

        muted.set(false)
        statusListener?.onStatusChanged("Stopped")
        Log.i(TAG, "UDP stream stopped (sent=${packetsSent.get()}, " +
                "recv=${packetsReceived.get()}, dropped=${packetsDropped.get()}, " +
                "decryptOK=${decryptSuccessCount.get()}, decryptFail=${decryptFailCount.get()})")
    }

    fun isSending(): Boolean = sending.get()
    fun isReceiving(): Boolean = receiving.get()

    /** Mutes the microphone (sender writes silence instead of captured audio). */
    fun setMuted(mute: Boolean) { muted.set(mute) }
    fun isMuted(): Boolean = muted.get()

    // ── Sender loop ─────────────────────────────────────────────────────

    private fun runSender(peerIp: String, peerPort: Int, key: SecretKey?) {
        try {
            // ── 1. Open UDP socket for sending ──────────────────────────
            val socket = DatagramSocket().also { sendSocket = it }
            val peerAddress = InetAddress.getByName(peerIp)

            // ── 2. Set up AudioRecord ───────────────────────────────────
            val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_IN, ENCODING)
            if (minBuf == AudioRecord.ERROR || minBuf == AudioRecord.ERROR_BAD_VALUE) {
                statusListener?.onError("Mic not available")
                sending.set(false)
                return
            }
            val recorder = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                SAMPLE_RATE, CHANNEL_IN, ENCODING,
                maxOf(minBuf, FRAME_SIZE_BYTES * 4)
            )
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                recorder.release()
                statusListener?.onError("Mic init failed")
                sending.set(false)
                return
            }
            audioRecord = recorder
            recorder.startRecording()

            val modeLabel = if (key != null) "🔒 Encrypted" else "📡 Raw"
            statusListener?.onStatusChanged("$modeLabel → $peerIp:$peerPort")
            Log.i(TAG, "Sender started → $peerIp:$peerPort (encrypted=${key != null})")

            // ── 3. Capture → [Encrypt] → Send loop ─────────────────────
            val readBuf = ByteArray(FRAME_SIZE_BYTES)
            val silenceBuf = ByteArray(FRAME_SIZE_BYTES)  // pre-allocated silence
            var seqNum = 0

            while (sending.get() && !Thread.currentThread().isInterrupted) {
                val bytesRead = recorder.read(readBuf, 0, FRAME_SIZE_BYTES)
                if (bytesRead <= 0) {
                    if (bytesRead < 0) Log.w(TAG, "AudioRecord.read error: $bytesRead")
                    continue
                }

                // If muted, send silence (still encrypted if key is set)
                val rawFrame = if (muted.get()) {
                    silenceBuf
                } else if (bytesRead == FRAME_SIZE_BYTES) {
                    readBuf
                } else {
                    readBuf.copyOf(bytesRead)
                }

                // Encrypt if key is provided
                val payload = if (key != null) {
                    try {
                        AudioEncryptionManager.encrypt(rawFrame, key)
                    } catch (e: Exception) {
                        Log.e(TAG, "Encrypt failed", e)
                        continue
                    }
                } else {
                    rawFrame
                }

                // Build packet: [4-byte seq][payload]
                val packetData = buildPacket(seqNum, payload)

                try {
                    val packet = DatagramPacket(
                        packetData, packetData.size, peerAddress, peerPort
                    )
                    socket.send(packet)
                    packetsSent.incrementAndGet()
                } catch (e: SocketException) {
                    if (!sending.get()) break          // socket closed by stop()
                    Log.e(TAG, "Socket send error", e)
                }

                seqNum++
            }

            Log.i(TAG, "Sender loop exited after ${packetsSent.get()} packets")

        } catch (e: SecurityException) {
            Log.e(TAG, "Permission denied", e)
            statusListener?.onError("Mic permission denied")
        } catch (e: Exception) {
            if (sending.get()) {
                Log.e(TAG, "Sender error", e)
                statusListener?.onError("Send error: ${e.message}")
            }
        } finally {
            releaseAudioRecord()
            sendSocket?.safeClose()
            sendSocket = null
            sending.set(false)
        }
    }

    // ── Receiver loop ───────────────────────────────────────────────────

    private fun runReceiver(localPort: Int, key: SecretKey?) {
        try {
            // ── 1. Bind UDP socket ──────────────────────────────────────
            val socket = DatagramSocket(localPort).also {
                it.soTimeout = SOCKET_TIMEOUT_MS
                recvSocket = it
            }

            // ── 2. Set up AudioTrack ────────────────────────────────────
            val minBuf = AudioTrack.getMinBufferSize(SAMPLE_RATE, CHANNEL_OUT, ENCODING)
            @Suppress("DEPRECATION")
            val player = AudioTrack(
                AudioManager.STREAM_VOICE_CALL,
                SAMPLE_RATE, CHANNEL_OUT, ENCODING,
                maxOf(minBuf, FRAME_SIZE_BYTES * 4),
                AudioTrack.MODE_STREAM
            )
            if (player.state != AudioTrack.STATE_INITIALIZED) {
                player.release()
                socket.close()
                statusListener?.onError("Speaker init failed")
                receiving.set(false)
                return
            }
            audioTrack = player
            player.play()

            val modeLabel = if (key != null) "🔒 Encrypted" else "📡 Raw"
            statusListener?.onStatusChanged("$modeLabel — Listening on :$localPort")
            Log.i(TAG, "Receiver started on port $localPort (encrypted=${key != null})")

            // ── 3. Receive → Decrypt/Alien → Play loop ──────────────────
            val recvBuf = ByteArray(MAX_PACKET_SIZE)
            var highestSeq = -1L
            var alienFrameCounter = 0L  // for enhanced alien effect phasing

            // Mode tracking for UI callback debouncing
            var currentMode: DecryptMode = DecryptMode.UNKNOWN
            var consecutiveSuccess = 0
            var consecutiveFail = 0

            while (receiving.get()) {
                val packet = DatagramPacket(recvBuf, recvBuf.size)

                try {
                    socket.receive(packet)     // blocks until data or timeout
                } catch (_: SocketTimeoutException) {
                    continue                   // just re-check `receiving` flag
                } catch (e: SocketException) {
                    if (!receiving.get()) break // socket closed by stop()
                    Log.e(TAG, "Socket receive error", e)
                    continue
                }

                if (packet.length < SEQ_HEADER_SIZE) {
                    Log.w(TAG, "Runt packet (${packet.length} bytes) — dropped")
                    continue
                }

                // ── Parse sequence number ───────────────────────────────
                val seqNum = parseSequenceNumber(recvBuf)

                // ── Drop late / out-of-order packets ────────────────────
                if (highestSeq >= 0 && seqNum < highestSeq - JITTER_WINDOW) {
                    packetsDropped.incrementAndGet()
                    Log.d(TAG, "Dropped late packet seq=$seqNum (highest=$highestSeq)")
                    continue
                }
                if (seqNum > highestSeq) highestSeq = seqNum

                // ── Extract audio payload ───────────────────────────────
                val payloadSize = packet.length - SEQ_HEADER_SIZE
                val payload = ByteArray(payloadSize)
                System.arraycopy(recvBuf, SEQ_HEADER_SIZE, payload, 0, payloadSize)

                // ── Decrypt or play raw / alien ─────────────────────────
                val pcmData: ByteArray
                val decryptedOk: Boolean

                if (key != null) {
                    // Attempt decryption
                    val decrypted = AudioEncryptionManager.decrypt(payload, key)

                    if (decrypted != null) {
                        // ✅ Correct key — play clear audio
                        pcmData = decrypted
                        decryptedOk = true
                        decryptSuccessCount.incrementAndGet()
                    } else {
                        // ❌ Wrong key or tampered — ALIEN MODE!
                        // Play the encrypted garbage through the alien effect
                        // processor. The raw ciphertext, when interpreted as
                        // 16-bit PCM, already sounds like static noise. The
                        // alien effect adds frequency inversion and tremolo
                        // to make it sound dramatically sci-fi.
                        pcmData = AlienModeManager.applyAlienEffectEnhanced(
                            payload, alienFrameCounter
                        )
                        alienFrameCounter++
                        decryptedOk = false
                        decryptFailCount.incrementAndGet()
                        Log.d(TAG, "👽 Alien mode on seq=$seqNum")
                    }
                } else {
                    // No encryption — raw PCM passthrough (Phase 3 compat)
                    pcmData = payload
                    decryptedOk = true
                }

                // ── Debounced mode-change callback ──────────────────────
                if (key != null) {
                    if (decryptedOk) {
                        consecutiveSuccess++
                        consecutiveFail = 0
                        if (consecutiveSuccess >= MODE_CHANGE_THRESHOLD &&
                            currentMode != DecryptMode.ENCRYPTED
                        ) {
                            currentMode = DecryptMode.ENCRYPTED
                            statusListener?.onDecryptModeChanged(DecryptMode.ENCRYPTED)
                        }
                    } else {
                        consecutiveFail++
                        consecutiveSuccess = 0
                        if (consecutiveFail >= MODE_CHANGE_THRESHOLD &&
                            currentMode != DecryptMode.ALIEN
                        ) {
                            currentMode = DecryptMode.ALIEN
                            statusListener?.onDecryptModeChanged(DecryptMode.ALIEN)
                        }
                    }
                }

                // ── Write to speaker ────────────────────────────────────
                player.write(pcmData, 0, pcmData.size)
                packetsReceived.incrementAndGet()
            }

            Log.i(TAG, "Receiver loop exited after ${packetsReceived.get()} packets")

        } catch (e: Exception) {
            if (receiving.get()) {
                Log.e(TAG, "Receiver error", e)
                statusListener?.onError("Receive error: ${e.message}")
            }
        } finally {
            releaseAudioTrack()
            recvSocket?.safeClose()
            recvSocket = null
            receiving.set(false)
        }
    }

    // ── Packet helpers ──────────────────────────────────────────────────

    /**
     * Builds a wire-format packet: `[4-byte big-endian seq][payload]`.
     */
    private fun buildPacket(seqNum: Int, payload: ByteArray): ByteArray {
        val packet = ByteArray(SEQ_HEADER_SIZE + payload.size)
        // Write sequence number in big-endian
        packet[0] = (seqNum shr 24 and 0xFF).toByte()
        packet[1] = (seqNum shr 16 and 0xFF).toByte()
        packet[2] = (seqNum shr  8 and 0xFF).toByte()
        packet[3] = (seqNum        and 0xFF).toByte()
        System.arraycopy(payload, 0, packet, SEQ_HEADER_SIZE, payload.size)
        return packet
    }

    /**
     * Parses the 4-byte big-endian sequence number from the start of [data].
     */
    private fun parseSequenceNumber(data: ByteArray): Long {
        return ((data[0].toInt() and 0xFF).toLong() shl 24) or
               ((data[1].toInt() and 0xFF).toLong() shl 16) or
               ((data[2].toInt() and 0xFF).toLong() shl  8) or
                (data[3].toInt() and 0xFF).toLong()
    }

    // ── Resource management ─────────────────────────────────────────────

    private fun ensureScope() {
        if (scope == null || scope?.isActive != true) {
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        }
    }

    private fun releaseAudioRecord() {
        try {
            audioRecord?.let { rec ->
                if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) rec.stop()
                rec.release()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error releasing AudioRecord", e)
        }
        audioRecord = null
    }

    private fun releaseAudioTrack() {
        try {
            audioTrack?.let { trk ->
                if (trk.playState == AudioTrack.PLAYSTATE_PLAYING) trk.stop()
                trk.release()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error releasing AudioTrack", e)
        }
        audioTrack = null
    }

    private fun DatagramSocket.safeClose() {
        try { if (!isClosed) close() } catch (_: Exception) {}
    }

    // ── Status callback & mode enum ─────────────────────────────────────

    /**
     * Decrypt mode for the receiver — reported via
     * [StatusListener.onDecryptModeChanged].
     */
    enum class DecryptMode {
        /** Initial state before any packets are processed. */
        UNKNOWN,
        /** Decryption is succeeding — keys match. 🔒 */
        ENCRYPTED,
        /** Decryption is failing — wrong/missing key. 👽 */
        ALIEN
    }

    interface StatusListener {
        fun onStatusChanged(status: String)
        fun onError(message: String)

        /**
         * Called when the decrypt mode changes between [DecryptMode.ENCRYPTED]
         * and [DecryptMode.ALIEN]. Debounced to avoid flicker — only fires
         * after [MODE_CHANGE_THRESHOLD] consecutive frames in the new mode.
         */
        fun onDecryptModeChanged(mode: DecryptMode) {}
    }
}
