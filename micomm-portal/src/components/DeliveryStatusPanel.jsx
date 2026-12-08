import { Fragment, useEffect, useRef, useState } from "react";
import { ChevronDown, ChevronRight, Loader2, RefreshCw } from "lucide-react";
import { listNotificationRecipients, listRecipientEvents } from "../api/notificationService";

const POLL_INTERVAL_MS = 3000;
// About two minutes: SendGrid usually reports "delivered" within seconds, bounces can take longer.
const POLL_ATTEMPTS = 40;

const STATUS_STYLES = {
    PENDING: "bg-amber-50 text-amber-700",
    SENT: "bg-sky-50 text-sky-700",
    DELIVERED: "bg-emerald-50 text-emerald-700",
    BOUNCED: "bg-red-50 text-red-700",
    DROPPED: "bg-red-50 text-red-700",
    FAILED: "bg-red-50 text-red-700",
};

const STATUS_HELP = {
    PENDING: "Waiting to be sent",
    SENT: "Accepted by the provider; waiting for the receiving server",
    DELIVERED: "The receiving mail server accepted it",
    BOUNCED: "The receiving mail server rejected it",
    DROPPED: "The provider did not send it (e.g. an earlier bounce or unsubscribe)",
    FAILED: "MiComm could not hand it to the provider",
};

const OUTCOME_LABELS = {
    ACCEPTED: "Accepted by provider",
    DEFERRED: "Delayed (provider retrying)",
    DELIVERED: "Delivered",
    BOUNCED: "Bounced",
    DROPPED: "Dropped",
    OPENED: "Opened",
    CLICKED: "Link clicked",
    COMPLAINED: "Marked as spam",
    UNSUBSCRIBED: "Unsubscribed",
};

/** Final statuses: nothing more is expected for these recipients. */
const SETTLED = ["DELIVERED", "BOUNCED", "DROPPED", "FAILED"];

function formatTime(value) {
    return value ? new Date(value).toLocaleString() : "—";
}

/**
 * Per-recipient delivery status of one send, refreshed until every recipient is settled, with
 * each recipient's provider events (processed, delivered, bounce, open...) on demand.
 */
