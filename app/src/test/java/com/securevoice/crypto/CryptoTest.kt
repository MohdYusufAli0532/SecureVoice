package com.securevoice.crypto

import org.junit.Assert.*
import org.junit.Test
import javax.crypto.spec.SecretKeySpec

/**
 * Unit tests for the SecureVoice crypto layer.
 *
 * These tests run on the **JVM** (no Android device required) and exercise
 * [KeyManager.deriveKey], [KeyManager.keyFingerprint],
 * [AudioEncryptionManager.encrypt], and [AudioEncryptionManager.decrypt].
 *
 * NOTE: [KeyManager.saveKey] / [loadKey] / [deleteAllKeys] depend on the
 * Android Keystore and must be tested via **instrumented tests** on a device
 * or emulator. They are intentionally excluded here.
 */
class CryptoTest {

    // ─────────────────────────────────────────────────────────────────────
    // Helper: quickly derive a key with a fixed salt for test determinism.
    // ─────────────────────────────────────────────────────────────────────
    private fun deriveTestKey(passphrase: String, salt: ByteArray = ByteArray(16)): SecretKeySpec {
        return KeyManager.deriveKey(passphrase, salt) as SecretKeySpec
    }

    // =====================================================================
    //  Key derivation tests
    // =====================================================================

    @Test
    fun `deriveKey produces a 256-bit AES key`() {
        val key = deriveTestKey("correct horse battery staple")
        assertEquals("AES", key.algorithm)
        assertEquals(32, key.encoded.size)   // 256 bits = 32 bytes
    }

    @Test
    fun `deriveKey is deterministic for same passphrase and salt`() {
        val salt = KeyManager.generateSalt()
        val key1 = KeyManager.deriveKey("my-secret", salt)
        val key2 = KeyManager.deriveKey("my-secret", salt)
        assertArrayEquals(key1.encoded, key2.encoded)
    }

    @Test
    fun `deriveKey produces different keys for different passphrases`() {
        val salt = KeyManager.generateSalt()
        val key1 = KeyManager.deriveKey("passphrase-A", salt)
        val key2 = KeyManager.deriveKey("passphrase-B", salt)
        assertFalse(key1.encoded.contentEquals(key2.encoded))
    }

