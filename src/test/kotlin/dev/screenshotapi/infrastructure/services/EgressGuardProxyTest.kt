package dev.screenshotapi.infrastructure.services

import com.microsoft.playwright.Playwright
import com.sun.net.httpserver.HttpServer
import dev.screenshotapi.core.domain.entities.ScreenshotRequest
import dev.screenshotapi.core.ports.output.StorageOutputPort
import dev.screenshotapi.core.ports.output.UrlSecurityPort
import dev.screenshotapi.core.ports.output.UrlValidationResult
import dev.screenshotapi.infrastructure.config.EgressPolicy
import dev.screenshotapi.infrastructure.config.ScreenshotConfig
import dev.screenshotapi.infrastructure.config.WebhookConfig
import dev.screenshotapi.infrastructure.plugins.createWebhookHttpClient
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * 127.0.0.2 plays the public internet and 127.0.0.1 the internal network.
 */
class EgressGuardProxyTest {

    private val hits = CopyOnWriteArrayList<String>()
    private val internal = server("127.0.0.1", 0) { "INTERNAL" to null }
    private val port = internal.address.port
    private val dnsAnswers = ArrayDeque<String>()
    private val public = server("127.0.0.2", port) { path ->
        when (path) {
            "/redirect" -> "" to "http://127.0.0.1:$port/from-redirect"
            "/page" -> """<body>ok
                <iframe src="http://127.0.0.1:$port/from-iframe"></iframe>
                <img src="http://localhost:$port/from-image">
                <img src="http://public.test:$port/public-image">
                <script>fetch("http://127.0.0.1:$port/from-fetch",{mode:"no-cors"});
                new WebSocket("ws://127.0.0.1:$port/from-websocket")</script></body>""" to null
            else -> "PUBLIC" to null
        }
    }
    private val policy = object {
        val value = mockk<EgressPolicy>().also {
            io.mockk.every { it.isPortAllowed(any()) } answers { firstArg<Int>() == port }
            io.mockk.every { it.isAddressAllowed(any()) } answers { firstArg<InetAddress>().hostAddress == "127.0.0.2" }
        }
    }.value
    private val proxy = EgressGuardProxy(policy) { host ->
        listOf(InetAddress.getByName(if (host == "public.test") dnsAnswers.removeFirstOrNull() ?: "127.0.0.2" else host))
    }
    private val client = createWebhookHttpClient(proxy, WebhookConfig(1, 1, 1, listOf(1), listOf(1), 5))

    private fun server(host: String, port: Int, reply: (String) -> Pair<String, String?>): HttpServer =
        HttpServer.create(InetSocketAddress(host, port), 0).apply {
            executor = Executors.newCachedThreadPool()
            createContext("/") { exchange ->
                val (body, location) = reply(exchange.requestURI.path)
                hits += "$host${exchange.requestURI.path}"
                exchange.responseHeaders.add("Content-Type", "text/html")
                location?.let { exchange.responseHeaders.add("Location", it) }
                val bytes = body.toByteArray()
                exchange.sendResponseHeaders(if (location != null) 302 else 200, if (bytes.isEmpty()) -1 else bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
            start()
        }

    @AfterEach
    fun tearDown() {
        client.close(); proxy.close(); internal.stop(0); public.stop(0)
    }

    private fun assertInternalUntouched() = assertEquals(emptyList<String>(), hits.filter { it.startsWith("127.0.0.1/") })

    @Test
    fun `allowed hosts work and internal ones are refused`() = runBlocking {
        assertEquals("PUBLIC", client.post("http://public.test:$port/hook") { setBody("{}") }.bodyAsText())
        assertEquals(403, client.get("http://127.0.0.1:$port/secret").status.value)
        assertInternalUntouched()
    }

    @Test
    fun `webhook client does not follow redirects`() = runBlocking {
        assertEquals(302, client.get("http://public.test:$port/redirect").status.value)
        assertInternalUntouched()
    }

    @Test
    fun `a host that later resolves to an internal address is refused`() = runBlocking {
        dnsAnswers += listOf("127.0.0.2", "127.0.0.1")
        assertEquals(200, client.get("http://public.test:$port/a").status.value)
        assertEquals(403, client.get("http://public.test:$port/b").status.value)
        assertInternalUntouched()
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "BROWSER_TESTS", matches = "true")
    fun `chromium cannot reach the internal network from a captured page`() = runBlocking {
        val storage = mockk<StorageOutputPort>()
        coEvery { storage.upload(any(), any(), any()) } returns "stored"
        val security = mockk<UrlSecurityPort>()
        coEvery { security.validateUrl(any()) } returns UrlValidationResult(isValid = true)
        val service = ScreenshotServiceImpl(storage, ScreenshotConfig.load().copy(networkIdleTimeout = 5000), security, proxy)

        val result = service.takeScreenshot(ScreenshotRequest(url = "http://public.test:$port/page"))
        assertEquals("stored", result.url)
        assertTrue("127.0.0.2/public-image" in hits, "allowed subresources must load: $hits")

        runCatching { service.takeScreenshot(ScreenshotRequest(url = "http://public.test:$port/redirect")) }
        assertTrue("127.0.0.2/redirect" in hits)
        assertInternalUntouched()
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "BROWSER_TESTS", matches = "true")
    fun `the same page does reach the internal network without the proxy`() {
        Playwright.create().use { playwright ->
            playwright.chromium().launch().use { it.newPage().navigate("http://127.0.0.2:$port/redirect") }
        }
        assertTrue("127.0.0.1/from-redirect" in hits)
    }
}
