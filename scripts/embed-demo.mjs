#!/usr/bin/env node
// Stand-in for a partner application (e.g. PBS) that embeds MiComm's email send screen.
// Plays both parts of the partner: its SERVER (holds the private key, gets the OAuth token,
// asks MiComm for a single-use embed code) and its PAGE (frames the screen, listens for results).
// Node 20+, no dependencies. Also a reference for partners: see docs/embed-send-email.md.
//
//   MICOMM_TOKEN_URL=http://localhost:8081/oauth/token \
//   MICOMM_CLIENT_ID=mcc_... MICOMM_PRIVATE_KEY=./private.pem \
//   MICOMM_PRODUCT_ID=<product uuid> \
//   node scripts/embed-demo.mjs          # then open http://localhost:5500
//
// Optional: PORT (5500), PARENT_ORIGIN (http://localhost:<PORT>; must be on MiComm's
// micomm.embed.allowed-origins list), MICOMM_EMBED_CODES_URL (token URL with
// /oauth/token -> /oauth/embed-codes).
import { createServer } from "node:http";
import { readFileSync, existsSync } from "node:fs";
import { createPrivateKey, randomUUID, sign } from "node:crypto";

const env = (name, fallback) => {
    const value = process.env[name] ?? fallback;
    if (value === undefined) {
        console.error(`Set ${name}`);
        process.exit(1);
    }
    return value;
};

const PORT = Number(env("PORT", "5500"));
const TOKEN_URL = env("MICOMM_TOKEN_URL", "http://localhost:8081/oauth/token");
const EMBED_CODES_URL = env("MICOMM_EMBED_CODES_URL", TOKEN_URL.replace(/\/oauth\/token$/, "/oauth/embed-codes"));
const CLIENT_ID = env("MICOMM_CLIENT_ID");
const PRODUCT_ID = env("MICOMM_PRODUCT_ID");
const PARENT_ORIGIN = env("PARENT_ORIGIN", `http://localhost:${PORT}`);
const keyText = env("MICOMM_PRIVATE_KEY");
const privateKey = createPrivateKey(existsSync(keyText) ? readFileSync(keyText) : keyText);
const ALG = privateKey.asymmetricKeyType === "ec" ? "ES256" : "RS256";

// ---- Partner SERVER part -------------------------------------------------------------------

const b64url = (data) => Buffer.from(data).toString("base64url");

/** RFC 7523 client assertion, signed with the private key; a new jti every time. */
function clientAssertion() {
    const now = Math.floor(Date.now() / 1000);
    const header = b64url(JSON.stringify({ alg: ALG, typ: "JWT" }));
    const payload = b64url(JSON.stringify({
        iss: CLIENT_ID, sub: CLIENT_ID, aud: TOKEN_URL, iat: now, exp: now + 60, jti: randomUUID(),
    }));
    const signature = sign("sha256", Buffer.from(`${header}.${payload}`),
        ALG === "ES256" ? { key: privateKey, dsaEncoding: "ieee-p1363" } : privateKey);
    return `${header}.${payload}.${b64url(signature)}`;
}

let cachedToken = null; // { value, expiresAt }

/** The OAuth access token, reused until a minute before it expires. */
async function accessToken() {
    if (cachedToken && cachedToken.expiresAt - 60_000 > Date.now()) {
        return cachedToken.value;
    }
    const response = await fetch(TOKEN_URL, {
        method: "POST",
        headers: { "Content-Type": "application/x-www-form-urlencoded" },
        body: new URLSearchParams({
            grant_type: "client_credentials",
            client_assertion_type: "urn:ietf:params:oauth:client-assertion-type:jwt-bearer",
            client_assertion: clientAssertion(),
        }),
    });
    const body = await response.json();
    if (!response.ok) {
        throw new Error(`Token request failed: ${body.error_description ?? response.status}`);
    }
    cachedToken = { value: body.access_token, expiresAt: Date.now() + body.expires_in * 1000 };
    return cachedToken.value;
}

