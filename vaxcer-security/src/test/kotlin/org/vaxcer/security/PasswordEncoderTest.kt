package org.vaxcer.security

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class PasswordEncoderTest {
    private val encoder = BCryptPasswordEncoder(cost = 4)

    @Test
    fun `a password matches only its own hash and each hash has a new salt`() {
        val hash = encoder.encode("correct horse")

        assertTrue(encoder.matches("correct horse", hash))
        assertFalse(encoder.matches("Correct horse", hash))
        assertFalse(encoder.matches("", hash))
        assertNotEquals(hash, encoder.encode("correct horse"))
    }

    @Test
    fun `it verifies hashes from other bcrypt implementations and rejects other formats`() {
        // Test vector from the original jBCrypt suite. 2b and 2y differ from 2a only in the prefix for this input.
        val hash = "\$2a\$06\$m0CrhHm10qJ3lXRY.5zDGO3rS2KdeeWLuGmsfGlMfOxih58VYVfxe"
        for (prefix in listOf("2a", "2b", "2y")) assertTrue(encoder.matches("a", hash.replaceFirst("2a", prefix)))
        for (invalid in listOf("", "a", "{noop}a", hash.dropLast(1))) assertFalse(encoder.matches("a", invalid))
    }

    @Test
    fun `it rejects a password over 72 bytes because bcrypt would ignore the rest`() {
        val longest = "가".repeat(24)
        assertEquals(72, longest.toByteArray().size)
        val hash = encoder.encode(longest)

        assertTrue(encoder.matches(longest, hash))
        assertFalse(encoder.matches(longest + "x", hash))
        assertFailsWith<IllegalArgumentException> { encoder.encode(longest + "x") }
    }
}
