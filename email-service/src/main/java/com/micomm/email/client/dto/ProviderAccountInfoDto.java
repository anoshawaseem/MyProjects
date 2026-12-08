package com.micomm.email.client.dto;

import java.util.UUID;

/**
 * A provider account without its secret, for checking provider webhooks: whose it is, and the
 * key that verifies its SendGrid event webhook (null until the club sets it).
 */
public record ProviderAccountInfoDto(
        UUID id,
        UUID clubId,
        String providerTypeCode,
        String status,
        String eventWebhookVerificationKey
) {}
