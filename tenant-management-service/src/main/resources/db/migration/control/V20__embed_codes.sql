-- Single-use codes that open MiComm's embedded screens (e.g. the email send screen) inside a
-- partner application such as PBS. The partner's server asks for a code with its OAuth token,
-- the browser opens /embed/...?code=..., and the portal swaps the code for a short-lived token.
-- Only a SHA-256 hash of each code is stored. Additive only: no existing table or row is changed.

CREATE TABLE IF NOT EXISTS embed_codes (
    code_hash      CHAR(64) PRIMARY KEY,
    oauth_client_id UUID NOT NULL REFERENCES oauth_clients (id) ON DELETE CASCADE,
    club_id        UUID NOT NULL REFERENCES clubs (id) ON DELETE CASCADE,
    product_id     UUID NOT NULL REFERENCES products (id) ON DELETE CASCADE,
    -- Which screen the code opens, e.g. SEND_EMAIL.
    screen         VARCHAR(30) NOT NULL,
    -- The partner page that frames the screen (scheme://host[:port]); results are posted only to it.
    parent_origin  VARCHAR(255) NOT NULL,
    -- Who is using the screen in the partner application, for audit logs (optional).
    user_ref       VARCHAR(255),
    user_name      VARCHAR(255),
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at     TIMESTAMPTZ NOT NULL,
    used_at        TIMESTAMPTZ
);

CREATE INDEX IF NOT EXISTS idx_embed_codes_expires ON embed_codes (expires_at);
