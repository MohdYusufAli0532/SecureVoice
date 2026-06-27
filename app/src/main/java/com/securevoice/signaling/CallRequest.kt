package com.securevoice.signaling

/**
 * CallRequest — data class representing a call signaling record in
 * Firebase Realtime Database.
 *
 * ## Database path
 * ```
 * /calls/{callId}
 * ```
 *
 * ## Fields
 * | Field      | Type   | Description                                     |
 * |------------|--------|-------------------------------------------------|
 * | callId     | String | Unique ID for this call (UUID)                  |
 * | callerId   | String | Device ID of the caller                         |
 * | calleeId   | String | Device ID of the callee                         |
 * | callerIp   | String | Caller's LAN IP address for UDP                 |
 * | calleeIp   | String | Callee's LAN IP (set on accept)                 |
 * | port       | Int    | UDP port for audio streaming                    |
 * | saltBase64 | String | Base64-encoded 16-byte salt for key derivation   |
 * | status     | String | "ringing" / "accepted" / "rejected" / "ended"   |
 * | timestamp  | Long   | Server timestamp (millis) for TTL cleanup        |
 *
 * ## Security note
 * The salt is **not secret** — it is transmitted openly via signaling.
 * The passphrase is **never** transmitted. Both sides must have agreed
 * on the passphrase out-of-band before making a call.
 */
data class CallRequest(
    val callId: String = "",
    val callerId: String = "",
    val calleeId: String = "",
    val callerIp: String = "",
    val calleeIp: String = "",
    val port: Int = 5004,
    val saltBase64: String = "",
    val status: String = STATUS_RINGING,
    val timestamp: Long = 0L
) {
    companion object {
        const val STATUS_RINGING = "ringing"
        const val STATUS_ACCEPTED = "accepted"
        const val STATUS_REJECTED = "rejected"
        const val STATUS_ENDED = "ended"
    }

    /** @return `true` if this call is still actionable (not ended/rejected). */
    fun isActive(): Boolean = status == STATUS_RINGING || status == STATUS_ACCEPTED
}
