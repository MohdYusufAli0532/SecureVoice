package com.securevoice.signaling

import android.util.Base64
import android.util.Log
import com.google.firebase.database.*
import java.util.UUID

/**
 * SignalingClient — Firebase Realtime Database client for call signaling.
 *
 * Handles device registration, call initiation / acceptance / rejection,
 * and real-time listeners for incoming calls and call-status changes.
 *
 * ## Database schema
 * ```
 * /devices/{deviceId}          — registered devices (presence)
 *   └── online: true
 *   └── lastSeen: <timestamp>
 *
 * /calls/{callId}              — call signaling records
 *   └── callerId, calleeId, callerIp, calleeIp, port,
 *       saltBase64, status, timestamp
 * ```
 *
 * ## What is transmitted (and what is NOT)
 * ✅ salt (not secret — needed by peer for PBKDF2 key derivation)
 * ✅ IP addresses (needed for UDP routing)
 * ❌ passphrase (NEVER transmitted — both sides must know it)
 * ❌ derived key (NEVER leaves the device)
 *
 * Thread-safety: all Firebase callbacks run on the main thread.
 */
object SignalingClient {

    private const val TAG = "SignalingClient"
    private const val REF_DEVICES = "devices"
    private const val REF_CALLS = "calls"

    private val db: DatabaseReference by lazy {
        FirebaseDatabase.getInstance().reference
    }

    /** Listeners that need to be cleaned up on shutdown. */
    private var incomingCallListener: ChildEventListener? = null
    private var callStatusListener: ValueEventListener? = null
    private var activeCallRef: DatabaseReference? = null

    // ── Device registration ─────────────────────────────────────────────

    /**
     * Registers this device in the `/devices` node so other users can
     * discover and call it.
     *
     * @param deviceId A stable UUID identifying this device.
     */
    fun registerDevice(deviceId: String) {
        val ref = db.child(REF_DEVICES).child(deviceId)
        ref.setValue(
            mapOf(
                "online" to true,
                "lastSeen" to ServerValue.TIMESTAMP
            )
        ).addOnSuccessListener {
            Log.i(TAG, "Device registered: $deviceId")
        }.addOnFailureListener { e ->
            Log.e(TAG, "Device registration failed", e)
        }

        // Auto-remove on disconnect (offline detection)
        ref.onDisconnect().setValue(
            mapOf(
                "online" to false,
                "lastSeen" to ServerValue.TIMESTAMP
            )
        )
    }

    /**
     * Unregisters this device — marks it as offline.
     */
    fun unregisterDevice(deviceId: String) {
        db.child(REF_DEVICES).child(deviceId).setValue(
            mapOf(
                "online" to false,
                "lastSeen" to ServerValue.TIMESTAMP
            )
        )
    }

    // ── Outgoing call ───────────────────────────────────────────────────

    /**
     * Initiates a call to [calleeId].
     *
     * Creates a new `/calls/{callId}` record with status "ringing".
     * The caller should then call [listenForCallStatusChanges] to watch
     * for "accepted" / "rejected".
     *
     * @param callerId  This device's ID.
     * @param calleeId  The target device's ID.
     * @param myIp      This device's LAN IP address.
     * @param port      UDP port to use for audio streaming.
     * @param salt      The 16-byte random salt (shared openly for PBKDF2).
     * @return The generated call ID.
     */
    fun initiateCall(
        callerId: String,
        calleeId: String,
        myIp: String,
        port: Int,
        salt: ByteArray
    ): String {
        val callId = UUID.randomUUID().toString()
        val saltBase64 = Base64.encodeToString(salt, Base64.NO_WRAP)

        val callRequest = CallRequest(
            callId = callId,
            callerId = callerId,
            calleeId = calleeId,
            callerIp = myIp,
            port = port,
            saltBase64 = saltBase64,
            status = CallRequest.STATUS_RINGING,
            timestamp = System.currentTimeMillis()
        )

        val ref = db.child(REF_CALLS).child(callId)
        ref.setValue(callRequest)
            .addOnSuccessListener {
                Log.i(TAG, "Call initiated: $callId → $calleeId")
            }
            .addOnFailureListener { e ->
                Log.e(TAG, "Failed to initiate call", e)
            }

        // Set server timestamp for TTL cleanup
        ref.child("timestamp").setValue(ServerValue.TIMESTAMP)

        return callId
    }

    // ── Incoming call listener ───────────────────────────────────────────

