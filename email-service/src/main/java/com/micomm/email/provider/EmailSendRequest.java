package com.micomm.email.provider;

import java.util.Map;

/**
 * trackingArgs: values the provider should echo back in its delivery events for this message
 * (SendGrid custom_args), so an event can be matched to the recipient row. Empty: none.
 */
public record EmailSendRequest(
        String fromEmail,
        String toEmail,
        String subject,
        String htmlBody,
        String secretReference,  // plaintext API key / SMTP password
        String configJson,       // provider-specific config (host, port, etc.)
        Map<String, String> trackingArgs
) {

    public EmailSendRequest {
        trackingArgs = trackingArgs != null ? Map.copyOf(trackingArgs) : Map.of();
    }

    public EmailSendRequest(String fromEmail, String toEmail, String subject, String htmlBody,
            String secretReference, String configJson) {
        this(fromEmail, toEmail, subject, htmlBody, secretReference, configJson, Map.of());
    }
}
