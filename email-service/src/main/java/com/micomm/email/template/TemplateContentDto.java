package com.micomm.email.template;

import java.time.OffsetDateTime;

/** A template's content on one channel: EMAIL has a subject and an HTML body, SMS / WHATSAPP text only. */
public record TemplateContentDto(String channel, String subject, String body, OffsetDateTime updatedAt) {
}
