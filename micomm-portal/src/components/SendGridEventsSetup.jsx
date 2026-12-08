import { useState } from "react";
import { Activity, CheckCircle2, Copy, Loader2 } from "lucide-react";
import { eventWebhookUrl, hasEventWebhookKey, setEventWebhookKey } from "../api/providerService";

/**
 * Delivery events for the club's SendGrid accounts: the webhook URL to give SendGrid, and the
 * verification key SendGrid shows once signing is on. Until the key is set, MiComm refuses the
 * account's event posts, so recipients stay "SENT".
 */
export default function SendGridEventsSetup({ clubId, accounts, onUpdated }) {
    if (accounts.length === 0) return null;
    return (
        <section className="bg-white border border-gray-200 rounded-2xl p-6 mt-5 shadow-sm">
            <div className="flex items-center gap-2.5 mb-1">
                <Activity className="w-5 h-5 text-indigo-600" />
                <h2 className="text-base font-bold text-gray-800">Delivery Events (SendGrid)</h2>
            </div>
            <p className="text-sm text-gray-500 mb-4">
                MiComm records whether each email was delivered, bounced or dropped. In SendGrid, open
                Settings &gt; Mail Settings &gt; Event Webhook, paste the URL below as the Post URL, select the
                events (Processed, Delivered, Deferred, Bounced, Dropped; optionally Opened, Clicked, Spam
                Reports, Unsubscribes), turn on Signature Verification, then paste the verification key
                SendGrid shows here.
            </p>
            <div className="flex flex-col gap-4">
                {accounts.map((a) => (
                    <AccountRow key={a.id} clubId={clubId} account={a} onUpdated={onUpdated} />
                ))}
            </div>
        </section>
    );
}

function AccountRow({ clubId, account, onUpdated }) {
    const [key, setKey] = useState("");
    const [saving, setSaving] = useState(false);
    const [error, setError] = useState(null);
    const [copied, setCopied] = useState(false);
    const url = eventWebhookUrl(account.id);
    const ready = hasEventWebhookKey(account);

    async function save(value) {
        setSaving(true);
        setError(null);
        try {
            onUpdated(await setEventWebhookKey(clubId, account.id, value));
            setKey("");
        } catch (err) {
            setError(err.response?.data?.errorMessage ?? err.response?.data?.message ?? "Failed to save the key");
        } finally {
            setSaving(false);
        }
    }

    async function copy() {
        try {
            await navigator.clipboard.writeText(url);
            setCopied(true);
            setTimeout(() => setCopied(false), 2000);
        } catch {
            // Clipboard blocked: the URL is selectable.
        }
    }

    return (
        <div className="p-4 rounded-xl border border-gray-200">
            <div className="flex flex-wrap items-center justify-between gap-2 mb-3">
                <p className="text-sm font-semibold text-gray-800">
                    {account.name}
                    {account.status !== "ACTIVE" && <span className="text-gray-400 font-normal"> (disabled)</span>}
                </p>
                <span className={`px-2 py-0.5 rounded-full text-xs font-semibold ${ready
                    ? "bg-emerald-50 text-emerald-700" : "bg-amber-50 text-amber-700"}`}>
                    {ready ? "Receiving events" : "Not set up"}
                </span>
            </div>

            <label className="text-xs font-semibold text-gray-600">Post URL</label>
            <div className="flex items-center gap-2 mt-1 mb-3">
                <code className="flex-1 min-w-0 px-3 py-2 bg-gray-50 border border-gray-200 rounded-lg text-xs break-all">
                    {url}
                </code>
                <button type="button" onClick={copy} className="text-gray-500 hover:text-gray-800" title="Copy URL">
                    {copied ? <CheckCircle2 className="w-4 h-4 text-emerald-600" /> : <Copy className="w-4 h-4" />}
                </button>
            </div>

            <label className="text-xs font-semibold text-gray-600" htmlFor={`key-${account.id}`}>
                {ready ? "Replace verification key" : "Verification key"}
            </label>
            <textarea
                id={`key-${account.id}`}
                value={key}
                onChange={(e) => setKey(e.target.value)}
                rows={2}
                placeholder="MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE..."
                className="input font-mono text-xs mt-1"
            />
            <div className="flex items-center gap-3 mt-2">
                <button
                    type="button"
                    onClick={() => save(key)}
                    disabled={saving || !key.trim()}
                    className="btn-primary"
                >
                    {saving && <Loader2 className="w-4 h-4 animate-spin" />}
                    Save key
                </button>
                {ready && (
                    <button
                        type="button"
                        onClick={() => save("")}
                        disabled={saving}
                        className="text-sm text-gray-500 hover:text-red-600"
                    >
                        Remove key
                    </button>
                )}
            </div>
            {error && <p className="text-sm text-red-600 mt-2" role="alert">{error}</p>}
        </div>
    );
}
