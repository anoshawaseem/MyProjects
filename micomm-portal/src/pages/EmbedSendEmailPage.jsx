import { useEffect, useMemo, useRef, useState } from "react";
import { Send, Loader2, CheckCircle2, AlertTriangle } from "lucide-react";
import {
    clearSession,
    emailClientFor,
    listEmbedTemplates,
    sendEmbedEmail,
    startEmbedSession,
    storedSession,
} from "../api/embedService";

// MiComm's email send screen for partner applications (e.g. PBS), opened in an iframe at
// /embed/send-email?code=<single-use code from POST /oauth/embed-codes>.
//
// Messages to the partner page (window.parent, only to the origin it registered):
//   { source: "micomm", type: "ready", screen: "SEND_EMAIL" }
//   { source: "micomm", type: "resize", height }            content height in px, for the iframe
//   { source: "micomm", type: "sent", requestId, recipientCount, status }
//   { source: "micomm", type: "expired" }                   session over; open a new code
//   { source: "micomm", type: "cancel" }                    the user pressed Cancel
// Messages accepted from the partner page (same origin only):
//   { type: "micomm:prefill", fromEmail?, subject?, htmlBody?, recipients?: ["a@x.com", ...] }

function postToParent(session, message) {
    if (session?.parentOrigin && window.parent !== window) {
        window.parent.postMessage({ source: "micomm", ...message }, session.parentOrigin);
    }
}

function newIdempotencyKey() {
    return `embed-${crypto.randomUUID()}`;
}

