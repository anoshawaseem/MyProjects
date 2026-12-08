package com.micomm.email.events;

import java.util.Optional;
import java.util.Set;

/**
 * MiComm's provider-neutral reading of a delivery event (notification_provider_events.outcome),
 * and what it does to the recipient's status.
 *
 * Recipient statuses: SENT (the provider accepted it) → DELIVERED (the receiving server took it)
 * → BOUNCED / DROPPED (final failures). FAILED (MiComm could not hand it to the provider) and
 * PENDING are never changed by events. Events can arrive out of order, so a status only moves
 * forward: a late "delivered" never undoes a bounce.
 */
public enum DeliveryOutcome {
    ACCEPTED, DEFERRED, DELIVERED, BOUNCED, DROPPED, OPENED, CLICKED, COMPLAINED, UNSUBSCRIBED;

    /** Recipient statuses that count as failed (failedOnly, failure_count). */
    public static final Set<String> FAILED_STATUSES = Set.of("FAILED", "BOUNCED", "DROPPED");

    /** What an event does to a recipient. */
    public record Change(String status, boolean delivered, boolean failed) {
    }

    /**
     * The recipient's new status after this event, or empty when it stays as it is.
     * delivered: set delivered_at; failed: the recipient moves from the successes to the failures.
     */
    public Optional<Change> apply(String currentStatus) {
        boolean sent = "SENT".equals(currentStatus);
        boolean delivered = "DELIVERED".equals(currentStatus);
        return switch (this) {
            // The receiving server took it. An open or click proves the same, and can arrive first.
            case DELIVERED, OPENED, CLICKED ->
                    sent || (delivered && this == DELIVERED)
                            ? Optional.of(new Change("DELIVERED", true, false)) : Optional.empty();
            // Final failures, also after "delivered" (a later asynchronous bounce).
            case BOUNCED, DROPPED ->
                    sent || delivered ? Optional.of(new Change(name(), false, true)) : Optional.empty();
            // Accepted, deferred (retrying), spam reports and unsubscribes are history only.
            default -> Optional.empty();
        };
    }
}
