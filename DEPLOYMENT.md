# Deploying MiComm

MiComm is two Spring Boot services, a React portal, PostgreSQL and Kafka.

| Part | What it is | Port | Build output |
|---|---|---|---|
| tenant-management-service | Login and JWTs, clubs, onboarding, products, providers, API keys, OAuth token endpoint | 8081 | `tenant-management-service/target/tenant-management-service-*.jar` |
| email-service | Send and read API, templates, Kafka send workers | 8082 | `email-service/target/email-service-*.jar` |
| micomm-portal | Admin web app (static files) | — | `micomm-portal/dist/` |
| PostgreSQL 16 | `micomm_control` (shared setup) and `micomm_platform` (one schema per club) | 5432 | — |
| Kafka 3.x / 4.x | Topics `email.send.v1`, `notification.send.v1`, `email.result.v1` (the email-service creates them) | 9092 | — |

The email-service also needs outbound HTTPS to SendGrid and Twilio, and SMTP (587/465) to clubs' mail servers.

## 1. Build

Requires JDK 21 (`JAVA_HOME`) and Node.js 20+.

```bash
# Both services and the shared library; runnable jars land in each service's target/
./mvnw -B clean package            # add -DskipTests to skip the tests

# Portal: the API addresses are baked in at build time
cd micomm-portal
npm ci
VITE_API_BASE_URL=https://<domain>/tm-api \
VITE_EMAIL_API_BASE_URL=https://<domain>/api/v1 \
npm run build                      # static files in dist/
```

No Maven toolchains file is needed: the build uses `JAVA_HOME`. Developers whose default JDK is
not 21 can register a JDK 21 in `~/.m2/toolchains.xml`; when that file exists the
`jdk21-toolchain` profile switches on and uses it (turn it off with `-P!jdk21-toolchain`). See
`micomm-portal/.env.example` for the portal's variables.

## 2. Database

Create the two databases and one account that owns them; the account must be able to create
schemas in `micomm_platform` (onboarding creates a `tenant_<club slug>` schema per club).

```sql
CREATE ROLE micomm LOGIN PASSWORD '<strong password>';
CREATE DATABASE micomm_control OWNER micomm;
CREATE DATABASE micomm_platform OWNER micomm;
```

Tables are created by the services, not by hand:
- tenant-management-service runs its Flyway migrations on `micomm_control` at startup;
- onboarding a club creates that club's schema in `micomm_platform`;
- email-service creates `email_service.send_idempotency` at startup.

## 3. Environment variables

Secrets have **no defaults**: a service does not start until they are set.

| Variable | tenant-management | email-service | Notes |
|---|---|---|---|
| `JWT_SECRET` | required | required | Base64 key, at least 32 bytes. **Same value in both.** Generate with `openssl rand -base64 48`. |
| `INTERNAL_API_KEY` | required | required | Random string, **same value in both**. Protects `/internal/**`. |
| `DB_USERNAME` / `DB_PASSWORD` | required | required | The database account from step 2. |
| `DB_HOST` / `DB_PORT` | optional | optional | Default `localhost` / `5432`. |
| `CONTROL_DB_NAME` / `PLATFORM_DB_NAME` | optional | `PLATFORM_DB_NAME` | Default `micomm_control` / `micomm_platform`. |
| `CORS_ALLOWED_ORIGINS` | recommended | recommended | The portal's origin(s), comma-separated, e.g. `https://micomm.globalnorthstar.net`. Default `http://localhost:5173`. |
| `OAUTH_TOKEN_AUDIENCE` | recommended | — | The public token URL, default `https://micomm.globalnorthstar.net/tm-api/oauth/token`. When set it replaces the default, so it must include the public URL. Partner apps put exactly this in their assertions' `aud`. |
| `EMBED_ALLOWED_ORIGINS` | optional | — | Partner pages allowed to embed MiComm screens (for every app), comma-separated. Default `https://premiumbookconf.miclub.com.au` (PBS) plus `http://localhost:5174` and `http://127.0.0.1:5174`, the latter two only while partners test locally against the live MiComm. Set but empty = embedding off. When set, it replaces the default. Must match Nginx `frame-ancestors` below. |
| `EMBED_PORTAL_URL` | optional | — | The portal's public URL; embed links point at `<url>/embed/...`. Default `https://micomm.globalnorthstar.net`. |
| `KAFKA_BOOTSTRAP_SERVERS` | — | optional | Default `localhost:9092`. |
| `TENANT_MGMT_BASE_URL` | — | optional | How email-service reaches tenant-management, default `http://localhost:8081`. Use the internal address, not the public one. |

