package com.sadique.dailyledger.security

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** Durable PIN guessing state for one account. [lockedUntil] is wall-clock millis. */
data class PinAttemptState(val failures: Int = 0, val lockedUntil: Long = 0L)

/**
 * Hashing for the optional app-lock PIN. The PIN itself is never stored.
 *
 * New hashes are versioned PBKDF2-HMAC-SHA256 with a fresh random salt for
 * every PIN: `pbkdf2-sha256$v2$<iterations>$<base64 salt>$<base64 hash>`.
 * The old single-round, static-salt SHA-256 hex format is still accepted by
 * [matches] only so an existing PIN keeps working; the lock screen replaces
 * it with the new format after the first successful unlock (see
 * [needsMigration]). This is a convenience lock for the app UI; ledger data
 * itself stays SQLCipher-encrypted.
 */
object PinLock {
    private const val LEGACY_SALT = "dailyledger-app-lock-v1:"
    private const val PREFIX = "pbkdf2-sha256"
    private const val VERSION = "v2"
    internal const val ITERATIONS = 210_000
    // A tampered settings value must not be able to make unlock hang forever.
    private const val MAX_ITERATIONS = 2_000_000
    private const val SALT_BYTES = 16
    private const val HASH_BYTES = 32

    /** Failed PIN entries allowed before the first cooldown starts. */
    internal const val FREE_FAILURES = 4

    fun hash(pin: String): String =
        hash(pin, ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }, ITERATIONS)

    internal fun hash(pin: String, salt: ByteArray, iterations: Int): String {
        val encoder = Base64.getEncoder().withoutPadding()
        return listOf(
            PREFIX, VERSION, iterations.toString(),
            encoder.encodeToString(salt), encoder.encodeToString(derive(pin, salt, iterations)),
        ).joinToString("$")
    }

    private fun derive(pin: String, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, iterations, HASH_BYTES * 8)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private class Parsed(val iterations: Int, val salt: ByteArray, val hash: ByteArray)

    private fun parse(storedHash: String): Parsed? {
        val parts = storedHash.split('$')
        if (parts.size != 5 || parts[0] != PREFIX || parts[1] != VERSION) return null
        val iterations = parts[2].toIntOrNull() ?: return null
        if (iterations !in 1..MAX_ITERATIONS) return null
        val decoder = Base64.getDecoder()
        val salt = runCatching { decoder.decode(parts[3]) }.getOrNull() ?: return null
        val hash = runCatching { decoder.decode(parts[4]) }.getOrNull() ?: return null
        if (salt.size !in SALT_BYTES..64 || hash.size != HASH_BYTES) return null
        return Parsed(iterations, salt, hash)
    }

    private fun legacyHash(pin: String): String =
        MessageDigest.getInstance("SHA-256").digest((LEGACY_SALT + pin).toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun isLegacy(storedHash: String): Boolean =
        storedHash.length == 64 && storedHash.all { it in '0'..'9' || it in 'a'..'f' }

    fun matches(pin: String, storedHash: String): Boolean {
        if (storedHash.isBlank() || pin.isEmpty()) return false
        parse(storedHash)?.let { parsed ->
            return MessageDigest.isEqual(derive(pin, parsed.salt, parsed.iterations), parsed.hash)
        }
        if (!isLegacy(storedHash)) return false
        return MessageDigest.isEqual(
            legacyHash(pin).toByteArray(Charsets.UTF_8),
            storedHash.toByteArray(Charsets.UTF_8),
        )
    }

    /** True when a hash that just matched should be re-stored in the current format. */
    fun needsMigration(storedHash: String): Boolean =
        isLegacy(storedHash) || (parse(storedHash)?.iterations ?: Int.MAX_VALUE) < ITERATIONS

    fun isValidFormat(pin: String): Boolean = pin.length in 4..8 && pin.all { it.isDigit() }

    /**
     * Cooldown after [failures] consecutive wrong PINs: the first
     * [FREE_FAILURES] are free, then 30s, 1m, 2m, 5m, 10m and 15m at most.
     * Short enough that a mistyped PIN is only a pause, long enough that
     * walking a 4-digit PIN through the lock screen is impractical.
     */
    internal fun cooldownMillis(failures: Int): Long = when (failures) {
        in Int.MIN_VALUE..FREE_FAILURES -> 0L
        5 -> 30_000L
        6 -> 60_000L
        7 -> 120_000L
        8 -> 300_000L
        9 -> 600_000L
        else -> 900_000L
    }

    fun remainingMillis(state: PinAttemptState, now: Long): Long =
        (state.lockedUntil - now).coerceAtLeast(0L)

    /**
     * The state after one more wrong PIN at [now]. Guesses made while a
     * cooldown is already running change nothing, so tapping through the
     * wait cannot extend it (the lock screen disables entry meanwhile).
     */
    internal fun recordFailure(state: PinAttemptState, now: Long): PinAttemptState {
        if (remainingMillis(state, now) > 0L) return state
        val failures = state.failures + 1
        return PinAttemptState(failures, now + cooldownMillis(failures))
    }
}
