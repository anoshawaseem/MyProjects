package com.micomm.email.events;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The values MiComm attaches to each email (SendGrid custom_args) so the provider's delivery
 * events can be matched to the recipient row: club and product (which schema), the recipient
 * row's id and the send's created_at (the row's partition key).
 */
public final class DeliveryTracking {

    public static final String CLUB = "micomm_club";
    public static final String PRODUCT = "micomm_product";
    public static final String RECIPIENT = "micomm_recipient";
    public static final String SENT = "micomm_sent";

    private DeliveryTracking() {
    }

    /** Where an event's recipient row is. */
    public record Ref(UUID clubId, UUID productId, UUID recipientId, OffsetDateTime notificationCreatedAt) {
    }

    public static Map<String, String> args(UUID clubId, UUID productId, UUID recipientId, OffsetDateTime createdAt) {
        Map<String, String> args = new LinkedHashMap<>();
        args.put(CLUB, clubId.toString());
        args.put(PRODUCT, productId.toString());
        args.put(RECIPIENT, recipientId.toString());
        // Postgres keeps microseconds; the lookup allows for rounding either way.
        args.put(SENT, createdAt.toInstant().truncatedTo(ChronoUnit.MICROS).toString());
        return args;
    }

    /** The reference carried by an event, or empty if it has none (not sent by MiComm, or sent before tagging). */
    public static Optional<Ref> parse(Map<String, String> fields) {
        try {
            String club = fields.get(CLUB);
            String product = fields.get(PRODUCT);
            String recipient = fields.get(RECIPIENT);
            String sent = fields.get(SENT);
            if (club == null || product == null || recipient == null || sent == null) {
                return Optional.empty();
            }
            return Optional.of(new Ref(UUID.fromString(club), UUID.fromString(product), UUID.fromString(recipient),
                    Instant.parse(sent).atOffset(ZoneOffset.UTC)));
        } catch (IllegalArgumentException | DateTimeParseException ex) {
            return Optional.empty();
        }
    }
}
