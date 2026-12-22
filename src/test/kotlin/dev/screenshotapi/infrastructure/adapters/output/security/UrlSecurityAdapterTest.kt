package dev.screenshotapi.infrastructure.adapters.output.security

import dev.screenshotapi.core.domain.exceptions.ValidationException
import dev.screenshotapi.core.ports.output.SecurityRisk
import dev.screenshotapi.core.usecases.webhook.WebhookUrlValidator
import dev.screenshotapi.infrastructure.config.EgressPolicy
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.net.InetAddress

class UrlSecurityAdapterTest {

    private val dns = mapOf("public.test" to listOf("1.1.1.1"), "mixed.test" to listOf("1.1.1.1", "10.0.0.5"))
    private val adapter = UrlSecurityAdapter(EgressPolicy()) { host ->
        (dns[host] ?: listOf(host)).map(InetAddress::getByName)
    }

    private fun risk(url: String) = runBlocking { adapter.validateUrl(url).securityRisk }

    @Test
    fun `public urls are valid`() = assertEquals(null, risk("https://public.test/path?q=1"))

    @Test
    fun `unsafe urls are rejected with their risk`() {
        assertEquals(SecurityRisk.LOCALHOST_ACCESS, risk("http://127.0.0.1/"))
        assertEquals(SecurityRisk.LOCALHOST_ACCESS, risk("http://[::1]/"))
        assertEquals(SecurityRisk.CLOUD_METADATA_ACCESS, risk("http://169.254.169.254/latest/meta-data"))
        assertEquals(SecurityRisk.PRIVATE_IP_ACCESS, risk("https://mixed.test/"))
        assertEquals(SecurityRisk.BLOCKED_PORT, risk("http://public.test:5432/"))
        assertEquals(SecurityRisk.BLOCKED_SCHEME, risk("chrome://public.test/"))
        assertEquals(SecurityRisk.INVALID_URL_FORMAT, risk("https:///nohost"))
    }

    @Test
    fun `webhooks cannot point to internal hosts or fake localhost`() {
        val validator = WebhookUrlValidator(adapter)
        runBlocking { validator.validate("https://public.test/hook") }
        listOf("https://10.0.0.5/hook", "http://localhost.public.test/hook", "http://public.test/?localhost", "http://127.0.0.1/hook", "ftp://public.test")
            .forEach { url ->
                assertThrows(ValidationException::class.java, { runBlocking { validator.validate(url) } }, url)
            }
    }
}
