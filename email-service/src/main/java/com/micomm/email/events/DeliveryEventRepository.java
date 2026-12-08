package com.micomm.email.events;

import static com.micomm.email.tenant.TenantTables.table;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

import com.micomm.email.events.SendGridEvents.ProviderEvent;
import com.micomm.email.notification.NotificationWriter;

/**
 * Delivery events in a club schema of layout "7" to "9": notification_provider_events (one row
 * per provider event) and the recipient's status / delivered_at, plus the delivery's and send's
 * counts when a recipient turns out to have failed.
 */
@Repository
public class DeliveryEventRepository {

    /**
     * How far a recipient's stored created_at may be from the one in the event: the event carries
     * it to the microsecond, and the database may have rounded rather than truncated.
     */
    private static final long CREATED_AT_SLACK_MICROS = 1000;

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactions;

    public DeliveryEventRepository(JdbcTemplate platformJdbcTemplate) {
        this.jdbcTemplate = platformJdbcTemplate;
        this.transactions = new TransactionTemplate(
                new DataSourceTransactionManager(platformJdbcTemplate.getDataSource()));
    }

    /** A recipient row and the delivery it belongs to. */
    public record RecipientRow(UUID id, OffsetDateTime notificationCreatedAt, String status, String providerMessageId,
            UUID deliveryId, UUID notificationId, UUID productId, UUID providerAccountId) {
    }

    public record EventDto(UUID id, String eventType, String eventSubtype, String outcome, String smtpStatus,
            String reason, OffsetDateTime eventAt, OffsetDateTime receivedAt) {
    }

    public <T> T inTransaction(Supplier<T> work) {
        return transactions.execute(status -> work.get());
    }

    /** The recipient, locked until the transaction ends so its events apply one at a time. */
    public Optional<RecipientRow> lockRecipient(String schema, UUID recipientId, OffsetDateTime createdAt) {
        return jdbcTemplate.query("SELECT r.id, r.notification_created_at, r.status, r.provider_message_id,"
                + " r.delivery_id, d.notification_id, d.product_id, d.provider_account_id"
                + " FROM " + table(schema, "notification_recipients") + " r"
                + " JOIN " + table(schema, "notification_deliveries") + " d"
                + " ON d.id = r.delivery_id AND d.notification_created_at = r.notification_created_at"
                + " WHERE r.id = ? AND r.notification_created_at BETWEEN ? AND ?"
                + " FOR UPDATE OF r",
                (rs, n) -> new RecipientRow((UUID) rs.getObject("id"), toOffset(rs, "notification_created_at"),
                        rs.getString("status"), rs.getString("provider_message_id"), (UUID) rs.getObject("delivery_id"),
                        (UUID) rs.getObject("notification_id"), (UUID) rs.getObject("product_id"),
                        (UUID) rs.getObject("provider_account_id")),
                recipientId, createdAt.minusNanos(CREATED_AT_SLACK_MICROS * 1000),
                createdAt.plusNanos(CREATED_AT_SLACK_MICROS * 1000)).stream().findFirst();
    }

    /** Stores the event; false if it was stored before (SendGrid redelivers posts). */
    public boolean insertEvent(String schema, RecipientRow recipient, ProviderEvent event) {
        return jdbcTemplate.update("INSERT INTO " + table(schema, "notification_provider_events")
                + " (recipient_id, notification_created_at, provider_event_id, event_type, event_subtype, outcome,"
                + " smtp_status, reason, event_at, payload)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb) ON CONFLICT DO NOTHING",
                recipient.id(), recipient.notificationCreatedAt(), event.providerEventId(), event.eventType(),
                event.eventSubtype(), event.outcome().name(), event.smtpStatus(), event.reason(),
                Timestamp.from(event.eventAt().toInstant()), event.payload()) > 0;
    }

