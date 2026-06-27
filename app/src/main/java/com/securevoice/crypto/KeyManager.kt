package com.securevoice.crypto

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Arrays
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * KeyManager — handles all key derivation, fingerprinting, and secure storage
 * for SecureVoice.
 *
 * Key derivation uses PBKDF2-HMAC-SHA256 with 100 000 iterations to produce
 * a 256-bit AES key from a user-entered passphrase. The random salt is **not**
 * secret and must be transmitted to the peer via the signaling channel so both
 * sides derive the identical key.
 *
 * Saved keys are wrapped (encrypted) by a master key that lives exclusively
 * inside the Android Keystore hardware-backed store. The wrapped blobs are
 * kept in a second "app" keystore backed by [SharedPreferences] so they can
 * be enumerated and wiped independently.
 *
 * Thread-safety: every public function is safe to call from any thread.
 */
object KeyManager {

    private const val TAG = "KeyManager"

    // ── Constants ────────────────────────────────────────────────────────
    private const val PBKDF2_ALGORITHM = "PBKDF2WithHmacSHA256"
    private const val PBKDF2_ITERATIONS = 100_000
    private const val AES_KEY_LENGTH_BITS = 256
    private const val SALT_LENGTH_BYTES = 16

    /** Android Keystore alias for the master wrapping key. */
    private const val MASTER_KEY_ALIAS = "securevoice_master_wrapping_key"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"

    /** GCM parameters used when wrapping/unwrapping saved keys. */
    private const val GCM_TAG_LENGTH_BITS = 128
    private const val GCM_NONCE_LENGTH_BYTES = 12

    /**
     * In-memory store for wrapped key blobs.
     * Key = user-supplied alias, Value = [nonce (12B) || ciphertext || tag (16B)].
     *
     * In a production app this would be backed by EncryptedSharedPreferences or
     * an encrypted Room database. For this phase we keep it in-memory so the
     * crypto layer has zero external dependencies.
     */
    private val wrappedKeyStore = mutableMapOf<String, ByteArray>()
    private val storeLock = Any()

    // ── Key derivation ──────────────────────────────────────────────────

    /**
     * Derives a 256-bit AES key from [passphrase] and [salt] using
     * PBKDF2-HMAC-SHA256 with 100 000 iterations.
     *
     * @param passphrase The user-entered shared secret.
     * @param salt       A 16-byte random value (see [generateSalt]).
     * @return A [SecretKey] suitable for AES-256-GCM encryption.
     */
    fun deriveKey(passphrase: String, salt: ByteArray): SecretKey {
        require(passphrase.isNotEmpty()) { "Passphrase must not be empty" }
        require(salt.size == SALT_LENGTH_BYTES) {
            "Salt must be exactly $SALT_LENGTH_BYTES bytes"
        }

        val passphraseChars = passphrase.toCharArray()
        val spec = PBEKeySpec(
            passphraseChars,
            salt,
            PBKDF2_ITERATIONS,
            AES_KEY_LENGTH_BITS
        )
        return try {
            val factory = SecretKeyFactory.getInstance(PBKDF2_ALGORITHM)
            val raw = factory.generateSecret(spec).encoded
            SecretKeySpec(raw, "AES")
        } catch (e: Exception) {
            Log.e(TAG, "Key derivation failed", e) // never log key material
            throw SecurityException("Key derivation failed")
        } finally {
            spec.clearPassword()                    // zero the PBEKeySpec char[]
            Arrays.fill(passphraseChars, '\u0000')  // zero local copy
        }
    }

    /**
     * Generates a cryptographically-secure random 16-byte salt.
     * The salt is **not** secret — transmit it to the peer via signaling.
     */
    fun generateSalt(): ByteArray {
        val salt = ByteArray(SALT_LENGTH_BYTES)
        SecureRandom().nextBytes(salt)
        return salt
    }

    // ── Fingerprinting ──────────────────────────────────────────────────

