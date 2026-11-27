package app.example.pricetracker.server

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

object Security {
    private val random = SecureRandom()
    private const val ITERATIONS = 210_000
    private const val SEP = '$'
    // No look-alike characters (0/O, 1/I/L) so an invite code can be read out loud or typed from a screen.
    private const val CODE_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"

    fun newId(): String = java.util.UUID.randomUUID().toString()

    fun newToken(): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))

    fun newInviteCode(): String = (1..10).map { CODE_ALPHABET[random.nextInt(CODE_ALPHABET.length)] }.joinToString("")

    /** Tokens and invite codes are random, so a fast hash is enough to keep them unusable if the database leaks. */
    fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    fun hashPassword(password: String, iterations: Int = ITERATIONS): String {
        val salt = ByteArray(16).also(random::nextBytes)
        val hash = pbkdf2(password, salt, iterations)
        val b64 = Base64.getEncoder()
        return listOf("pbkdf2", iterations.toString(), b64.encodeToString(salt), b64.encodeToString(hash)).joinToString(SEP.toString())
    }

    fun verifyPassword(password: String, stored: String): Boolean {
        val parts = stored.split(SEP)
        if (parts.size != 4 || parts[0] != "pbkdf2") return false
        val iterations = parts[1].toIntOrNull() ?: return false
        val b64 = Base64.getDecoder()
        val salt = runCatching { b64.decode(parts[2]) }.getOrNull() ?: return false
        val expected = runCatching { b64.decode(parts[3]) }.getOrNull() ?: return false
        return MessageDigest.isEqual(pbkdf2(password, salt, iterations), expected)
    }

    /** At most a few hashes run at once: each is slow and CPU bound, so a burst of logins queues instead of starving everything. */
    private val hashing = java.util.concurrent.Semaphore(4)

    private fun pbkdf2(password: String, salt: ByteArray, iterations: Int): ByteArray {
        hashing.acquire()
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(PBEKeySpec(password.toCharArray(), salt, iterations, 256)).encoded
        } finally {
            hashing.release()
        }
    }
}

/**
 * Counts events per key within a time window (failed logins per username+address, failed logins per address, sign-up
 * attempts per address) so a password or an invite code cannot be guessed at full speed. Expired entries are purged
 * when the table grows, so random keys cannot fill memory.
 */
class LoginLimiter(
    private val now: () -> Long,
    private val maxFailures: Int = 10,
    private val windowMillis: Long = 15 * 60_000L,
) {
    private val failures = HashMap<String, MutableList<Long>>()

    @Synchronized fun blocked(key: String): Boolean {
        if (failures.size > PURGE_ABOVE) purgeExpired()
        val list = failures[key] ?: return false
        list.removeAll { it < now() - windowMillis }
        if (list.isEmpty()) failures.remove(key)
        return list.size >= maxFailures
    }

    @Synchronized fun fail(key: String) { failures.getOrPut(key) { mutableListOf() }.add(now()) }
    @Synchronized fun succeed(key: String) { failures.remove(key) }

    private fun purgeExpired() {
        val cutoff = now() - windowMillis
        failures.values.removeAll { list -> list.removeAll { it < cutoff }; list.isEmpty() }
    }

    /** Number of keys currently tracked (for tests). */
    @Synchronized fun size(): Int = failures.size

    private companion object { const val PURGE_ABOVE = 1_000 }
}
