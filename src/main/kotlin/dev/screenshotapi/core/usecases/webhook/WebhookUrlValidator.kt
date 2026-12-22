package dev.screenshotapi.core.usecases.webhook

import dev.screenshotapi.core.domain.exceptions.ValidationException
import dev.screenshotapi.core.ports.output.UrlSecurityPort
import java.net.URI

class WebhookUrlValidator(private val urlSecurityPort: UrlSecurityPort) {

    suspend fun validate(url: String) {
        if (url.length > MAX_URL_LENGTH) {
            throw ValidationException.InvalidRange("url", max = MAX_URL_LENGTH)
        }
        val uri = runCatching { URI(url) }.getOrNull()
        val scheme = uri?.scheme?.lowercase()
        if (uri?.host == null || scheme !in setOf("http", "https")) {
            throw ValidationException.InvalidFormat("url", "must be a valid http:// or https:// URL")
        }
        if (scheme == "http" && uri.host !in setOf("localhost", "127.0.0.1")) {
            throw ValidationException.Custom("HTTP webhooks are only allowed for localhost", "url")
        }
        val result = urlSecurityPort.validateUrl(url)
        if (!result.isValid) {
            throw ValidationException.Custom("Webhook URL is not allowed: ${result.reason}", "url")
        }
    }

    private companion object {
        const val MAX_URL_LENGTH = 2048
    }
}
