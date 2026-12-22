package dev.screenshotapi.infrastructure.config

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class JwtSecretTest {

    @Test
    fun `missing, weak or published secrets are rejected outside local`() {
        val rejected = listOf(null, "", "short", "a".repeat(32), "your-super-secret-jwt-key-for-production-change-this")
        for (environment in Environment.entries - Environment.LOCAL) {
            rejected.forEach { secret ->
                assertThrows(IllegalStateException::class.java, { AuthConfig.loadJwtSecret(environment, secret) }, "$environment $secret")
            }
        }
    }

    @Test
    fun `strong secrets are used as given`() {
        val secret = "q3J0b2xkLXNlY3JldC1mb3ItdGVzdGluZy1vbmx5+/=="
        assertEquals(secret, AuthConfig.loadJwtSecret(Environment.PRODUCTION, secret))
    }

    @Test
    fun `local generates a different secret each time`() {
        assertNotEquals(AuthConfig.loadJwtSecret(Environment.LOCAL, null), AuthConfig.loadJwtSecret(Environment.LOCAL, null))
    }
}