    @Test
    fun `deriveKey produces different keys for different salts`() {
        val salt1 = KeyManager.generateSalt()
        val salt2 = KeyManager.generateSalt()
        val key1 = KeyManager.deriveKey("same-passphrase", salt1)
        val key2 = KeyManager.deriveKey("same-passphrase", salt2)
        assertFalse(key1.encoded.contentEquals(key2.encoded))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `deriveKey rejects empty passphrase`() {
        deriveTestKey("")
    }

    @Test(expected = IllegalArgumentException::class)
    fun `deriveKey rejects wrong salt length`() {
        KeyManager.deriveKey("pass", ByteArray(8))
    }

    // =====================================================================
    //  Salt generation tests
    // =====================================================================

    @Test
    fun `generateSalt returns 16 bytes`() {
        val salt = KeyManager.generateSalt()
        assertEquals(16, salt.size)
    }

    @Test
    fun `generateSalt produces unique values`() {
        val salts = List(100) { KeyManager.generateSalt() }
        // With 16 random bytes, collisions are astronomically unlikely
        assertEquals(100, salts.map { it.toList() }.toSet().size)
    }

    // =====================================================================
    //  Fingerprint tests
    // =====================================================================

    @Test
    fun `keyFingerprint returns 8 hex characters`() {
        val key = deriveTestKey("fingerprint-test")
        val fp = KeyManager.keyFingerprint(key)
        assertEquals(8, fp.length)
        assertTrue("Fingerprint should be lowercase hex") {
            fp.all { it in '0'..'9' || it in 'a'..'f' }
        }
    }

    @Test
    fun `keyFingerprint is deterministic`() {
        val key = deriveTestKey("deterministic")
        assertEquals(KeyManager.keyFingerprint(key), KeyManager.keyFingerprint(key))
    }

    @Test
    fun `different keys produce different fingerprints`() {
        val fp1 = KeyManager.keyFingerprint(deriveTestKey("alpha"))
        val fp2 = KeyManager.keyFingerprint(deriveTestKey("bravo"))
        assertNotEquals(fp1, fp2)
    }

    // =====================================================================
    //  Encrypt → Decrypt round-trip tests
    // =====================================================================

    @Test
    fun `encrypt then decrypt returns original bytes`() {
        val key = deriveTestKey("round-trip")
        val original = "Hello, SecureVoice!".toByteArray()

        val encrypted = AudioEncryptionManager.encrypt(original, key)
        val decrypted = AudioEncryptionManager.decrypt(encrypted, key)

        assertNotNull("Decryption should succeed with correct key", decrypted)
        assertArrayEquals(original, decrypted)
    }

    @Test
    fun `encrypt then decrypt works for large frames`() {
        val key = deriveTestKey("large-frame")
        // Simulate a 20 ms Opus frame at 48 kHz stereo ≈ 3840 bytes
        val original = ByteArray(3840) { (it % 256).toByte() }

        val encrypted = AudioEncryptionManager.encrypt(original, key)
        val decrypted = AudioEncryptionManager.decrypt(encrypted, key)

        assertNotNull(decrypted)
        assertArrayEquals(original, decrypted)
    }

    @Test
    fun `encrypt produces output larger than input by nonce plus tag`() {
        val key = deriveTestKey("size-check")
        val original = ByteArray(100)

        val encrypted = AudioEncryptionManager.encrypt(original, key)
        // 12 (nonce) + 100 (ciphertext) + 16 (tag) = 128
        assertEquals(128, encrypted.size)
    }

    @Test
    fun `encrypt produces different ciphertext each time due to random nonce`() {
        val key = deriveTestKey("nonce-uniqueness")
        val original = "same-input".toByteArray()

        val enc1 = AudioEncryptionManager.encrypt(original, key)
        val enc2 = AudioEncryptionManager.encrypt(original, key)

        assertFalse(
            "Two encryptions of the same plaintext must differ (random nonce)",
            enc1.contentEquals(enc2)
        )
    }

    // =====================================================================
    //  Wrong key → null (alien mode) tests
    // =====================================================================

    @Test
    fun `decrypt with wrong key returns null`() {
        val correctKey = deriveTestKey("correct-key")
        val wrongKey = deriveTestKey("wrong-key")

        val encrypted = AudioEncryptionManager.encrypt(
            "secret audio".toByteArray(), correctKey
        )
        val result = AudioEncryptionManager.decrypt(encrypted, wrongKey)

        assertNull("Wrong key must return null (alien mode trigger)", result)
    }

    @Test
    fun `decrypt with tampered ciphertext returns null`() {
        val key = deriveTestKey("tamper-test")
        val encrypted = AudioEncryptionManager.encrypt(
            "pristine audio".toByteArray(), key
        )

        // Flip a byte in the ciphertext portion (after the 12-byte nonce)
        encrypted[20] = (encrypted[20].toInt() xor 0xFF).toByte()

        val result = AudioEncryptionManager.decrypt(encrypted, key)
        assertNull("Tampered data must return null", result)
    }

    @Test
    fun `decrypt with truncated frame returns null`() {
        val key = deriveTestKey("truncated")
        val result = AudioEncryptionManager.decrypt(ByteArray(10), key)
        assertNull("Frame shorter than nonce+tag must return null", result)
    }

    @Test
    fun `decrypt with empty array returns null`() {
        val key = deriveTestKey("empty")
        assertNull(AudioEncryptionManager.decrypt(ByteArray(0), key))
    }

    // =====================================================================
    //  Edge case: encrypt rejects empty frame
    // =====================================================================

    @Test(expected = IllegalArgumentException::class)
    fun `encrypt rejects empty frame`() {
        val key = deriveTestKey("empty-frame")
        AudioEncryptionManager.encrypt(ByteArray(0), key)
    }
}
