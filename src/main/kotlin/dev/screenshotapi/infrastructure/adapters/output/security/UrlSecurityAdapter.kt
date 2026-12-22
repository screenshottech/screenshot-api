package dev.screenshotapi.infrastructure.adapters.output.security

import dev.screenshotapi.core.ports.output.SecurityRisk
import dev.screenshotapi.core.ports.output.UrlSecurityPort
import dev.screenshotapi.core.ports.output.UrlValidationResult
import dev.screenshotapi.infrastructure.config.EgressPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.net.InetAddress
import java.net.URI

/**
 * Rejects unsafe URLs early, with a clear reason for the caller.
 * Redirects and DNS changes after this check are enforced by EgressGuardProxy.
 */
class UrlSecurityAdapter(
    private val policy: EgressPolicy,
    private val resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() }
) : UrlSecurityPort {

    private val logger = LoggerFactory.getLogger(this::class.java)

    override suspend fun validateUrl(url: String): UrlValidationResult = withContext(Dispatchers.IO) {
        val uri = try {
            URI(url.trim())
        } catch (e: Exception) {
            return@withContext rejected("Invalid URL format", SecurityRisk.INVALID_URL_FORMAT)
        }

        val defaultPort = when (uri.scheme?.lowercase()) {
            "http" -> 80
            "https" -> 443
            else -> return@withContext rejected("Only http and https URLs are allowed", SecurityRisk.BLOCKED_SCHEME)
        }
        val host = uri.host
            ?: return@withContext rejected("Missing hostname", SecurityRisk.INVALID_URL_FORMAT)

        val port = if (uri.port != -1) uri.port else defaultPort
        if (!policy.isPortAllowed(port)) {
            return@withContext rejected("Port $port is not allowed", SecurityRisk.BLOCKED_PORT)
        }

        val addresses = try {
            resolve(host.removeSurrounding("[", "]"))
        } catch (e: Exception) {
            return@withContext rejected("DNS resolution failed", SecurityRisk.RESOLVE_FAILURE)
        }

        val blocked = addresses.firstOrNull { !policy.isAddressAllowed(it) }
        if (blocked != null) {
            logger.warn("Blocked URL resolving to a non-public address: $host -> ${blocked.hostAddress}")
            val risk = when {
                blocked.isLoopbackAddress -> SecurityRisk.LOCALHOST_ACCESS
                blocked.isLinkLocalAddress -> SecurityRisk.CLOUD_METADATA_ACCESS
                else -> SecurityRisk.PRIVATE_IP_ACCESS
            }
            return@withContext rejected("Access to non-public addresses is blocked", risk)
        }

        UrlValidationResult(isValid = true, resolvedIp = addresses.first().hostAddress, finalUrl = url)
    }

    private fun rejected(reason: String, risk: SecurityRisk) =
        UrlValidationResult(isValid = false, reason = reason, securityRisk = risk)
}