    /**
     * Returns the first 8 hex characters of SHA-256(key material).
     * Used in the UI so users can visually confirm both sides derived the
     * same key ("key fingerprint match").
     */
    fun keyFingerprint(key: SecretKey): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val hash = digest.digest(key.encoded)
        return hash.joinToString("") { "%02x".format(it) }.take(8)
    }

    // ── Secure key storage (Android Keystore-backed) ────────────────────

    /**
     * Persists [key] under [alias], encrypted with a hardware-backed
     * Android Keystore master key. If the master key does not yet exist
     * it is created automatically.
     */
    fun saveKey(alias: String, key: SecretKey) {
        require(alias.isNotBlank()) { "Alias must not be blank" }

        val masterKey = getOrCreateMasterKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, masterKey)

        val nonce = cipher.iv  // GCM generates a random IV internally
        val ciphertext = cipher.doFinal(key.encoded)

        // Store as [nonce || ciphertext+tag]
        val blob = ByteArray(nonce.size + ciphertext.size)
        System.arraycopy(nonce, 0, blob, 0, nonce.size)
        System.arraycopy(ciphertext, 0, blob, nonce.size, ciphertext.size)

        synchronized(storeLock) {
            wrappedKeyStore[alias] = blob
        }
    }

    /**
     * Loads a previously saved key by [alias].
     *
     * @return The unwrapped [SecretKey], or `null` if the alias does not
     *         exist or the master key has been invalidated.
     */
    fun loadKey(alias: String): SecretKey? {
        val blob = synchronized(storeLock) { wrappedKeyStore[alias] } ?: return null

        return try {
            val masterKey = getOrCreateMasterKey()

            val nonce = blob.copyOfRange(0, GCM_NONCE_LENGTH_BYTES)
            val ciphertext = blob.copyOfRange(GCM_NONCE_LENGTH_BYTES, blob.size)

            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val spec = GCMParameterSpec(GCM_TAG_LENGTH_BITS, nonce)
            cipher.init(Cipher.DECRYPT_MODE, masterKey, spec)

            val raw = cipher.doFinal(ciphertext)
            SecretKeySpec(raw, "AES")
        } catch (e: Exception) {
            // Master key invalidated or blob corrupted — treat as missing.
            null
        }
    }

    /**
     * **Panic wipe** — deletes every saved key blob *and* destroys the
     * master wrapping key from the Android Keystore.  After this call no
     * previously saved key can ever be recovered.
     */
    fun deleteAllKeys() {
        // 1. Wipe in-memory blobs
        synchronized(storeLock) {
            // Overwrite every byte before clearing the map
            for ((_, blob) in wrappedKeyStore) {
                blob.fill(0)
            }
            wrappedKeyStore.clear()
        }

        // 2. Destroy the master key in Android Keystore
        try {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (ks.containsAlias(MASTER_KEY_ALIAS)) {
                ks.deleteEntry(MASTER_KEY_ALIAS)
            }
        } catch (_: Exception) {
            // Best-effort: if the keystore is unreachable the keys are
            // already inaccessible.
        }
    }

    // ── Internal helpers ────────────────────────────────────────────────

    /**
     * Returns the existing master wrapping key from Android Keystore, or
     * generates a new AES-256-GCM key if none exists yet.
     */
    private fun getOrCreateMasterKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

        ks.getKey(MASTER_KEY_ALIAS, null)?.let { return it as SecretKey }

        val paramSpec = KeyGenParameterSpec.Builder(
            MASTER_KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(AES_KEY_LENGTH_BITS)
            .build()

        val keyGen = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE
        )
        keyGen.init(paramSpec)
        return keyGen.generateKey()
    }

    // ── Memory hygiene ──────────────────────────────────────────────────

    /**
     * Explicitly zeros out the encoded bytes of a [SecretKey].
     * Call this when a call ends to remove key material from memory.
     *
     * NOTE: This only works for [SecretKeySpec]-based keys (software keys).
     * Android Keystore keys don't expose raw bytes — they are already
     * protected by the TEE/StrongBox.
     */
    fun zeroizeKey(key: SecretKey?) {
        if (key == null) return
        try {
            val encoded = key.encoded
            if (encoded != null) {
                Arrays.fill(encoded, 0)
            }
        } catch (e: Exception) {
            // Keystore-backed keys throw on .encoded — that's fine,
            // they never expose raw bytes anyway.
            Log.d(TAG, "Key zeroization not applicable (hardware-backed)")
        }
    }

    /**
     * Wipes all in-memory active key references. Call this on panic wipe
     * or app exit for defense-in-depth.
     */
    fun clearActiveKeyMaterial() {
        deleteAllKeys()   // wipe stored keys
        System.gc()       // hint GC to collect any orphaned key objects
    }
}
