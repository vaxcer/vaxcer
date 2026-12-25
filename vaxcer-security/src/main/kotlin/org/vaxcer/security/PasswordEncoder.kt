package org.vaxcer.security

import at.favre.lib.crypto.bcrypt.BCrypt

/**
 * Hashes passwords and checks them against stored hashes. Both functions use the CPU for a long time by design.
 * Call them off the event loop, for example inside `blocking { }`.
 */
public interface PasswordEncoder {
    /** Returns a new salted hash to store. */
    public fun encode(password: String): String

    /** Returns true if [password] produces [hash]. Returns false if [hash] has an unknown format. */
    public fun matches(password: String, hash: String): Boolean
}

/**
 * Hashes passwords with bcrypt. Each increment of [cost] doubles the time to compute a hash.
 *
 * bcrypt reads only the first 72 bytes of a password. [encode] rejects a longer password in UTF-8, and [matches] returns false for it.
 */
public class BCryptPasswordEncoder(private val cost: Int = 12) : PasswordEncoder {
    init {
        require(cost in BCrypt.MIN_COST..BCrypt.MAX_COST) { "The bcrypt cost must be from ${BCrypt.MIN_COST} to ${BCrypt.MAX_COST}: $cost" }
    }

    override fun encode(password: String): String {
        require(!tooLong(password)) { "A bcrypt password must not be longer than $MAX_BYTES bytes in UTF-8" }
        return BCrypt.withDefaults().hashToString(cost, password.toCharArray())
    }

    override fun matches(password: String, hash: String): Boolean =
        hash.isNotEmpty() && !tooLong(password) && BCrypt.verifyer().verify(password.toCharArray(), hash).verified

    private fun tooLong(password: String) = password.toByteArray().size > MAX_BYTES

    private companion object {
        const val MAX_BYTES = BCrypt.Version.MAX_PW_LENGTH_BYTE
    }
}
