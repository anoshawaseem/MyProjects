package com.micomm.email.events;

import java.io.IOException;
import java.security.PublicKey;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.micomm.email.client.TenantManagementClient;
import com.micomm.email.client.dto.ProviderAccountInfoDto;
import com.micomm.email.client.dto.TenantDatabaseDto;
import com.micomm.email.events.DeliveryEventRepository.RecipientRow;
import com.micomm.email.events.SendGridEvents.ProviderEvent;

/**
 * Takes SendGrid's delivery events (Event Webhook) for one provider account and records them
 * against the recipients they are about, in club schemas of layout "7" to "9".
 *
 * <ul>
 * <li>Each SendGrid account posts to its own URL, /api/v1/webhooks/sendgrid/{providerAccountId},
 * signed with that account's key; the club sets the matching verification key in MiComm.</li>
 * <li>Each email carries its club, product, recipient row and send time (DeliveryTracking), so an
 * event goes straight to its row. The club must be the account's, the recipient's delivery must
 * have gone through this account, and the message id must match.</li>
 * <li>Every event is stored once (SendGrid's sg_event_id); the recipient's status moves forward
 * only (DeliveryOutcome).</li>
 * <li>An event can arrive before its recipient row is written (rows are written in batches as a
 * send progresses). Then the post is answered 503 so SendGrid posts it again later; events
 * already stored are skipped next time. After {@code retry-window} such an event is dropped.</li>
 * </ul>
 */
@Service
public class DeliveryEventService {

    private static final Logger log = LoggerFactory.getLogger(DeliveryEventService.class);

    private static final String SENDGRID = "SENDGRID";

    private final TenantManagementClient tenantManagementClient;
    private final DeliveryEventRepository repository;
    private final ObjectMapper objectMapper;
    private final Duration retryWindow;

    public DeliveryEventService(TenantManagementClient tenantManagementClient, DeliveryEventRepository repository,
            ObjectMapper objectMapper,
            @Value("${micomm.delivery-events.retry-window:2h}") Duration retryWindow) {
        this.tenantManagementClient = tenantManagementClient;
        this.repository = repository;
        this.objectMapper = objectMapper;
        this.retryWindow = retryWindow;
    }

    /** What happened to a post's events. retry: some could not be recorded yet; ask SendGrid to post again. */
    public record Result(int recorded, int duplicates, int ignored, int pending) {
        public boolean retry() {
            return pending > 0;
        }
    }

    /** The post is refused as a whole (unknown account, no key, bad signature, not JSON). */
    public static class WebhookRejectedException extends RuntimeException {
        private final HttpStatus status;

        WebhookRejectedException(HttpStatus status, String message) {
            super(message);
            this.status = status;
        }

        public HttpStatus status() {
            return status;
        }
    }

    public Result receiveSendGrid(UUID providerAccountId, String signature, String timestamp, byte[] body) {
        ProviderAccountInfoDto account = verifiedAccount(providerAccountId, signature, timestamp, body);

        List<ProviderEvent> events;
        try {
            JsonNode json = objectMapper.readTree(body);
            events = SendGridEvents.parse(json);
        } catch (IOException | IllegalArgumentException ex) {
            throw new WebhookRejectedException(HttpStatus.BAD_REQUEST, "Expected a JSON array of SendGrid events");
        }

        int recorded = 0;
        int duplicates = 0;
        int ignored = 0;
        int pending = 0;
        Map<String, Optional<TenantDatabaseDto>> tenants = new HashMap<>();
        for (ProviderEvent event : events) {
            switch (record(account, event, tenants)) {
                case RECORDED -> recorded++;
                case DUPLICATE -> duplicates++;
                case PENDING -> pending++;
                default -> ignored++;
            }
        }
        if (pending > 0) {
            log.info("SendGrid events for account [{}]: {} recorded, {} pending (SendGrid will post them again)",
                    providerAccountId, recorded, pending);
        }
        return new Result(recorded, duplicates, ignored, pending);
    }

    enum Outcome { RECORDED, DUPLICATE, IGNORED, PENDING }

