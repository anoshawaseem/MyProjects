import axios from "axios";

// API calls of the embedded screens (/embed/...), shown inside partner applications such as PBS.
// They never use the portal's sign-in (localStorage): the screen gets its own short-lived token
// by swapping the single-use code from its URL, and keeps it only in this tab's sessionStorage.

const SESSION_KEY = "micomm.embedSession";

const tmClient = axios.create({ baseURL: import.meta.env.VITE_API_BASE_URL });

// React StrictMode runs effects twice in development; a code can be swapped only once, so the
// same promise is handed to both runs.
const pendingExchanges = new Map();

/** Swaps the code for a session: { accessToken, expiresIn, clubId, clubName, productId, ... }. */
export function startEmbedSession(code) {
    if (!pendingExchanges.has(code)) {
        pendingExchanges.set(code, (async () => {
            try {
                const response = await tmClient.post("/embed/session", { code });
                const session = { ...response.data.data, expiresAt: Date.now() + response.data.data.expiresIn * 1000 };
                saveSession(session);
                return session;
            } catch (err) {
                throw new Error(err.response?.data?.errorMessage ?? "Could not open the screen", { cause: err });
            }
        })());
    }
    return pendingExchanges.get(code);
}

/** The session of this tab (survives a reload of the frame), or null when none or expired. */
export function storedSession() {
    try {
        const session = JSON.parse(sessionStorage.getItem(SESSION_KEY));
        return session && session.expiresAt > Date.now() + 5000 ? session : null;
    } catch {
        return null;
    }
}

function saveSession(session) {
    try {
        sessionStorage.setItem(SESSION_KEY, JSON.stringify(session));
    } catch {
        // Storage blocked (e.g. some third-party frame settings): the session lives in memory only.
    }
}

export function clearSession() {
    try {
        sessionStorage.removeItem(SESSION_KEY);
    } catch {
        // ignore
    }
}

/** An email-API client that sends the embedded session's token. */
export function emailClientFor(session) {
    return axios.create({
        baseURL: import.meta.env.VITE_EMAIL_API_BASE_URL,
        headers: { Authorization: `Bearer ${session.accessToken}` },
    });
}

function unwrap(response, fallback) {
    if (!response.data.success) {
        throw new Error(response.data.errorMessage ?? fallback);
    }
    return response.data.data;
}

export async function listEmbedTemplates(client, session) {
    const params = { clubId: session.clubId, productId: session.productId };
    const [own, global] = await Promise.all([
        client.get("/emails/templates", { params }).then((r) => unwrap(r, "Failed to load templates")).catch(() => []),
        // Clubs created before global templates have none (the call is rejected).
        client.get("/emails/global-templates", { params }).then((r) => unwrap(r, "")).catch(() => []),
    ]);
    return [...own, ...global.map((t) => ({ ...t, name: `${t.name} (global)` }))];
}

/** payload as for POST /emails/send-bulk; idempotencyKey makes a retry safe. */
export async function sendEmbedEmail(client, payload, idempotencyKey) {
    const response = await client.post("/emails/send-bulk", payload, {
        headers: { "Idempotency-Key": idempotencyKey },
    });
    return unwrap(response, "Failed to send email");
}
