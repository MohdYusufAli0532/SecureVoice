package com.securevoice.signaling

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Base64
import android.util.Log
import com.securevoice.crypto.KeyManager
import com.securevoice.network.UDPStreamManager
import kotlinx.coroutines.*
import java.util.UUID
import javax.crypto.SecretKey

/**
 * CallManager — orchestrates signaling, encryption, and audio streaming
 * into a cohesive "phone call" experience.
 *
 * ## Responsibilities
 * - **Outgoing call**: signal peer via Firebase → wait for accept →
 *   derive key → start UDP stream (send + receive)
 * - **Incoming call**: notify UI → user accepts → signal back →
 *   derive key → start UDP stream (send + receive)
 * - **Call end**: stop stream → clean up key from memory → signal "ended"
 *
 * ## Passphrase handling
 * The passphrase is set locally via [setPassphrase] and is **never**
 * transmitted. Both sides must agree on the passphrase out-of-band.
 * The caller generates a random salt, transmits it via signaling, and
 * both sides derive the same AES-256 key using PBKDF2.
 *
 * ## Thread model
 * - Firebase callbacks: main thread
 * - PBKDF2 key derivation: [Dispatchers.Default]
 * - UDP audio: [Dispatchers.IO] (managed by [UDPStreamManager])
 */
class CallManager(private val context: Context) {

    private val TAG = "CallManager"

    // ── Identity ────────────────────────────────────────────────────────
    /** This device's unique ID — persisted so it survives app restarts. */
    val deviceId: String by lazy {
        val prefs = context.getSharedPreferences("securevoice", Context.MODE_PRIVATE)
        prefs.getString("device_id", null) ?: run {
            val id = UUID.randomUUID().toString().take(8) // short ID for easy sharing
            prefs.edit().putString("device_id", id).apply()
            id
        }
    }

    // ── State ───────────────────────────────────────────────────────────
    private var passphrase: String? = null
    private var currentKey: SecretKey? = null
    private var currentCallId: String? = null
    private var currentSalt: ByteArray? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** Listener for call state changes — set by the Activity. */
    var callStateListener: CallStateListener? = null

    // ── Configuration ───────────────────────────────────────────────────

    /**
     * Sets the shared passphrase. Must be called before making/accepting
     * a call. The passphrase is only stored in memory and never transmitted.
     */
    fun setPassphrase(phrase: String) {
        passphrase = phrase.takeIf { it.isNotBlank() }
    }

    // ── Device registration ─────────────────────────────────────────────

    /**
     * Registers this device in Firebase and starts listening for
     * incoming calls.
     */
    fun register() {
        SignalingClient.registerDevice(deviceId)
        SignalingClient.listenForIncomingCalls(deviceId) { callRequest ->
            Log.i(TAG, "Incoming call from ${callRequest.callerId}")
            callStateListener?.onIncomingCall(callRequest)
        }
        Log.i(TAG, "Registered as $deviceId, listening for calls")
    }

    /**
     * Unregisters and stops all listeners. Call from Activity.onDestroy().
     */
    fun unregister() {
        SignalingClient.unregisterDevice(deviceId)
        SignalingClient.cleanup()
    }

    // ── Outgoing call ───────────────────────────────────────────────────

    /**
     * Initiates an outgoing call to [calleeId].
     *
     * Flow:
     * 1. Generate salt
     * 2. Create call record in Firebase (status = "ringing")
     * 3. Listen for callee's response (accept / reject)
     * 4. On accept → derive key → start UDP stream
     */
    fun makeCall(calleeId: String) {
        if (currentCallId != null) {
            callStateListener?.onError("Already in a call")
            return
        }

        val myIp = getLocalIpAddress()
        if (myIp == null) {
            callStateListener?.onError("No Wi-Fi connection")
            return
        }

        // Generate salt for this call
        val salt = KeyManager.generateSalt()
        currentSalt = salt

        // Signal the call
        val callId = SignalingClient.initiateCall(
            callerId = deviceId,
            calleeId = calleeId,
            myIp = myIp,
            port = UDPStreamManager.DEFAULT_PORT,
            salt = salt
        )
        currentCallId = callId

        callStateListener?.onCallState(CallState.RINGING, "Calling $calleeId…")

        // Watch for callee's response
        SignalingClient.listenForCallStatusChanges(callId) { updatedCall ->
            when (updatedCall.status) {
                CallRequest.STATUS_ACCEPTED -> {
                    Log.i(TAG, "Call accepted by ${updatedCall.calleeId}")
                    callStateListener?.onCallState(CallState.CONNECTING, "Accepted — connecting…")

                    // Derive key and start streaming
                    scope.launch {
                        startEncryptedStream(
                            peerIp = updatedCall.calleeIp,
                            port = updatedCall.port,
                            salt = salt
                        )
                    }
                }

                CallRequest.STATUS_REJECTED -> {
                    Log.i(TAG, "Call rejected")
                    callStateListener?.onCallState(CallState.ENDED, "Call rejected")
                    cleanupCall()
                }

                CallRequest.STATUS_ENDED -> {
                    Log.i(TAG, "Call ended by peer")
                    callStateListener?.onCallState(CallState.ENDED, "Call ended")
                    cleanupCall()
                }
            }
        }
    }

