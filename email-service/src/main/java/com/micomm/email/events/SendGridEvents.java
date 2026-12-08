package com.micomm.email.events;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Reads SendGrid Event Webhook posts: a JSON array of events, each with "event", "timestamp"
 * (Unix seconds), "sg_event_id", "sg_message_id", details depending on the event, and the
 * message's custom_args as top-level fields.
 * https://www.twilio.com/docs/sendgrid/for-developers/tracking-events/event
 */
public final class SendGridEvents {

    private SendGridEvents() {
    }

    /** One event, read into MiComm's terms; payload is the event as SendGrid sent it. */
    public record ProviderEvent(
            String providerEventId,
            String eventType,
            String eventSubtype,
            DeliveryOutcome outcome,
            String smtpStatus,
            String reason,
            OffsetDateTime eventAt,
            String providerMessageId,
            Optional<DeliveryTracking.Ref> ref,
            String payload) {
    }

    /** The events of a post. Events MiComm has no outcome for (e.g. group_resubscribe) are left out. */
    public static List<ProviderEvent> parse(JsonNode body) {
        if (body == null || !body.isArray()) {
            throw new IllegalArgumentException("Expected a JSON array of events");
        }
        List<ProviderEvent> events = new ArrayList<>(body.size());
        for (JsonNode node : body) {
            read(node).ifPresent(events::add);
        }
        return events;
    }

    static Optional<ProviderEvent> read(JsonNode e) {
        if (e == null || !e.isObject()) {
            return Optional.empty();
        }
        String type = text(e, "event");
        DeliveryOutcome outcome = outcome(type);
        if (outcome == null) {
            return Optional.empty();
        }
        long timestamp = e.path("timestamp").asLong(0);
        OffsetDateTime eventAt = (timestamp > 0 ? Instant.ofEpochSecond(timestamp) : Instant.now())
                .atOffset(ZoneOffset.UTC);

        Map<String, String> fields = new HashMap<>();
        e.fields().forEachRemaining(f -> {
            if (f.getValue().isValueNode()) {
                fields.put(f.getKey(), f.getValue().asText());
            }
        });

        return Optional.of(new ProviderEvent(
                truncate(text(e, "sg_event_id"), 100),
                truncate(type, 50),
                truncate(subtype(e, outcome), 50),
                outcome,
                truncate(text(e, "status"), 20),
                reason(e, outcome),
                eventAt,
                text(e, "sg_message_id"),
                DeliveryTracking.parse(fields),
                e.toString()));
    }

    /** SendGrid's event name to MiComm's outcome; null for events MiComm does not record. */
    static DeliveryOutcome outcome(String event) {
        if (event == null) {
            return null;
        }
        return switch (event) {
            case "processed" -> DeliveryOutcome.ACCEPTED;
            case "deferred" -> DeliveryOutcome.DEFERRED;
            case "delivered" -> DeliveryOutcome.DELIVERED;
            case "bounce" -> DeliveryOutcome.BOUNCED;
            case "dropped" -> DeliveryOutcome.DROPPED;
            case "open" -> DeliveryOutcome.OPENED;
            case "click" -> DeliveryOutcome.CLICKED;
            case "spamreport" -> DeliveryOutcome.COMPLAINED;
            case "unsubscribe", "group_unsubscribe" -> DeliveryOutcome.UNSUBSCRIBED;
            default -> null;
        };
    }

    private static String subtype(JsonNode e, DeliveryOutcome outcome) {
        return switch (outcome) {
            // "bounce" or "blocked" (a block is temporary and the address is not suppressed).
            case BOUNCED -> text(e, "type");
            case OPENED -> e.path("sg_machine_open").asBoolean(false) ? "machine" : null;
            case UNSUBSCRIBED -> "group_unsubscribe".equals(text(e, "event")) ? "group" : null;
            default -> null;
        };
    }

    /** Why it bounced / was dropped / was deferred, or the receiving server's answer. */
    private static String reason(JsonNode e, DeliveryOutcome outcome) {
        String reason = text(e, "reason");
        if (reason == null && (outcome == DeliveryOutcome.DELIVERED || outcome == DeliveryOutcome.DEFERRED)) {
            reason = text(e, "response");
        }
        return truncate(reason, 2000);
    }

    private static String text(JsonNode e, String field) {
        JsonNode v = e.get(field);
        if (v == null || v.isNull()) {
            return null;
        }
        String s = v.asText();
        return s.isBlank() ? null : s;
    }

    private static String truncate(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
