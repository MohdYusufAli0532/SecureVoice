package com.securevoice.crypto

import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AudioEncryptionManager — per-frame AES-256-GCM encryption / decryption
 * for real-time VoIP audio.
 *
 * ## Wire format (produced by [encrypt], consumed by [decrypt])
 * ```
 * [12-byte nonce][ciphertext … ][16-byte GCM authentication tag]
 * ```
 * The nonce is generated randomly for every frame — **never reused**.
 * GCM appends the 16-byte tag to the ciphertext automatically when using
 * `javax.crypto.Cipher`.
 *
 * ## "Alien mode"
 * When [decrypt] returns `null` it means either:
 *   - the peer is using a **different passphrase** (wrong key), or
 *   - the frame was **tampered with** in transit.
 *
 * The caller should treat `null` as a signal to play garbled / alien audio,
 * making it unmistakably obvious that the keys do not match.
 *
 * Thread-safety: instances are stateless — safe to call from any thread.
 */
object AudioEncryptionManager {

    // ── Constants ────────────────────────────────────────────────────────
    private const val AES_GCM = "AES/GCM/NoPadding"

    /** GCM nonce length in bytes (96 bits — NIST recommended). */
    private const val NONCE_LENGTH_BYTES = 12

    /** GCM authentication tag length in bits. */
    private const val TAG_LENGTH_BITS = 128

    /** Minimum valid encrypted frame size: nonce + tag (no plaintext). */
    private const val MIN_FRAME_SIZE = NONCE_LENGTH_BYTES + (TAG_LENGTH_BITS / 8) // 28

    /** Thread-local [SecureRandom] avoids contention on the shared instance. */
    private val secureRandom = ThreadLocal.withInitial { SecureRandom() }

    // ── Encryption ──────────────────────────────────────────────────────

    /**
     * Encrypts a single audio [frame] with AES-256-GCM using a random nonce.
     *
     * @param frame Raw PCM audio bytes for one frame.
     * @param key   The 256-bit AES key derived from the shared passphrase.
     * @return The encrypted frame in wire format:
     *         `[12-byte nonce][encrypted data][16-byte GCM tag]`.
     * @throws IllegalArgumentException if [frame] is empty.
     */
    fun encrypt(frame: ByteArray, key: SecretKey): ByteArray {
        require(frame.isNotEmpty()) { "Frame must not be empty" }

        // 1. Generate a fresh random nonce for this frame
        val nonce = ByteArray(NONCE_LENGTH_BYTES)
        secureRandom.get().nextBytes(nonce)

        // 2. Encrypt with AES-256-GCM
        val cipher = Cipher.getInstance(AES_GCM)
        val gcmSpec = GCMParameterSpec(TAG_LENGTH_BITS, nonce)
        cipher.init(Cipher.ENCRYPT_MODE, key, gcmSpec)
        val ciphertextWithTag = cipher.doFinal(frame) // ciphertext || 16-byte tag

        // 3. Build the wire-format output: nonce || ciphertextWithTag
        val output = ByteArray(NONCE_LENGTH_BYTES + ciphertextWithTag.size)
        System.arraycopy(nonce, 0, output, 0, NONCE_LENGTH_BYTES)
        System.arraycopy(
            ciphertextWithTag, 0,
            output, NONCE_LENGTH_BYTES,
            ciphertextWithTag.size
        )
        return output
    }

    // ── Decryption ──────────────────────────────────────────────────────

    /**
     * Decrypts a single encrypted audio [frame] previously produced by
     * [encrypt].
     *
     * @param frame The wire-format encrypted frame.
     * @param key   The 256-bit AES key derived from the shared passphrase.
     * @return The original PCM audio bytes, **or `null`** if:
     *         - the key is wrong (→ GCM tag verification fails),
     *         - the data has been tampered with, or
     *         - the frame is malformed.
     *
     * Returning `null` is the trigger for **alien / garbled audio mode**.
     */
    fun decrypt(frame: ByteArray, key: SecretKey): ByteArray? {
        // ── Validate minimum frame size ──────────────────────────────────
        if (frame.size < MIN_FRAME_SIZE) return null

        return try {
            // 1. Extract the nonce (first 12 bytes)
            val nonce = frame.copyOfRange(0, NONCE_LENGTH_BYTES)

            // 2. Extract ciphertext + GCM tag (remainder)
            val ciphertextWithTag = frame.copyOfRange(NONCE_LENGTH_BYTES, frame.size)

            // 3. Decrypt and verify
            val cipher = Cipher.getInstance(AES_GCM)
            val gcmSpec = GCMParameterSpec(TAG_LENGTH_BITS, nonce)
            cipher.init(Cipher.DECRYPT_MODE, key, gcmSpec)
            cipher.doFinal(ciphertextWithTag)
        } catch (_: AEADBadTagException) {
            // Wrong key or tampered data — alien mode!
            null
        } catch (_: Exception) {
            // Any other crypto failure — treat as corrupt / alien
            null
        }
    }
}
