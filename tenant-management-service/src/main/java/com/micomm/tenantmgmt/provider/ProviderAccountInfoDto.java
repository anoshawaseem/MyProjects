package com.micomm.tenantmgmt.provider;

import java.util.UUID;

/**
 * A provider account without its secret, for email-service's webhook checks (internal endpoint
 * only): whose it is, and the key that verifies its SendGrid event webhook (null until set).
 */
public record ProviderAccountInfoDto(
        UUID id,
        UUID clubId,
        String providerTypeCode,
        String status,
        String eventWebhookVerificationKey
) {}