Any other setting in the `application.yml` files can be overridden the same way (Spring maps
`MICOMM_PARTITIONING_MONTHS_AHEAD` to `micomm.partitioning.months-ahead`, for example).

## 4. Run

Start Kafka and PostgreSQL, then tenant-management-service (its migrations must finish first),
then email-service:

```bash
java -jar tenant-management-service/target/tenant-management-service-*.jar
java -jar email-service/target/email-service-*.jar
```

Serve `micomm-portal/dist/` as static files, with every unknown path falling back to `index.html`
(the portal uses browser routes such as `/clubs/<id>/providers`).

### Reverse proxy

Never expose `/internal/**` of tenant-management-service publicly: it returns club schema names
and provider credentials, protected only by `INTERNAL_API_KEY`. Example Nginx locations, with the
portal and both APIs on one domain:

```nginx
location /tm-api/internal/ { return 404; }
location /tm-api/ { proxy_pass http://127.0.0.1:8081/; }
location /api/    { proxy_pass http://127.0.0.1:8082/api/; }

# Embedded screens (e.g. the email send screen inside PBS): only the listed partner pages may
# frame them. Keep the list equal to EMBED_ALLOWED_ORIGINS. `try_files /index.html` (not
# `$uri /index.html`) keeps the request in this block, so the header is sent. The two local
# origins are for partners testing from their machines; remove them (here and in the setting)
# when that testing ends.
location /embed/ {
    root /srv/micomm-portal;
    add_header Content-Security-Policy "frame-ancestors https://premiumbookconf.miclub.com.au http://localhost:5174 http://127.0.0.1:5174" always;
    add_header Referrer-Policy "no-referrer" always;
    try_files /index.html =404;
}

# The rest of the portal must not be framed by anyone.
location / {
    root /srv/micomm-portal;
    add_header Content-Security-Policy "frame-ancestors 'self'" always;
    try_files $uri /index.html;
}
```

SendGrid delivery events arrive at `https://<domain>/api/v1/webhooks/sendgrid/<provider account id>`
(through the `/api/` location above, no login). Each club sets this URL in its SendGrid account
(Settings > Mail Settings > Event Webhook, with Signature Verification on) and pastes SendGrid's
verification key on the portal's Provider Setup page; posts without a valid signature are refused.
Events are stored for clubs on schema layouts "7" to "9".

With `CORS_ALLOWED_ORIGINS` set to the portal's origin, the proxy no longer needs to remove the
browser's `Origin` header. Partner applications call `/tm-api/oauth/embed-codes` from their
servers, so no CORS entry is needed for them. See `docs/embed-send-email.md`.

## 5. Create the first admin user

There is no sign-up endpoint. Create the first platform admin with the helper script, which
prints the SQL with a bcrypt hash of the password:

```bash
npm install          # repo root, once (installs bcryptjs)
ADMIN_PASSWORD='<password>' node scripts/create-admin.mjs admin@example.com "Admin Name" > admin.sql
psql -h <host> -U micomm -d micomm_control -f admin.sql
rm admin.sql
```

Run it only after tenant-management-service has started once (its migrations create the `users`
table). Sign in to the portal with that email and password; clubs, products and provider accounts
are then created in the portal.

The portal has no user management yet: every further user is added the same way. For a club
admin (`TENANT_ADMIN`, limited to one club), insert the row by hand with the club's id:

```sql
INSERT INTO users (email, password_hash, full_name, role, club_id, status)
VALUES ('admin@club.com', '<bcrypt hash>', 'Club Admin', 'TENANT_ADMIN',
        (SELECT id FROM clubs WHERE slug = '<club slug>'), 'ACTIVE');
```

(Get a bcrypt hash with `node -e "console.log(require('bcryptjs').hashSync(process.env.P, 10))"`
and the password in `P`.)

## 6. Local development

```bash
cp tenant-management-service/config/local.example.yml tenant-management-service/config/local.yml
cp email-service/config/local.example.yml email-service/config/local.yml
cp micomm-portal/.env.example micomm-portal/.env
# fill in the local.yml files (same JWT secret and internal key in both)

./mvnw -pl common-lib install                       # after changing common-lib
./mvnw -pl tenant-management-service spring-boot:run
./mvnw -pl email-service spring-boot:run
cd micomm-portal && npm install && npm run dev      # http://localhost:5173
```

`config/local.yml` and `.env` are git-ignored; never commit secrets.

## Checks after deploying

1. Both services log `Started ...Application`; tenant-management logs the Flyway migrations.
2. Sign in to the portal with the first admin.
3. Create and onboard a test club: its `tenant_<slug>` schema appears in `micomm_platform`.
4. `https://<domain>/tm-api/internal/...` returns 404 from outside.
