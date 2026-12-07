# Embedding MiComm's email send screen (PBS)

PBS can show MiComm's **Send Email** screen inside its own pages (an iframe). PBS users do not
sign in to MiComm: PBS's server opens the screen for them with the MiComm app (OAuth client) it
already uses for the API. The screen is fixed to the app's club and the chosen product.

| | Live | Local development |
|---|---|---|
| Token URL | `https://micomm.globalnorthstar.net/tm-api/oauth/token` | `http://localhost:8081/oauth/token` |
| Embed code URL | `https://micomm.globalnorthstar.net/tm-api/oauth/embed-codes` | `http://localhost:8081/oauth/embed-codes` |
| Allowed parent page | `https://premiumbookconf.miclub.com.au` | `http://localhost:5500` (demo) |

The MiComm app needs the scope `email:send`; add `templates:read` to let users pick the club's
templates in the screen. Create the app on the club's **Apps** page in the MiComm portal.

## How it works

```
PBS browser            PBS server                         MiComm
    | click "Email" -->  |                                    |
    |                    | 1. POST /oauth/token (signed JWT) ->|  (cached ~15 min)
    |                    | 2. POST /oauth/embed-codes ------->|  single-use code, 60 s
    | <-- embedUrl ----- |                                    |
    | 3. <iframe src=embedUrl> ------------------------------>|  swaps code for a 30-min session
    | <== postMessage: ready / resize / sent / cancel / expired|
```

The browser never receives the private key or PBS's access token; only a code that works once,
for 60 seconds, and only for a page on `https://premiumbookconf.miclub.com.au`.

## 1. Server side (PBS)

Get the access token exactly as in the integration brief (section 2), then, **for each time a user
opens the screen**:

```
POST https://micomm.globalnorthstar.net/tm-api/oauth/embed-codes
Authorization: Bearer <access token>
Content-Type: application/json

{
  "productId": "f721333c-d2ff-4276-a09e-0e8a573d562d",
  "parentOrigin": "https://premiumbookconf.miclub.com.au",
  "userRef": "pbs-user-123",          (optional: PBS's id of the user, kept in MiComm's audit log)
  "userName": "Jane Smith"            (optional: shown in the screen and the audit log)
}
```

Response `201`:
```json
{ "success": true, "data": {
  "code": "…",
  "embedUrl": "https://micomm.globalnorthstar.net/embed/send-email?code=…",
  "expiresIn": 60 } }
```

Hand `embedUrl` to the browser straight away. Errors: `401` token missing/expired (get a new
token, retry once), `403` origin not allowed or no `email:send` scope, `404` product not active
for the club.

## 2. Browser side (PBS page)

```html
<iframe id="micomm" title="Send email" style="width:100%;border:0"></iframe>
<script>
const MICOMM = "https://micomm.globalnorthstar.net";
const frame = document.getElementById("micomm");

async function openEmail(attendees) {
  const { embedUrl } = await (await fetch("/your-pbs-endpoint/micomm-embed-link", { method: "POST" })).json();
  frame.src = embedUrl;
  frame.dataset.prefill = JSON.stringify(attendees);
}

window.addEventListener("message", (event) => {
  if (event.origin !== MICOMM || event.data?.source !== "micomm") return;   // only MiComm
  const msg = event.data;
  switch (msg.type) {
    case "ready":   // optional: pre-fill the form
      frame.contentWindow.postMessage({
        type: "micomm:prefill",
        subject: "Your booking",
        htmlBody: "<p>Hi {{memberName}}, see you on {{bookingDate}} at {{clubName}}.</p>",
        // ["a@x.com", ...] or [{ email: "a@x.com", variables: { memberName: "Jane" } }, ...]
        recipients: JSON.parse(frame.dataset.prefill || "[]"),
        variables: { bookingDate: "Saturday 12 December" },     // the same for every recipient
        // fromEmail: "bookings@club.com"
      }, MICOMM);
      break;
    case "resize":  frame.style.height = msg.height + "px"; break;
    case "sent":    /* msg.requestId, msg.recipientCount: store, close the frame, show a notice */ break;
    case "cancel":  /* close the frame */ break;
    case "expired": /* session ended (30 min): close, or open a new embedUrl */ break;
  }
});
</script>
```

Messages from MiComm (`event.data`, always with `source: "micomm"`):

| type | fields | when |
|---|---|---|
| `ready` | `screen` | the form is loaded; send `micomm:prefill` now if wanted |
| `resize` | `height` (px) | content height changed |
| `sent` | `requestId`, `recipientCount`, `status` | the email was queued (`QUEUED`) |
| `cancel` | | user pressed Cancel |
| `expired` | | the 30-minute session ended |

Message to MiComm: `micomm:prefill` with any of `fromEmail`, `subject`, `htmlBody`,
`recipients` and `variables`. The user can still change everything before sending.

- `recipients`: email strings, or objects `{ email, variables }` with that person's own merge values.
- `variables`: merge values for everyone, e.g. `{ "bookingDate": "Saturday 12 December" }`.

Merge fields are `{{name}}` placeholders in the subject and message. MiComm fills `{{clubName}}` and
`{{productName}}` itself; every other field needs a value, either for everyone or per recipient
(a person's own value wins). The screen has buttons to insert fields and inputs for their values,
and refuses to send while a field has no value.

The send result (delivered / failed per recipient) can be read with the API using
`requestId` (integration brief, section 3.4; needs `email:read`).

## Rules

- Ask for a new code every time the screen is opened; a code works once, within 60 seconds.
- Never put the private key, the access token or the code request in browser code.
- The screen only works inside pages on the allowed origin. Another domain (e.g. a test server)
  must be added by MiComm first (`EMBED_ALLOWED_ORIGINS` and the Nginx `frame-ancestors` list).
- What is sent through the screen appears in MiComm's history and audit log as the MiComm app,
  with the `userName` given.

## Trying it locally

`scripts/embed-demo.mjs` plays PBS (server and page) against a local MiComm:

```bash
MICOMM_CLIENT_ID=mcc_... MICOMM_PRIVATE_KEY=./private.pem \
MICOMM_PRODUCT_ID=<product id> node scripts/embed-demo.mjs
# open http://localhost:5500 and press "Email attendees"
```

tenant-management must allow `http://localhost:5500`
(`micomm.embed.allowed-origins` in `config/local.yml`, or `EMBED_ALLOWED_ORIGINS`).