    // ── Incoming call ───────────────────────────────────────────────────

    /**
     * Accepts an incoming call.
     *
     * Flow:
     * 1. Signal "accepted" with our IP
     * 2. Decode salt from the call request
     * 3. Derive key → start UDP stream
     */
    fun acceptIncomingCall(callRequest: CallRequest) {
        val myIp = getLocalIpAddress()
        if (myIp == null) {
            callStateListener?.onError("No Wi-Fi connection")
            return
        }

        currentCallId = callRequest.callId

        // Decode the salt the caller shared
        val salt = Base64.decode(callRequest.saltBase64, Base64.NO_WRAP)
        currentSalt = salt

        // Signal acceptance
        SignalingClient.acceptCall(callRequest.callId, myIp)

        callStateListener?.onCallState(CallState.CONNECTING, "Connecting…")

        // Watch for call-end from the caller
        SignalingClient.listenForCallStatusChanges(callRequest.callId) { updatedCall ->
            if (updatedCall.status == CallRequest.STATUS_ENDED) {
                Log.i(TAG, "Call ended by caller")
                callStateListener?.onCallState(CallState.ENDED, "Call ended")
                cleanupCall()
            }
        }

        // Derive key and start streaming
        scope.launch {
            startEncryptedStream(
                peerIp = callRequest.callerIp,
                port = callRequest.port,
                salt = salt
            )
        }
    }

    /**
     * Rejects an incoming call.
     */
    fun rejectIncomingCall(callId: String) {
        SignalingClient.rejectCall(callId)
        Log.i(TAG, "Rejected call $callId")
    }

    // ── End call ────────────────────────────────────────────────────────

    /**
     * Ends the current call — stops stream, signals "ended", cleans up key.
     */
    fun endCall() {
        currentCallId?.let { callId ->
            SignalingClient.endCall(callId)
        }
        cleanupCall()
        callStateListener?.onCallState(CallState.ENDED, "Call ended")
    }

    // ── Mute ────────────────────────────────────────────────────────────

    fun setMuted(mute: Boolean) = UDPStreamManager.setMuted(mute)
    fun isMuted(): Boolean = UDPStreamManager.isMuted()

    // ── Internal: start encrypted UDP stream ────────────────────────────

    /**
     * Derives the AES key from passphrase + salt (on a background thread),
     * then starts both sender and receiver.
     */
    private suspend fun startEncryptedStream(peerIp: String, port: Int, salt: ByteArray) {
        val key = if (passphrase != null) {
            withContext(Dispatchers.Default) {
                callStateListener?.let {
                    withContext(Dispatchers.Main) {
                        it.onCallState(CallState.CONNECTING, "Deriving key…")
                    }
                }
                KeyManager.deriveKey(passphrase!!, salt)
            }
        } else {
            null
        }

        currentKey = key

        try {
            UDPStreamManager.startSending(peerIp, port, key)
            UDPStreamManager.startReceiving(port, key)
            callStateListener?.onCallState(
                CallState.IN_CALL,
                if (key != null) "🔒 Encrypted call" else "⚠️ Unencrypted call"
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start stream", e)
            callStateListener?.onError("Stream error: ${e.message}")
            endCall()
        }
    }

    // ── Cleanup ─────────────────────────────────────────────────────────

    private fun cleanupCall() {
        // Stop UDP streaming
        UDPStreamManager.stop()

        // Stop listening for call status changes
        SignalingClient.stopListeningForCallStatus()

        // Zero out key material
        currentKey = null
        currentSalt?.fill(0)
        currentSalt = null
        currentCallId = null

        Log.i(TAG, "Call cleaned up — key material zeroed")
    }

    /**
     * Full shutdown — call from Activity.onDestroy().
     */
    fun destroy() {
        if (currentCallId != null) endCall()
        unregister()
        scope.cancel()
    }

    // ── Network helper ──────────────────────────────────────────────────

    /**
     * Returns this device's Wi-Fi LAN IP address, or `null` if not connected.
     */
    @Suppress("DEPRECATION") // WifiManager.connectionInfo is deprecated but
    // the replacement (ConnectivityManager.LinkProperties) is API 29+
    fun getLocalIpAddress(): String? {
        return try {
            val wifiManager = context.applicationContext
                .getSystemService(Context.WIFI_SERVICE) as WifiManager
            val wifiInfo = wifiManager.connectionInfo
            val ip = wifiInfo.ipAddress
            if (ip == 0) return null

            String.format(
                "%d.%d.%d.%d",
                ip and 0xFF,
                (ip shr 8) and 0xFF,
                (ip shr 16) and 0xFF,
                (ip shr 24) and 0xFF
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to get IP", e)
            null
        }
    }

    // ── Call state ──────────────────────────────────────────────────────

    enum class CallState {
        IDLE, RINGING, CONNECTING, IN_CALL, ENDED
    }

    interface CallStateListener {
        fun onCallState(state: CallState, message: String)
        fun onIncomingCall(callRequest: CallRequest)
        fun onError(message: String)
    }
}
