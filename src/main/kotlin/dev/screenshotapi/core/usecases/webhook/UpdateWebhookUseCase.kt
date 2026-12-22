package dev.screenshotapi.core.usecases.webhook

import dev.screenshotapi.core.domain.entities.WebhookConfiguration
import dev.screenshotapi.core.domain.entities.WebhookEvent
import dev.screenshotapi.core.domain.exceptions.ResourceNotFoundException
import dev.screenshotapi.core.domain.exceptions.ValidationException
import dev.screenshotapi.core.domain.repositories.WebhookConfigurationRepository
import kotlinx.datetime.Clock

class UpdateWebhookUseCase(
    private val webhookRepository: WebhookConfigurationRepository,
    private val webhookUrlValidator: WebhookUrlValidator
) {
    suspend fun invoke(
        webhookId: String,
        userId: String,
        url: String? = null,
        events: Set<WebhookEvent>? = null,
        description: String? = null,
        isActive: Boolean? = null
    ): WebhookConfiguration {
        val existingWebhook = webhookRepository.findById(webhookId)
            ?: throw ResourceNotFoundException("Webhook", webhookId)
        
        if (existingWebhook.userId != userId) {
            throw ValidationException.UnauthorizedAccess("webhook", webhookId)
        }
        
        url?.let { webhookUrlValidator.validate(it) }
        
        val updatedWebhook = existingWebhook.copy(
            url = url ?: existingWebhook.url,
            events = events ?: existingWebhook.events,
            description = description ?: existingWebhook.description,
            isActive = isActive ?: existingWebhook.isActive,
            updatedAt = Clock.System.now()
        )
        
        return webhookRepository.update(updatedWebhook)
    }
}