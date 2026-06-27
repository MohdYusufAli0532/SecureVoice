package com.securevoice.crypto

import java.util.Arrays

/**
 * SecureString — a CharArray-backed string wrapper that can be securely
 * zeroed out when no longer needed.
 *
 * Unlike [String], which is immutable and stays in memory until GC collects
 * it (and even then the JVM may not zero the backing char[]), SecureString
 * holds a mutable [CharArray] that can be explicitly zeroed.
 *
 * ## Usage
 * ```kotlin
 * val secure = SecureString("my-secret-passphrase")
 * // ... use secure.toCharArray() for PBKDF2 ...
 * secure.clear()   // zeros the backing array immediately
 * ```
 *
 * ## GC safety net
 * [finalize] is overridden to zero the array if the caller forgot to call
 * [clear]. This is a **best-effort** fallback — always call [clear] explicitly.
 *
 * Thread-safety: NOT thread-safe. Use external synchronization if shared.
 */
class SecureString private constructor(private val chars: CharArray) : AutoCloseable {

    @Volatile
    private var cleared = false

    companion object {
        /** Creates a SecureString from a regular String. */
        fun from(value: String): SecureString {
            return SecureString(value.toCharArray())
        }

        /** Creates a SecureString from a CharArray (makes a defensive copy). */
        fun from(value: CharArray): SecureString {
            return SecureString(value.copyOf())
        }
    }

    /** Returns a copy of the underlying char array. Caller must zero the copy when done. */
    fun toCharArray(): CharArray {
        check(!cleared) { "SecureString has been cleared" }
        return chars.copyOf()
    }

    /** Returns the length of the string. */
    val length: Int get() = chars.size

    /** Returns true if the string has been cleared. */
    fun isCleared(): Boolean = cleared

    /**
     * Zeros out the backing char array. After this call, the SecureString
     * is permanently unusable.
     */
    fun clear() {
        if (!cleared) {
            Arrays.fill(chars, '\u0000')
            cleared = true
        }
    }

    /** AutoCloseable support for use in try-with-resources / use {} blocks. */
    override fun close() = clear()

    /** Safety net: zero on GC if caller forgot to call clear(). */
    @Suppress("deprecation")
    protected fun finalize() {
        clear()
    }

    /** Never include the actual value in toString — security-sensitive. */
    override fun toString(): String = if (cleared) "[CLEARED]" else "[SecureString:${chars.size}]"

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SecureString) return false
        if (cleared || other.cleared) return false
        return chars.contentEquals(other.chars)
    }

    override fun hashCode(): Int = if (cleared) 0 else chars.contentHashCode()
}
