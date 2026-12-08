package com.micomm.email.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.micomm.email.client.dto.ProviderAccountInfoDto;
import com.micomm.email.events.DeliveryEventRepository.RecipientRow;
import com.micomm.email.events.SendGridEvents.ProviderEvent;

class DeliveryEventsTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final UUID CLUB = UUID.randomUUID();
    private static final UUID PRODUCT = UUID.randomUUID();
    private static final UUID RECIPIENT = UUID.randomUUID();
    private static final UUID ACCOUNT = UUID.randomUUID();
    private static final OffsetDateTime SENT = OffsetDateTime.of(2026, 12, 8, 10, 15, 30, 123_456_789, ZoneOffset.UTC);

    // --- status changes ---

    @Test
    void deliveredMovesSentForwardAndNeverUndoesAFailure() {
        assertEquals(Optional.of(new DeliveryOutcome.Change("DELIVERED", true, false)),
                DeliveryOutcome.DELIVERED.apply("SENT"));
        // A later "delivered" may still bring delivered_at forward.
        assertEquals("DELIVERED", DeliveryOutcome.DELIVERED.apply("DELIVERED").orElseThrow().status());
        assertTrue(DeliveryOutcome.DELIVERED.apply("BOUNCED").isEmpty());
        assertTrue(DeliveryOutcome.DELIVERED.apply("FAILED").isEmpty());
        assertTrue(DeliveryOutcome.DELIVERED.apply("PENDING").isEmpty());
    }

    @Test
    void openOrClickProvesDelivery() {
        assertEquals("DELIVERED", DeliveryOutcome.OPENED.apply("SENT").orElseThrow().status());
        assertEquals("DELIVERED", DeliveryOutcome.CLICKED.apply("SENT").orElseThrow().status());
        assertTrue(DeliveryOutcome.OPENED.apply("DELIVERED").isEmpty());
        assertTrue(DeliveryOutcome.OPENED.apply("BOUNCED").isEmpty());
    }

    @Test
    void bounceOrDropIsAFailureEvenAfterDelivered() {
        assertEquals(Optional.of(new DeliveryOutcome.Change("BOUNCED", false, true)),
                DeliveryOutcome.BOUNCED.apply("SENT"));
        assertEquals("BOUNCED", DeliveryOutcome.BOUNCED.apply("DELIVERED").orElseThrow().status());
        assertEquals("DROPPED", DeliveryOutcome.DROPPED.apply("SENT").orElseThrow().status());
        // Counted as a failure once only.
        assertTrue(DeliveryOutcome.DROPPED.apply("BOUNCED").isEmpty());
        assertTrue(DeliveryOutcome.BOUNCED.apply("FAILED").isEmpty());
    }

    @Test
    void historyOnlyEventsLeaveTheStatus() {
        for (DeliveryOutcome o : List.of(DeliveryOutcome.ACCEPTED, DeliveryOutcome.DEFERRED,
                DeliveryOutcome.COMPLAINED, DeliveryOutcome.UNSUBSCRIBED)) {
            assertTrue(o.apply("SENT").isEmpty(), o.name());
            assertTrue(o.apply("DELIVERED").isEmpty(), o.name());
        }
    }

    // --- tracking args ---

    @Test
    void trackingArgsRoundTrip() {
        Map<String, String> args = DeliveryTracking.args(CLUB, PRODUCT, RECIPIENT, SENT);
        DeliveryTracking.Ref ref = DeliveryTracking.parse(args).orElseThrow();
        assertEquals(CLUB, ref.clubId());
        assertEquals(PRODUCT, ref.productId());
        assertEquals(RECIPIENT, ref.recipientId());
        // Microseconds, as Postgres stores it.
        assertEquals(SENT.withNano(123_456_000).toInstant(), ref.notificationCreatedAt().toInstant());
    }

    @Test
    void eventsWithoutOrWithBadTrackingHaveNoRef() {
        assertTrue(DeliveryTracking.parse(Map.of()).isEmpty());
        Map<String, String> bad = new java.util.HashMap<>(DeliveryTracking.args(CLUB, PRODUCT, RECIPIENT, SENT));
        bad.put(DeliveryTracking.RECIPIENT, "not-a-uuid");
        assertTrue(DeliveryTracking.parse(bad).isEmpty());
    }

    // --- SendGrid events ---

    @Test
    void readsSendGridEventsWithTheirCustomArgs() throws Exception {
        String body = """
                [
                  {"email":"jane@example.com","timestamp":1765188930,"event":"processed",
                   "sg_event_id":"ev-1","sg_message_id":"abc123.filter0001.1.2.0", %1$s},
                  {"email":"jane@example.com","timestamp":1765188935,"event":"bounce","type":"blocked",
                   "status":"5.7.1","reason":"550 5.7.1 Rejected","sg_event_id":"ev-2",
                   "sg_message_id":"abc123.filter0001.1.2.0", %1$s},
                  {"email":"jane@example.com","timestamp":1765188940,"event":"open","sg_machine_open":true,
                   "sg_event_id":"ev-3", %1$s},
                  {"email":"jane@example.com","timestamp":1765188941,"event":"group_resubscribe","sg_event_id":"ev-4"},
                  {"email":"other@example.com","timestamp":1765188942,"event":"delivered",
                   "response":"250 OK","sg_event_id":"ev-5"}
                ]
                """.formatted(customArgs());
        List<ProviderEvent> events = SendGridEvents.parse(JSON.readTree(body));

        assertEquals(4, events.size(), "group_resubscribe has no outcome and is left out");
        ProviderEvent processed = events.get(0);
        assertEquals(DeliveryOutcome.ACCEPTED, processed.outcome());
        assertEquals("ev-1", processed.providerEventId());
        assertEquals(RECIPIENT, processed.ref().orElseThrow().recipientId());
        assertEquals(1765188930L, processed.eventAt().toEpochSecond());

        ProviderEvent bounce = events.get(1);
        assertEquals(DeliveryOutcome.BOUNCED, bounce.outcome());
        assertEquals("blocked", bounce.eventSubtype());
        assertEquals("5.7.1", bounce.smtpStatus());
        assertEquals("550 5.7.1 Rejected", bounce.reason());
        assertEquals("Blocked by the receiving server: 550 5.7.1 Rejected",
                DeliveryEventRepository.failureMessage("BOUNCED", bounce));

        assertEquals("machine", events.get(2).eventSubtype());

        ProviderEvent delivered = events.get(3);
        assertEquals("250 OK", delivered.reason());
        assertTrue(delivered.ref().isEmpty(), "not sent by MiComm");
    }

    @Test
    void refusesABodyThatIsNotAnArray() {
        assertThrows(IllegalArgumentException.class, () -> SendGridEvents.parse(JSON.readTree("{\"event\":\"open\"}")));
    }

    // --- signatures ---

    @Test
    void acceptsOnlyTheAccountsSignature() throws Exception {
        KeyPair sendGrid = ecKeyPair();
        String verificationKey = Base64.getEncoder().encodeToString(sendGrid.getPublic().getEncoded());
        byte[] body = "[{\"event\":\"delivered\"}]".getBytes(StandardCharsets.UTF_8);
        String timestamp = "1765188930";
        String signature = sign(sendGrid, timestamp, body);

        var key = SendGridSignature.parseKey(verificationKey);
        assertTrue(SendGridSignature.verify(key, signature, timestamp, body));
        // PEM form is accepted too.
        assertTrue(SendGridSignature.verify(SendGridSignature.parseKey(
                "-----BEGIN PUBLIC KEY-----\n" + verificationKey + "\n-----END PUBLIC KEY-----"), signature, timestamp, body));

        assertFalse(SendGridSignature.verify(key, signature, "1765188931", body), "other timestamp");
        assertFalse(SendGridSignature.verify(key, signature, timestamp,
                "[{\"event\":\"bounce\"}]".getBytes(StandardCharsets.UTF_8)), "other body");
        assertFalse(SendGridSignature.verify(key, sign(ecKeyPair(), timestamp, body), timestamp, body), "other key");
        assertFalse(SendGridSignature.verify(key, null, timestamp, body));
        assertFalse(SendGridSignature.verify(key, "not base64!", timestamp, body));
        assertThrows(IllegalArgumentException.class, () -> SendGridSignature.parseKey("not a key"));
    }

    // --- matching an event to its row ---

    @Test
    void anEventMustMatchTheRecipientsSend() throws Exception {
        ProviderAccountInfoDto account = new ProviderAccountInfoDto(ACCOUNT, CLUB, "SENDGRID", "ACTIVE", "key");
        DeliveryTracking.Ref ref = DeliveryTracking.parse(DeliveryTracking.args(CLUB, PRODUCT, RECIPIENT, SENT))
                .orElseThrow();
        ProviderEvent event = SendGridEvents.parse(JSON.readTree("""
                [{"event":"delivered","timestamp":1765188930,"sg_event_id":"e","sg_message_id":"abc123.filter0001.9"}]
                """)).get(0);

        assertTrue(DeliveryEventService.belongsTo(row("abc123", PRODUCT, ACCOUNT), account, ref, event));
        assertTrue(DeliveryEventService.belongsTo(row(null, PRODUCT, null), account, ref, event),
                "no stored message id or account to compare");
        assertFalse(DeliveryEventService.belongsTo(row("zzz999", PRODUCT, ACCOUNT), account, ref, event),
                "another message");
        assertFalse(DeliveryEventService.belongsTo(row("abc12", PRODUCT, ACCOUNT), account, ref, event),
                "a prefix of the id is not the id");
        assertFalse(DeliveryEventService.belongsTo(row("abc123", UUID.randomUUID(), ACCOUNT), account, ref, event),
                "another product");
        assertFalse(DeliveryEventService.belongsTo(row("abc123", PRODUCT, UUID.randomUUID()), account, ref, event),
                "sent through another account");
    }

    private static RecipientRow row(String messageId, UUID productId, UUID accountId) {
        return new RecipientRow(RECIPIENT, SENT, "SENT", messageId, UUID.randomUUID(), UUID.randomUUID(), productId,
                accountId);
    }

    private static String customArgs() throws Exception {
        String json = JSON.writeValueAsString(DeliveryTracking.args(CLUB, PRODUCT, RECIPIENT, SENT));
        return json.substring(1, json.length() - 1);
    }

    private static KeyPair ecKeyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        return generator.generateKeyPair();
    }

    private static String sign(KeyPair keys, String timestamp, byte[] body) throws Exception {
        Signature ecdsa = Signature.getInstance("SHA256withECDSA");
        ecdsa.initSign(keys.getPrivate());
        ecdsa.update(timestamp.getBytes(StandardCharsets.UTF_8));
        ecdsa.update(body);
        return Base64.getEncoder().encodeToString(ecdsa.sign());
    }
}
