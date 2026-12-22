package dev.screenshotapi.infrastructure.services

import dev.screenshotapi.infrastructure.config.EgressPolicy
import org.slf4j.LoggerFactory
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore

/**
 * Loopback HTTP proxy that every user-controlled request goes through.
 *
 * Checking a URL before opening it cannot stop SSRF on its own: redirects, iframes,
 * subresources and DNS rebinding all happen afterwards. Here each connection is resolved,
 * checked and then opened against the exact address that was checked.
 */
class EgressGuardProxy(
    private val policy: EgressPolicy,
    private val resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() }
) : AutoCloseable {

    private val logger = LoggerFactory.getLogger(this::class.java)
    private val executor = Executors.newVirtualThreadPerTaskExecutor()
    private val connections = Semaphore(MAX_CONNECTIONS)
    private val server = ServerSocket(0, 128, InetAddress.getByName("127.0.0.1"))

    val url: String = "http://127.0.0.1:${server.localPort}"

    init {
        Thread.ofPlatform().daemon().name("egress-guard-proxy").start {
            while (!server.isClosed) {
                val client = try {
                    server.accept()
                } catch (e: IOException) {
                    if (server.isClosed) break
                    logger.warn("Egress proxy accept failed: ${e.message}")
                    continue
                }
                if (!connections.tryAcquire()) {
                    client.close()
                    continue
                }
                executor.submit {
                    try {
                        client.use { handle(it) }
                    } catch (e: Exception) {
                        logger.debug("Egress proxy connection ended: ${e.message}")
                    } finally {
                        connections.release()
                    }
                }
            }
        }
    }

    private fun handle(client: Socket) {
        client.soTimeout = IDLE_TIMEOUT_MS
        val input = client.getInputStream().buffered()
        val output = client.getOutputStream()

        val head = readHead(input) ?: return output.respond("400 Bad Request")
        val requestLine = head.first().split(" ")
        if (requestLine.size != 3) return output.respond("400 Bad Request")
        val (method, target, version) = requestLine
        val isTunnel = method == "CONNECT"

        val uri = try {
            URI(if (isTunnel) "http://$target" else target)
        } catch (e: Exception) {
            return output.respond("400 Bad Request")
        }
        val host = uri.host
        if (host == null || (!isTunnel && uri.scheme?.lowercase() != "http")) return output.respond("400 Bad Request")
        val port = if (uri.port != -1) uri.port else 80

        val address = try {
            authorize(host, port)
        } catch (e: IOException) {
            return output.respond("502 Bad Gateway")
        }
        if (address == null) {
            logger.warn("Blocked outbound connection to $host:$port")
            return output.respond("403 Forbidden")
        }

        val upstream = Socket()
        upstream.use {
            try {
                upstream.connect(InetSocketAddress(address, port), CONNECT_TIMEOUT_MS)
            } catch (e: IOException) {
                return output.respond("502 Bad Gateway")
            }
            upstream.soTimeout = IDLE_TIMEOUT_MS

            if (isTunnel) {
                output.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                output.flush()
            } else {
                upstream.getOutputStream().write(originRequest(method, uri, version, head.drop(1)))
                upstream.getOutputStream().flush()
            }

            executor.submit {
                try {
                    input.copyTo(upstream.getOutputStream())
                    upstream.shutdownOutput()
                } catch (e: IOException) {
                    upstream.close()
                }
            }
            upstream.getInputStream().copyTo(output)
            output.flush()
        }
    }

    /** Every resolved address has to be allowed; the connection then uses that same address. */
    private fun authorize(host: String, port: Int): InetAddress? {
        if (!policy.isPortAllowed(port)) return null
        val addresses = resolve(host.removeSurrounding("[", "]"))
        return addresses.firstOrNull()?.takeIf { addresses.all(policy::isAddressAllowed) }
    }

    /** One request per connection, so a reused connection can never skip [authorize]. */
    private fun originRequest(method: String, uri: URI, version: String, headers: List<String>): ByteArray {
        val path = uri.rawPath.orEmpty().ifEmpty { "/" } + (uri.rawQuery?.let { "?$it" } ?: "")
        val forwarded = headers.filterNot { header ->
            header.substringBefore(":").trim().lowercase() in setOf("connection", "proxy-connection", "proxy-authorization")
        }
        return (listOf("$method $path $version") + forwarded + "Connection: close" + "" + "")
            .joinToString("\r\n").toByteArray(Charsets.ISO_8859_1)
    }

    private fun readHead(input: InputStream): List<String>? {
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) {
            val byte = input.read()
            if (byte == -1 || head.length >= MAX_HEAD_BYTES) return null
            head.append(byte.toChar())
        }
        return head.removeSuffix("\r\n\r\n").split("\r\n")
    }

    private fun OutputStream.respond(status: String) {
        write("HTTP/1.1 $status\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
        flush()
    }

    override fun close() {
        server.close()
        executor.shutdownNow()
    }

    private companion object {
        const val MAX_CONNECTIONS = 1024
        const val MAX_HEAD_BYTES = 64 * 1024
        const val CONNECT_TIMEOUT_MS = 10_000
        const val IDLE_TIMEOUT_MS = 60_000
    }
}