export default function DeliveryStatusPanel({ clubId, productId, notificationId }) {
    const [recipients, setRecipients] = useState(null);
    const [polling, setPolling] = useState(true);
    const [openId, setOpenId] = useState(null);
    const [events, setEvents] = useState({});
    const timer = useRef(null);

    // Refreshes until every recipient is settled or the attempts run out.
    useEffect(() => {
        let cancelled = false;
        setRecipients(null);
        setOpenId(null);
        setEvents({});
        setPolling(true);

        function poll(attempt) {
            timer.current = setTimeout(async () => {
                let settled = false;
                try {
                    const page = await listNotificationRecipients(clubId, productId, notificationId);
                    if (cancelled) return;
                    const items = page.items ?? [];
                    setRecipients(items);
                    settled = items.length > 0 && items.every((r) => SETTLED.includes(r.status));
                } catch {
                    // Until the worker writes the send, the lookup can 404.
                }
                if (cancelled) return;
                if (!settled && attempt < POLL_ATTEMPTS) {
                    poll(attempt + 1);
                } else {
                    setPolling(false);
                }
            }, POLL_INTERVAL_MS);
        }
        poll(1);
        return () => {
            cancelled = true;
            clearTimeout(timer.current);
        };
    }, [clubId, productId, notificationId]);

    async function refresh() {
        setPolling(true);
        try {
            const page = await listNotificationRecipients(clubId, productId, notificationId);
            setRecipients(page.items ?? []);
            if (openId) await loadEvents(openId);
        } catch {
            // Keep what is shown.
        } finally {
            setPolling(false);
        }
    }

    async function loadEvents(recipientId) {
        setEvents((prev) => ({ ...prev, [recipientId]: { loading: true } }));
        try {
            const items = await listRecipientEvents(clubId, productId, notificationId, recipientId);
            setEvents((prev) => ({ ...prev, [recipientId]: { items } }));
        } catch (err) {
            setEvents((prev) => ({ ...prev, [recipientId]: { error: err.message } }));
        }
    }

    function toggle(recipientId) {
        if (openId === recipientId) {
            setOpenId(null);
            return;
        }
        setOpenId(recipientId);
        loadEvents(recipientId);
    }

    return (
        <div className="mt-6">
            <div className="flex items-center gap-2 mb-2">
                <h3 className="text-sm font-bold text-gray-800">Delivery status</h3>
                {polling ? (
                    <Loader2 className="w-3.5 h-3.5 animate-spin text-gray-400" />
                ) : (
                    <button type="button" onClick={refresh} className="text-gray-400 hover:text-gray-700" title="Refresh">
                        <RefreshCw className="w-3.5 h-3.5" />
                    </button>
                )}
            </div>
            {!recipients || recipients.length === 0 ? (
                <p className="text-sm text-gray-500">Waiting for the send to start...</p>
            ) : (
                <div className="overflow-x-auto">
                    <table className="w-full border-collapse">
                        <thead>
                            <tr>
                                <th className="th">Recipient</th>
                                <th className="th">Status</th>
                                <th className="th">Details</th>
                            </tr>
                        </thead>
                        <tbody>
                            {recipients.map((r) => (
                                <Fragment key={r.id}>
                                    <tr>
                                        <td className="td font-mono text-xs break-all">
                                            <button
                                                type="button"
                                                onClick={() => toggle(r.id)}
                                                className="inline-flex items-center gap-1 text-left hover:text-indigo-600"
                                                aria-expanded={openId === r.id}
                                                title="Show delivery events"
                                            >
                                                {openId === r.id
                                                    ? <ChevronDown className="w-3.5 h-3.5 shrink-0" />
                                                    : <ChevronRight className="w-3.5 h-3.5 shrink-0" />}
                                                {r.address}
                                            </button>
                                        </td>
                                        <td className="td">
                                            <span
                                                title={STATUS_HELP[r.status]}
                                                className={`px-2 py-0.5 rounded-full text-xs font-semibold ${STATUS_STYLES[r.status] ?? "bg-gray-100 text-gray-700"}`}
                                            >
                                                {r.status}
                                            </span>
                                        </td>
                                        <td className="td text-xs text-gray-600 break-all">
                                            {r.errorMessage
                                                ?? (r.deliveredAt ? `Delivered ${formatTime(r.deliveredAt)}` : "—")}
                                        </td>
                                    </tr>
                                    {openId === r.id && (
                                        <tr>
                                            <td colSpan={3} className="td bg-gray-50">
                                                <EventList state={events[r.id]} />
                                            </td>
                                        </tr>
                                    )}
                                </Fragment>
                            ))}
                        </tbody>
                    </table>
                </div>
            )}
        </div>
    );
}

function EventList({ state }) {
    if (!state || state.loading) {
        return (
            <p className="flex items-center gap-2 text-xs text-gray-500">
                <Loader2 className="w-3.5 h-3.5 animate-spin" /> Loading events...
            </p>
        );
    }
    if (state.error) {
        return <p className="text-xs text-red-600">{state.error}</p>;
    }
    if (state.items.length === 0) {
        return (
            <p className="text-xs text-gray-500">
                No events from the provider yet. They appear once the club's SendGrid event webhook is set up.
            </p>
        );
    }
    return (
        <ol className="flex flex-col gap-1.5">
            {state.items.map((e) => (
                <li key={e.id} className="text-xs text-gray-700">
                    <span className="font-semibold">{OUTCOME_LABELS[e.outcome] ?? e.outcome}</span>
                    {e.eventSubtype && <span className="text-gray-500"> ({e.eventSubtype})</span>}
                    <span className="text-gray-500"> · {formatTime(e.eventAt)}</span>
                    {e.smtpStatus && <span className="text-gray-500"> · SMTP {e.smtpStatus}</span>}
                    {e.reason && <div className="text-gray-500 break-all">{e.reason}</div>}
                </li>
            ))}
        </ol>
    );
}
