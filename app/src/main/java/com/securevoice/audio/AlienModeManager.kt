package com.securevoice.audio

/**
 * AlienModeManager — applies audio distortion effects to encrypted garbage
 * bytes so that a wrong-key scenario sounds dramatically "alien" rather
 * than just random static.
 *
 * ## Effect: Frequency Inversion
 * For 16-bit PCM mono audio, each sample is a signed 16-bit little-endian
 * value. Frequency inversion is achieved by:
 *   1. XOR-ing each byte with `0x80` — flips the sign bit, shifting the
 *      spectral centroid
 *   2. Reversing each 2-byte sample pair — inverts the byte order, which
 *      further garbles the waveform in a distinctly "alien" way
 *
 * The result sounds like a warbling, underwater, distinctly non-human voice.
 *
 * Thread-safety: all functions are pure and stateless.
 */
object AlienModeManager {

    /**
     * Applies frequency-inversion alien effect to raw (encrypted) bytes
     * so they produce a dramatic sci-fi distortion when played as PCM audio.
     *
     * @param rawBytes The encrypted ciphertext bytes (or any byte array).
     * @return Processed bytes the same length as [rawBytes], suitable for
     *         writing directly to an [android.media.AudioTrack].
     */
    fun applyAlienEffect(rawBytes: ByteArray): ByteArray {
        if (rawBytes.isEmpty()) return rawBytes

        val result = ByteArray(rawBytes.size)

        // Process in 2-byte (16-bit sample) chunks
        var i = 0
        while (i + 1 < rawBytes.size) {
            // XOR each byte with 0x80 (flip sign bit) and reverse the pair
            result[i]     = (rawBytes[i + 1].toInt() xor 0x80).toByte()
            result[i + 1] = (rawBytes[i].toInt()     xor 0x80).toByte()
            i += 2
        }

        // Handle trailing odd byte (if frame size is odd — shouldn't happen
        // with 16-bit PCM, but defensive)
        if (i < rawBytes.size) {
            result[i] = (rawBytes[i].toInt() xor 0x80).toByte()
        }

        return result
    }

    /**
     * Generates pure alien noise from an encrypted payload by applying
     * additional amplitude modulation on top of frequency inversion.
     * This creates a pulsing, rhythmic alien chatter effect.
     *
     * @param rawBytes     The encrypted ciphertext bytes.
     * @param frameIndex   The sequential frame number — used to vary the
     *                     modulation phase so the effect evolves over time.
     * @return Processed bytes ready for AudioTrack playback.
     */
    fun applyAlienEffectEnhanced(rawBytes: ByteArray, frameIndex: Long): ByteArray {
        if (rawBytes.isEmpty()) return rawBytes

        // Start with basic frequency inversion
        val inverted = applyAlienEffect(rawBytes)

        // Apply a simple amplitude tremolo: scale samples by a sine-like
        // pattern that cycles every ~8 frames (160 ms at 20 ms/frame).
        // We approximate sin with a triangle wave for performance.
        val phase = ((frameIndex % 8).toInt())
        val scaleFactor = when {
            phase < 4 -> 0.3f + (phase * 0.175f)        // 0.3 → 0.825
            else      -> 1.0f - ((phase - 4) * 0.175f)  // 1.0 → 0.475
        }

        // Scale each 16-bit sample
        val result = ByteArray(inverted.size)
        var i = 0
        while (i + 1 < inverted.size) {
            // Read little-endian 16-bit sample
            val sample = (inverted[i].toInt() and 0xFF) or
                         (inverted[i + 1].toInt() shl 8)
            val scaled = (sample.toShort().toInt() * scaleFactor).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())

            // Write back little-endian
            result[i]     = (scaled and 0xFF).toByte()
            result[i + 1] = (scaled shr 8 and 0xFF).toByte()
            i += 2
        }
        if (i < inverted.size) {
            result[i] = inverted[i]
        }

        return result
    }
}