/** Asks MiComm for a single-use link to the send screen, for the user signed in to the partner. */
async function embedLink(user) {
    const response = await fetch(EMBED_CODES_URL, {
        method: "POST",
        headers: { Authorization: `Bearer ${await accessToken()}`, "Content-Type": "application/json" },
        body: JSON.stringify({
            productId: PRODUCT_ID, parentOrigin: PARENT_ORIGIN, userRef: user.id, userName: user.name,
        }),
    });
    const body = await response.json().catch(() => ({}));
    if (!response.ok || !body.success) {
        throw new Error(`Embed code request failed (${response.status}): ${body.errorMessage ?? ""}`);
    }
    return body.data.embedUrl;
}

// ---- Partner PAGE part ---------------------------------------------------------------------

const PAGE = `<!doctype html>
<html><head><meta charset="utf-8"><title>PBS – MiComm embed demo</title>
<style>
 body { font-family: system-ui, sans-serif; margin: 2rem; background: #f4f5f7; color: #222; }
 #frame { width: 100%; max-width: 720px; border: 1px solid #ccd; border-radius: 12px; background: #fff; display: none; }
 button { padding: .5rem 1rem; margin-right: .5rem; }
 #log { font: 12px monospace; white-space: pre-wrap; background: #fff; padding: 1rem; margin-top: 1rem; max-width: 720px; }
</style></head>
<body>
 <h2>PBS (demo partner page)</h2>
 <p>A booking with two attendees. "Email attendees" opens MiComm's send screen.</p>
 <button id="open">Email attendees</button>
 <iframe id="frame" title="MiComm – send email"></iframe>
 <div id="log"></div>
<script>
const MICOMM_ORIGIN_OF = (url) => new URL(url).origin;
const frame = document.getElementById("frame");
const log = (m) => document.getElementById("log").textContent += m + "\\n";
let micommOrigin = null;

document.getElementById("open").onclick = async () => {
  // The partner's own backend asks MiComm for the link; the browser never sees a key or token.
  const r = await fetch("/embed-link", { method: "POST" });
  const body = await r.json();
  if (!r.ok) { log("Error: " + body.error); return; }
  micommOrigin = MICOMM_ORIGIN_OF(body.embedUrl);
  frame.style.display = "block";
  frame.src = body.embedUrl;
};

window.addEventListener("message", (event) => {
  if (event.origin !== micommOrigin || event.data?.source !== "micomm") return;  // only MiComm
  const msg = event.data;
  if (msg.type === "resize") { frame.style.height = msg.height + "px"; return; }
  log("MiComm: " + JSON.stringify(msg));
  if (msg.type === "ready") {
    frame.contentWindow.postMessage({
      type: "micomm:prefill",
      subject: "Your booking at the club",
      htmlBody: "<p>Hi {{memberName}}, see you on {{bookingDate}} at {{clubName}}.</p>",
      recipients: [
        { email: "attendee1@example.com", variables: { memberName: "Jane" } },
        { email: "attendee2@example.com", variables: { memberName: "John" } },
      ],
      variables: { bookingDate: "Saturday" },
    }, micommOrigin);
  }
  if (msg.type === "sent" || msg.type === "cancel" || msg.type === "expired") {
    frame.style.display = "none"; frame.src = "about:blank";
  }
});
</script></body></html>`;

createServer(async (req, res) => {
    if (req.method === "GET" && (req.url === "/" || req.url === "/index.html")) {
        res.writeHead(200, { "Content-Type": "text/html; charset=utf-8" }).end(PAGE);
        return;
    }
    if (req.method === "POST" && req.url === "/embed-link") {
        try {
            // In PBS: the signed-in user's id and name from its own session.
            const url = await embedLink({ id: "demo-user-1", name: "Demo Booking Officer" });
            res.writeHead(200, { "Content-Type": "application/json" }).end(JSON.stringify({ embedUrl: url }));
        } catch (err) {
            res.writeHead(502, { "Content-Type": "application/json" }).end(JSON.stringify({ error: err.message }));
        }
        return;
    }
    res.writeHead(404).end();
}).listen(PORT, () => console.log(`Demo partner page on http://localhost:${PORT} (origin ${PARENT_ORIGIN})`));