    private Outcome record(ProviderAccountInfoDto account, ProviderEvent event,
            Map<String, Optional<TenantDatabaseDto>> tenants) {
        if (event.ref().isEmpty()) {
            return Outcome.IGNORED;    // not sent by MiComm, or sent before emails were tagged
        }
        DeliveryTracking.Ref ref = event.ref().get();
        if (!ref.clubId().equals(account.clubId())) {
            log.warn("SendGrid account [{}] posted an event for another club [{}]; ignored", account.id(), ref.clubId());
            return Outcome.IGNORED;
        }

        Optional<TenantDatabaseDto> tenant;
        try {
            tenant = tenants.computeIfAbsent(ref.clubId() + ":" + ref.productId(),
                    k -> Optional.of(tenantManagementClient.resolveTenantDatabase(ref.clubId(), ref.productId())));
        } catch (RuntimeException ex) {
            // The product may be gone, or tenant-management briefly down: worth another try while recent.
            log.warn("Could not resolve the schema of club [{}] / product [{}] for a SendGrid event: {}",
                    ref.clubId(), ref.productId(), ex.getMessage());
            tenants.put(ref.clubId() + ":" + ref.productId(), Optional.empty());
            return recent(ref) ? Outcome.PENDING : Outcome.IGNORED;
        }
        if (tenant.isEmpty()) {
            return recent(ref) ? Outcome.PENDING : Outcome.IGNORED;
        }
        if (!tenant.get().hasProviderEvents()) {
            return Outcome.IGNORED;    // older layouts have no table for events
        }
        String schema = tenant.get().schemaName();

        try {
            return repository.inTransaction(() -> {
                Optional<RecipientRow> found = repository.lockRecipient(schema, ref.recipientId(),
                        ref.notificationCreatedAt());
                if (found.isEmpty()) {
                    return recent(ref) ? Outcome.PENDING : Outcome.IGNORED;
                }
                RecipientRow recipient = found.get();
                if (!belongsTo(recipient, account, ref, event)) {
                    log.warn("SendGrid event for recipient [{}] does not match its send (account [{}]); ignored",
                            recipient.id(), account.id());
                    return Outcome.IGNORED;
                }
                if (!repository.insertEvent(schema, recipient, event)) {
                    return Outcome.DUPLICATE;
                }
                event.outcome().apply(recipient.status())
                        .ifPresent(change -> repository.applyChange(schema, recipient, change, event));
                return Outcome.RECORDED;
            });
        } catch (RuntimeException ex) {
            log.error("Could not record SendGrid event [{}] for recipient [{}]", event.providerEventId(),
                    ref.recipientId(), ex);
            return recent(ref) ? Outcome.PENDING : Outcome.IGNORED;
        }
    }

    /**
     * The event really is about this row: same product, sent through this account (when the
     * delivery recorded one), and the same SendGrid message (sg_message_id starts with the
     * X-Message-Id stored at send time).
     */
    static boolean belongsTo(RecipientRow recipient, ProviderAccountInfoDto account, DeliveryTracking.Ref ref,
            ProviderEvent event) {
        if (!ref.productId().equals(recipient.productId())) {
            return false;
        }
        if (recipient.providerAccountId() != null && !recipient.providerAccountId().equals(account.id())) {
            return false;
        }
        String stored = recipient.providerMessageId();
        String received = event.providerMessageId();
        return stored == null || received == null || received.equals(stored) || received.startsWith(stored + ".");
    }

    private boolean recent(DeliveryTracking.Ref ref) {
        return ref.notificationCreatedAt().isAfter(OffsetDateTime.now().minus(retryWindow));
    }

    /** The account, if the post is signed with its verification key. */
    private ProviderAccountInfoDto verifiedAccount(UUID providerAccountId, String signature, String timestamp,
            byte[] body) {
        ProviderAccountInfoDto account = sendGridAccount(providerAccountId);
        if (signedBy(account, signature, timestamp, body)) {
            return account;
        }
        // The club may have just replaced the key: check once more against a fresh copy.
        tenantManagementClient.evictProviderAccount(providerAccountId);
        account = sendGridAccount(providerAccountId);
        if (signedBy(account, signature, timestamp, body)) {
            return account;
        }
        log.warn("SendGrid event post for account [{}] has no valid signature; refused", providerAccountId);
        throw new WebhookRejectedException(HttpStatus.UNAUTHORIZED, "Invalid or missing event webhook signature");
    }

    private ProviderAccountInfoDto sendGridAccount(UUID providerAccountId) {
        ProviderAccountInfoDto account = tenantManagementClient.providerAccount(providerAccountId)
                .filter(a -> SENDGRID.equals(a.providerTypeCode()))
                .orElseThrow(() -> new WebhookRejectedException(HttpStatus.NOT_FOUND, "Unknown SendGrid account"));
        if (account.eventWebhookVerificationKey() == null || account.eventWebhookVerificationKey().isBlank()) {
            log.warn("SendGrid account [{}] posted events but has no verification key set in MiComm; refused",
                    providerAccountId);
            throw new WebhookRejectedException(HttpStatus.FORBIDDEN,
                    "Set this account's event webhook verification key in MiComm first");
        }
        return account;
    }

    private static boolean signedBy(ProviderAccountInfoDto account, String signature, String timestamp,
            byte[] body) {
        PublicKey key;
        try {
            key = SendGridSignature.parseKey(account.eventWebhookVerificationKey());
        } catch (IllegalArgumentException ex) {
            return false;
        }
        return SendGridSignature.verify(key, signature, timestamp, body);
    }
}