    /** Applies an event's change to the recipient (and, for a new failure, to its send's counts). */
    public void applyChange(String schema, RecipientRow recipient, DeliveryOutcome.Change change, ProviderEvent event) {
        Timestamp eventAt = Timestamp.from(event.eventAt().toInstant());
        String error = change.failed() ? failureMessage(change.status(), event) : null;
        jdbcTemplate.update("UPDATE " + table(schema, "notification_recipients") + " SET status = ?,"
                // The earliest proof of delivery wins (an open can be reported before "delivered").
                + " delivered_at = CASE WHEN ? THEN LEAST(COALESCE(delivered_at, ?), ?) ELSE delivered_at END,"
                + " error_message = COALESCE(?, error_message)"
                + " WHERE id = ? AND notification_created_at = ?",
                change.status(), change.delivered(), eventAt, eventAt, error, recipient.id(),
                recipient.notificationCreatedAt());
        if (change.failed()) {
            moveToFailures(schema, recipient);
        }
    }

    /**
     * One recipient the send counted as sent has failed after all. The delivery's status follows
     * once all its recipients are counted; the send's status is recomputed only once it finished
     * (while it is still sending, its last chunk computes it).
     */
    private void moveToFailures(String schema, RecipientRow recipient) {
        jdbcTemplate.update("UPDATE " + table(schema, "notification_deliveries") + " AS t SET"
                + " success_count = t.success_count - 1, failure_count = t.failure_count + 1,"
                + " status = CASE WHEN t.success_count + t.failure_count < t.recipient_count THEN t.status"
                + " WHEN t.success_count - 1 <= 0 THEN 'FAILED' ELSE 'PARTIAL' END"
                + " WHERE t.id = ? AND t.notification_created_at = ?",
                recipient.deliveryId(), recipient.notificationCreatedAt());
        jdbcTemplate.update(NotificationWriter.NOTIFICATION_STATUS_SQL.formatted(table(schema, "notifications"),
                table(schema, "notification_deliveries"), " AND n.status NOT IN ('PENDING', 'SENDING')"),
                1, recipient.notificationId(), recipient.notificationCreatedAt(), recipient.notificationId(),
                recipient.notificationCreatedAt());
    }

    /** True if the recipient belongs to the send and product. */
    public boolean recipientExists(String schema, UUID productId, UUID notificationId, OffsetDateTime createdAt,
            UUID recipientId) {
        Integer found = jdbcTemplate.query("SELECT 1 FROM " + table(schema, "notification_recipients") + " r"
                + " JOIN " + table(schema, "notification_deliveries") + " d"
                + " ON d.id = r.delivery_id AND d.notification_created_at = r.notification_created_at"
                + " WHERE r.id = ? AND r.notification_created_at = ? AND d.notification_id = ? AND d.product_id = ?",
                (rs, n) -> 1, recipientId, createdAt, notificationId, productId).stream().findFirst().orElse(null);
        return found != null;
    }

    /** A recipient's events in the order they happened. */
    public List<EventDto> findEvents(String schema, UUID recipientId, OffsetDateTime createdAt) {
        return jdbcTemplate.query("SELECT id, event_type, event_subtype, outcome, smtp_status, reason, event_at,"
                + " received_at FROM " + table(schema, "notification_provider_events")
                + " WHERE recipient_id = ? AND notification_created_at = ? ORDER BY event_at, received_at, id",
                (rs, n) -> new EventDto((UUID) rs.getObject("id"), rs.getString("event_type"),
                        rs.getString("event_subtype"), rs.getString("outcome"), rs.getString("smtp_status"),
                        rs.getString("reason"), toOffset(rs, "event_at"), toOffset(rs, "received_at")),
                recipientId, createdAt);
    }

    static String failureMessage(String status, ProviderEvent event) {
        String what = "BOUNCED".equals(status)
                ? ("blocked".equals(event.eventSubtype()) ? "Blocked by the receiving server" : "Bounced")
                : "Dropped by the provider";
        String detail = event.reason() != null ? event.reason()
                : event.smtpStatus() != null ? "SMTP " + event.smtpStatus() : null;
        return detail != null ? what + ": " + detail : what;
    }

    private static OffsetDateTime toOffset(ResultSet rs, String column) throws SQLException {
        Timestamp ts = rs.getTimestamp(column);
        return ts != null ? ts.toInstant().atOffset(ZoneOffset.UTC) : null;
    }
}