    /**
     * Listens for incoming calls addressed to [myDeviceId].
     *
     * Watches the `/calls` node for new children where `calleeId` matches
     * and `status` is "ringing".
     *
     * @param myDeviceId This device's ID.
     * @param callback   Invoked on the main thread when a new call arrives.
     */
    fun listenForIncomingCalls(
        myDeviceId: String,
        callback: (CallRequest) -> Unit
    ) {
        // Clean up any existing listener
        stopListeningForIncomingCalls()

        val query = db.child(REF_CALLS)
            .orderByChild("calleeId")
            .equalTo(myDeviceId)

        incomingCallListener = object : ChildEventListener {
            override fun onChildAdded(snapshot: DataSnapshot, previousChildName: String?) {
                val call = snapshot.getValue(CallRequest::class.java) ?: return
                if (call.status == CallRequest.STATUS_RINGING) {
                    Log.i(TAG, "Incoming call from ${call.callerId}: ${call.callId}")
                    callback(call)
                }
            }

            override fun onChildChanged(snapshot: DataSnapshot, previousChildName: String?) {
                // Status changes handled by listenForCallStatusChanges
            }

            override fun onChildRemoved(snapshot: DataSnapshot) {}
            override fun onChildMoved(snapshot: DataSnapshot, previousChildName: String?) {}
            override fun onCancelled(error: DatabaseError) {
                Log.e(TAG, "Incoming call listener cancelled", error.toException())
            }
        }

        query.addChildEventListener(incomingCallListener!!)
        Log.i(TAG, "Listening for incoming calls to $myDeviceId")
    }

    /**
     * Stops listening for incoming calls.
     */
    fun stopListeningForIncomingCalls() {
        incomingCallListener?.let {
            db.child(REF_CALLS).removeEventListener(it)
            incomingCallListener = null
        }
    }

    // ── Call status listener ────────────────────────────────────────────

    /**
     * Watches a specific call for status changes (accepted / rejected / ended).
     *
     * @param callId   The call to watch.
     * @param callback Invoked on each status change.
     */
    fun listenForCallStatusChanges(
        callId: String,
        callback: (CallRequest) -> Unit
    ) {
        stopListeningForCallStatus()

        val ref = db.child(REF_CALLS).child(callId)
        activeCallRef = ref

        callStatusListener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val call = snapshot.getValue(CallRequest::class.java) ?: return
                Log.i(TAG, "Call $callId status changed: ${call.status}")
                callback(call)
            }

            override fun onCancelled(error: DatabaseError) {
                Log.e(TAG, "Call status listener cancelled", error.toException())
            }
        }

        ref.addValueEventListener(callStatusListener!!)
    }

    /**
     * Stops watching call status changes.
     */
    fun stopListeningForCallStatus() {
        callStatusListener?.let { listener ->
            activeCallRef?.removeEventListener(listener)
            callStatusListener = null
            activeCallRef = null
        }
    }

    // ── Call actions ─────────────────────────────────────────────────────

    /**
     * Accepts an incoming call — sets status to "accepted" and provides
     * this device's IP so the caller knows where to send audio.
     *
     * @param callId The call to accept.
     * @param myIp   This device's LAN IP address.
     */
    fun acceptCall(callId: String, myIp: String) {
        val updates = mapOf<String, Any>(
            "status" to CallRequest.STATUS_ACCEPTED,
            "calleeIp" to myIp
        )
        db.child(REF_CALLS).child(callId).updateChildren(updates)
            .addOnSuccessListener { Log.i(TAG, "Call accepted: $callId") }
            .addOnFailureListener { e -> Log.e(TAG, "Accept failed", e) }
    }

    /**
     * Rejects an incoming call — sets status to "rejected".
     */
    fun rejectCall(callId: String) {
        db.child(REF_CALLS).child(callId).child("status")
            .setValue(CallRequest.STATUS_REJECTED)
            .addOnSuccessListener { Log.i(TAG, "Call rejected: $callId") }
            .addOnFailureListener { e -> Log.e(TAG, "Reject failed", e) }
    }

    /**
     * Ends an active call — sets status to "ended".
     * Either side (caller or callee) can call this.
     */
    fun endCall(callId: String) {
        db.child(REF_CALLS).child(callId).child("status")
            .setValue(CallRequest.STATUS_ENDED)
            .addOnSuccessListener { Log.i(TAG, "Call ended: $callId") }
            .addOnFailureListener { e -> Log.e(TAG, "End call failed", e) }
    }

    // ── Cleanup ─────────────────────────────────────────────────────────

    /**
     * Removes all listeners and cleans up. Call from Activity.onDestroy().
     */
    fun cleanup() {
        stopListeningForIncomingCalls()
        stopListeningForCallStatus()
    }
}
