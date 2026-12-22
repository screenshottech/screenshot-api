package dev.screenshotapi.core.usecases.auth

import dev.screenshotapi.core.domain.entities.Plan
import dev.screenshotapi.core.domain.entities.User
import dev.screenshotapi.core.domain.exceptions.AuthenticationException
import dev.screenshotapi.core.domain.repositories.PlanRepository
import dev.screenshotapi.core.domain.repositories.UserRepository
import dev.screenshotapi.infrastructure.adapters.output.security.BCryptHashingAdapter
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PasswordHashingTest {

    private val hashing = BCryptHashingAdapter()
    private val users = mockk<UserRepository>()
    private val saved = slot<User>()

    private fun register(password: String): User = runBlocking {
        val plans = mockk<PlanRepository>()
        coEvery { plans.findById("plan_free") } returns mockk<Plan>(relaxed = true)
        coEvery { users.findByEmail(any()) } returns null
        coEvery { users.save(capture(saved)) } answers { saved.captured }
        RegisterUserUseCase(users, plans, hashing)(RegisterUserRequest(email = "a@b.test", password = password, name = "A"))
        saved.captured
    }

    private fun login(user: User, password: String) = runBlocking {
        coEvery { users.findByEmail(any()) } returns user
        AuthenticateUserUseCase(users, hashing)(AuthenticateUserRequest("a@b.test", password))
    }

    @Test
    fun `passwords are stored with bcrypt and verified on login`() {
        val user = register("Aa1!secret")
        assertTrue(user.passwordHash!!.startsWith("\$2"))
        assertTrue(login(user, "Aa1!secret").success)
        assertThrows(AuthenticationException::class.java) { login(user, "wrong") }
    }

    @Test
    fun `legacy hashCode passwords no longer authenticate`() {
        val legacy = register("x").copy(passwordHash = "Aa1!secret".hashCode().toString())
        assertThrows(AuthenticationException::class.java) { login(legacy, "Aa1!secret") }
    }
}
