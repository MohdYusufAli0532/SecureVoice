package com.securevoice.crypto

import kotlin.math.ln
import kotlin.math.log2

/**
 * PassphraseValidator — evaluates passphrase strength with entropy estimation,
 * minimum length enforcement, and dictionary-word detection.
 *
 * ## Entropy calculation
 * Uses Shannon entropy based on character-class pool size:
 * - Lowercase only: pool = 26
 * - + Uppercase: pool = 52
 * - + Digits: pool = 62
 * - + Symbols: pool = 95
 * - Entropy (bits) = length × log2(pool)
 *
 * ## Strength levels
 * | Level  | Entropy      | Color  |
 * |--------|-------------|--------|
 * | Weak   | < 40 bits   | Red    |
 * | Fair   | 40–59 bits  | Orange |
 * | Good   | 60–79 bits  | Yellow |
 * | Strong | ≥ 80 bits   | Green  |
 */
object PassphraseValidator {

    /** Minimum recommended passphrase length. */
    const val MIN_LENGTH = 12

    /** Common dictionary words that make terrible passphrases. */
    private val COMMON_WORDS = setOf(
        "password", "passphrase", "secret", "letmein", "welcome", "monkey",
        "dragon", "master", "qwerty", "login", "admin", "abc123", "123456",
        "iloveyou", "sunshine", "princess", "football", "charlie", "shadow",
        "michael", "jennifer", "trustno1", "hunter2", "mustang", "access",
        "hello", "batman", "superman", "securevoice", "android", "google",
        "samsung", "password1", "password123", "changeme", "default",
        "computer", "internet", "baseball", "soccer", "hockey", "killer",
        "pepper", "george", "zxcvbn", "asshole", "fuckyou", "whatever"
    )

    data class ValidationResult(
        val entropyBits: Double,
        val level: StrengthLevel,
        val warnings: List<String>
    )

    enum class StrengthLevel {
        WEAK, FAIR, GOOD, STRONG
    }

    /**
     * Validates a passphrase and returns entropy estimate, strength level,
     * and any warnings.
     */
    fun validate(passphrase: String): ValidationResult {
        val warnings = mutableListOf<String>()

        // Length check
        if (passphrase.length < MIN_LENGTH) {
            warnings.add("Minimum $MIN_LENGTH characters recommended")
        }

        // Dictionary word check
        val lower = passphrase.lowercase().trim()
        if (lower in COMMON_WORDS) {
            warnings.add("⚠️ This is a common/dictionary word")
        }

        // Check for common patterns
        if (lower.matches(Regex("^(.)\\1+$"))) {
            warnings.add("⚠️ Repeated character pattern")
        }
        if (lower.matches(Regex("^(012|123|234|345|456|567|678|789|890|abc|bcd|cde|def).*"))) {
            warnings.add("⚠️ Sequential pattern detected")
        }

        // Calculate entropy
        val entropy = calculateEntropy(passphrase)

        // Determine strength level
        val level = when {
            entropy < 40.0 -> StrengthLevel.WEAK
            entropy < 60.0 -> StrengthLevel.FAIR
            entropy < 80.0 -> StrengthLevel.GOOD
            else -> StrengthLevel.STRONG
        }

        // Add warning for weak entropy
        if (level == StrengthLevel.WEAK && passphrase.isNotEmpty()) {
            warnings.add("Low entropy — easy to brute-force")
        }

        return ValidationResult(entropy, level, warnings)
    }

    /**
     * Calculates the Shannon entropy in bits for the passphrase.
     *
     * Pool size is determined by which character classes are present:
     * - lowercase letters: 26
     * - uppercase letters: 26
     * - digits: 10
     * - symbols: 33
     */
    fun calculateEntropy(passphrase: String): Double {
        if (passphrase.isEmpty()) return 0.0

        var poolSize = 0
        if (passphrase.any { it.isLowerCase() }) poolSize += 26
        if (passphrase.any { it.isUpperCase() }) poolSize += 26
        if (passphrase.any { it.isDigit() }) poolSize += 10
        if (passphrase.any { !it.isLetterOrDigit() && !it.isWhitespace() }) poolSize += 33
        if (passphrase.any { it.isWhitespace() }) poolSize += 1

        if (poolSize == 0) poolSize = 26  // fallback

        return passphrase.length * log2(poolSize.toDouble())
    }

    /**
     * Returns a human-readable entropy string like "~68 bits".
     */
    fun entropyLabel(bits: Double): String {
        return "~${bits.toInt()} bits"
    }
}