export default function EmbedSendEmailPage() {
    // Read once, before the effect below removes the code from the address.
    const [code] = useState(() => new URLSearchParams(window.location.search).get("code"));
    const [session, setSession] = useState(() => (code ? null : storedSession()));
    const [fatal, setFatal] = useState(
        code || storedSession() ? null : "This screen must be opened from your application."
    );

    const [templates, setTemplates] = useState([]);
    const [selectedTemplateId, setSelectedTemplateId] = useState("");
    const [fromEmail, setFromEmail] = useState("");
    const [subject, setSubject] = useState("");
    const [htmlBody, setHtmlBody] = useState("");
    const [recipientsText, setRecipientsText] = useState("");

    const [sending, setSending] = useState(false);
    const [error, setError] = useState(null);
    const [result, setResult] = useState(null);
    // Kept across retries of the same message, so a retry after a lost response is not sent twice.
    const idempotencyKey = useRef(newIdempotencyKey());

    const client = useMemo(() => (session ? emailClientFor(session) : null), [session]);
    const containerRef = useRef(null);

    // Swap the code for a session, then take the code out of the address bar and history.
    useEffect(() => {
        if (!code) return;
        window.history.replaceState(null, "", window.location.pathname);
        startEmbedSession(code)
            .then((s) => {
                setSession(s);
                setFromEmail((current) => current || s.defaultFromEmail || "");
            })
            .catch((err) => setFatal(err.message));
    }, [code]);

    // Templates, and tell the partner page the screen is ready.
    useEffect(() => {
        if (!session || !client) return;
        let cancelled = false;
        listEmbedTemplates(client, session).then((list) => {
            if (!cancelled) setTemplates(list);
        });
        postToParent(session, { type: "ready", screen: session.screen });
        return () => {
            cancelled = true;
        };
    }, [session, client]);

    // Pre-fill from the partner page (e.g. the booking's attendees).
    useEffect(() => {
        if (!session) return;
        function onMessage(event) {
            if (event.origin !== session.parentOrigin || event.source !== window.parent) return;
            const data = event.data;
            if (!data || data.type !== "micomm:prefill") return;
            if (typeof data.fromEmail === "string") setFromEmail(data.fromEmail);
            if (typeof data.subject === "string") setSubject(data.subject);
            if (typeof data.htmlBody === "string") setHtmlBody(data.htmlBody);
            if (Array.isArray(data.recipients)) {
                setRecipientsText(data.recipients.filter((r) => typeof r === "string").join("\n"));
            }
            idempotencyKey.current = newIdempotencyKey();
        }
        window.addEventListener("message", onMessage);
        return () => window.removeEventListener("message", onMessage);
    }, [session]);

    // Report the content height so the partner page can size the iframe without scroll bars.
    useEffect(() => {
        if (!session || !containerRef.current) return;
        const observer = new ResizeObserver(() => {
            postToParent(session, { type: "resize", height: Math.ceil(containerRef.current.scrollHeight) });
        });
        observer.observe(containerRef.current);
        return () => observer.disconnect();
    }, [session]);

    // A session that runs out while the screen is open.
    useEffect(() => {
        if (!session) return;
        const timer = setTimeout(() => expire(session), Math.max(0, session.expiresAt - Date.now()));
        return () => clearTimeout(timer);
    }, [session]);

    function expire(s) {
        clearSession();
        setFatal("This screen has expired. Open it again from your application.");
        postToParent(s, { type: "expired" });
    }

    function edited(setter) {
        return (e) => {
            setter(e.target.value);
            idempotencyKey.current = newIdempotencyKey();
        };
    }

    function handleTemplateSelect(templateId) {
        setSelectedTemplateId(templateId);
        idempotencyKey.current = newIdempotencyKey();
        const tpl = templates.find((t) => t.id === templateId);
        if (tpl) {
            setSubject(tpl.subject);
            setHtmlBody(tpl.body);
        }
    }

    async function handleSend(e) {
        e.preventDefault();
        setError(null);
        setResult(null);
        const recipients = recipientsText.split(/[\n,;]/).map((r) => r.trim()).filter(Boolean);
        if (recipients.length === 0) {
            setError("Enter at least one recipient email address");
            return;
        }
        setSending(true);
        try {
            const response = await sendEmbedEmail(client, {
                clubId: session.clubId,
                productId: session.productId,
                fromEmail,
                subject,
                htmlBody,
                recipients,
            }, idempotencyKey.current);
            setResult(response);
            postToParent(session, {
                type: "sent",
                requestId: response.requestId,
                recipientCount: response.recipientCount,
                status: response.status,
            });
            idempotencyKey.current = newIdempotencyKey();
        } catch (err) {
            const status = err.response?.status;
            if ((status === 401 || status === 403) && !err.response?.data?.errorMessage) {
                expire(session);
                return;
            }
            setError(err.response?.data?.errorMessage ?? err.message ?? "Failed to send email");
        } finally {
            setSending(false);
        }
    }

    if (fatal) {
        return (
            <div ref={containerRef} className="p-6">
                <div className="flex items-center gap-2 px-4 py-3 bg-amber-50 text-amber-700 rounded-xl text-sm">
                    <AlertTriangle className="w-4 h-4 shrink-0" /> {fatal}
                </div>
            </div>
        );
    }

    if (!session) {
        return (
            <div ref={containerRef} className="flex items-center gap-2 text-sm text-gray-500 p-6">
                <Loader2 className="w-4 h-4 animate-spin" /> Loading...
            </div>
        );
    }

    return (
        <div ref={containerRef} className="bg-white p-6">
            <div className="flex items-center gap-2.5 mb-1">
                <Send className="w-5 h-5 text-indigo-600" />
                <h1 className="text-base font-bold text-gray-800">Send Email</h1>
            </div>
            <p className="text-xs text-gray-500 mb-5">
                {session.clubName} / {session.productName}
                {session.userName ? ` · ${session.userName}` : ""}
            </p>

            <form onSubmit={handleSend} className="flex flex-col gap-4">
                {templates.length > 0 && (
                    <div className="flex flex-col gap-1.5">
                        <label className="text-sm font-semibold text-gray-700">Template (optional)</label>
                        <select value={selectedTemplateId} onChange={(e) => handleTemplateSelect(e.target.value)} className="input">
                            <option value="">— None, write manually —</option>
                            {templates.map((t) => (
                                <option key={t.id} value={t.id}>{t.name}</option>
                            ))}
                        </select>
                    </div>
                )}

                <div className="flex flex-col gap-1.5">
                    <label className="text-sm font-semibold text-gray-700">From</label>
                    <input type="email" value={fromEmail} onChange={edited(setFromEmail)} required
                        placeholder="noreply@club.com" className="input" />
                </div>

                <div className="flex flex-col gap-1.5">
                    <label className="text-sm font-semibold text-gray-700">Subject</label>
                    <input value={subject} onChange={edited(setSubject)} required className="input" />
                </div>

                <div className="flex flex-col gap-1.5">
                    <label className="text-sm font-semibold text-gray-700">Message (HTML)</label>
                    <textarea value={htmlBody} onChange={edited(setHtmlBody)} required rows={8}
                        placeholder="<p>Hello!</p>" className="input font-mono text-sm" />
                </div>

                <div className="flex flex-col gap-1.5">
                    <label className="text-sm font-semibold text-gray-700">Recipients (one per line, or comma-separated)</label>
                    <textarea value={recipientsText} onChange={edited(setRecipientsText)} required rows={4}
                        placeholder={"jane@example.com\njohn@example.com"} className="input font-mono text-sm" />
                </div>

                <div className="flex items-center gap-3">
                    <button type="submit" disabled={sending} className="btn-primary">
                        {sending && <Loader2 className="w-4 h-4 animate-spin" />}
                        {sending ? "Sending..." : "Send"}
                    </button>
                    {window.parent !== window && (
                        <button type="button" onClick={() => postToParent(session, { type: "cancel" })}
                            className="px-4 py-2 text-sm font-semibold text-gray-600 hover:text-gray-900">
                            Cancel
                        </button>
                    )}
                </div>
            </form>

            {result && (
                <div className="flex items-center gap-2 px-4 py-3 bg-emerald-50 text-emerald-600 rounded-xl text-sm mt-4">
                    <CheckCircle2 className="w-4 h-4 shrink-0" />
                    Queued for {result.recipientCount} recipient(s). Reference: {result.requestId}
                </div>
            )}
            {error && (
                <div className="flex items-center gap-2 px-4 py-3 bg-red-50 text-red-600 rounded-xl text-sm mt-4">
                    <AlertTriangle className="w-4 h-4 shrink-0" /> {error}
                </div>
            )}
        </div>
    );
}
