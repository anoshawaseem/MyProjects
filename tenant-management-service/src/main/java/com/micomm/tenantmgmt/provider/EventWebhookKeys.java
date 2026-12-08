package com.micomm.tenantmgmt.provider;

import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.ECPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * The key that verifies a SendGrid account's signed Event Webhook, kept in the provider account's
 * config_json as "eventWebhookVerificationKey" (base64 DER public key, as SendGrid shows it). It is
 * a public key, so it is not a secret.
 */
final class EventWebhookKeys {

    static final String CONFIG_FIELD = "eventWebhookVerificationKey";

    private EventWebhookKeys() {
    }

    /** 400: the key cannot be used. */
    static class InvalidEventWebhookKeyException extends RuntimeException {
        InvalidEventWebhookKeyException(String message) {
            super(message);
        }
    }

    /** The key in the form email-service reads (base64, no PEM lines or spaces); checked to be an EC public key. */
    static String normalize(String key) {
        String base64 = key.replace("-----BEGIN PUBLIC KEY-----", "")
                .replace("-----END PUBLIC KEY-----", "")
                .replaceAll("\\s", "");
        try {
            if (KeyFactory.getInstance("EC").generatePublic(
                    new X509EncodedKeySpec(Base64.getDecoder().decode(base64))) instanceof ECPublicKey) {
                return base64;
            }
        } catch (IllegalArgumentException | GeneralSecurityException ex) {
            // falls through
        }
        throw new InvalidEventWebhookKeyException("This is not a SendGrid verification key. Copy it from SendGrid:"
                + " Settings > Mail Settings > Event Webhook, with Signature Verification turned on.");
    }

    /** The key stored in a config, or null. */
    static String read(ObjectMapper objectMapper, String configJson) {
        if (configJson == null || configJson.isBlank()) {
            return null;
        }
        try {
            JsonNode key = objectMapper.readTree(configJson).get(CONFIG_FIELD);
            return key != null && key.isTextual() && !key.asText().isBlank() ? key.asText() : null;
        } catch (JsonProcessingException ex) {
            return null;
        }
    }

    /** The config with the key set (or removed when key is null); every other field is kept. */
    static String write(ObjectMapper objectMapper, String configJson, String key) {
        try {
            JsonNode parsed = configJson == null || configJson.isBlank() ? null : objectMapper.readTree(configJson);
            ObjectNode config = parsed instanceof ObjectNode o ? o : objectMapper.createObjectNode();
            if (key == null) {
                config.remove(CONFIG_FIELD);
            } else {
                config.put(CONFIG_FIELD, key);
            }
            return objectMapper.writeValueAsString(config);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("This provider account's settings are not valid JSON", ex);
        }
    }
}
