-- ============================================================================
-- MiComm: managing portal users directly in the database
-- ============================================================================
-- The portal has no user management screen yet, so users are added here.
--
-- Run against the CONTROL database (micomm_control), e.g.
--   psql -h <db host> -U micomm -d micomm_control
-- then run ONE section at a time, after replacing its <placeholders>.
--
-- Passwords are hashed by PostgreSQL itself (pgcrypto bcrypt, the format the
-- login checks); never put a plain password in any column.
--
-- Roles:
--   ORG_ADMIN     platform admin: every club, product and onboarding (club_id NULL)
--   TENANT_ADMIN  club admin: only their own club (club_id required)
--
-- Login matches the email exactly as stored, so enter it the way the user will type it.
-- ============================================================================


-- ----------------------------------------------------------------------------
-- 0. Once: make sure the bcrypt functions exist (already there when the
--    service created the database; harmless to run again).
-- ----------------------------------------------------------------------------
CREATE EXTENSION IF NOT EXISTS pgcrypto;


-- ----------------------------------------------------------------------------
-- 1. See who exists
-- ----------------------------------------------------------------------------
SELECT u.email, u.full_name, u.role, c.slug AS club, u.status, u.last_login_at, u.created_at
FROM users u
LEFT JOIN clubs c ON c.id = u.club_id
ORDER BY u.created_at;


-- ----------------------------------------------------------------------------
-- 2. Add a platform admin (ORG_ADMIN)
-- ----------------------------------------------------------------------------
INSERT INTO users (email, password_hash, full_name, role, club_id, status)
VALUES ('<email>',
        crypt('<password>', gen_salt('bf', 10)),
        '<full name>',
        'ORG_ADMIN', NULL, 'ACTIVE')
RETURNING email, role, status;


-- ----------------------------------------------------------------------------
-- 3. Add a club admin (TENANT_ADMIN)
--    First find the club's slug:
-- ----------------------------------------------------------------------------
SELECT slug, name, status FROM clubs ORDER BY name;

--    Then (fails with "chk_tenant_admin_has_org" if the slug does not exist):
INSERT INTO users (email, password_hash, full_name, role, club_id, status)
VALUES ('<email>',
        crypt('<password>', gen_salt('bf', 10)),
        '<full name>',
        'TENANT_ADMIN',
        (SELECT id FROM clubs WHERE slug = '<club slug>'),
        'ACTIVE')
RETURNING email, role, status;


-- ----------------------------------------------------------------------------
-- 4. Reset a password
-- ----------------------------------------------------------------------------
UPDATE users
SET password_hash = crypt('<new password>', gen_salt('bf', 10)), updated_at = now()
WHERE email = '<email>'
RETURNING email;   -- no row returned = no user with that email


-- ----------------------------------------------------------------------------
-- 5. Disable a user (they can no longer sign in), or enable them again.
--    A session already signed in keeps working until its token expires
--    (micomm.jwt.access-token-expiry-minutes, 120 by default).
-- ----------------------------------------------------------------------------
UPDATE users SET status = 'DISABLED', updated_at = now() WHERE email = '<email>' RETURNING email, status;
UPDATE users SET status = 'ACTIVE',   updated_at = now() WHERE email = '<email>' RETURNING email, status;


-- ----------------------------------------------------------------------------
-- After running: clear the terminal / psql history if it shows the password
-- (psql: \s shows it; delete ~/.psql_history entries or run with HISTFILE=/dev/null).
-- ----------------------------------------------------------------------------
