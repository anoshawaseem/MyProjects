#!/usr/bin/env node
// Prints the SQL that creates a portal user (default role ORG_ADMIN, the platform admin).
// There is no sign-up endpoint: the first admin is created this way, every other user and club
// in the portal afterwards.
//
//   npm install                     (repo root, once: installs bcryptjs)
//   ADMIN_PASSWORD='...' node scripts/create-admin.mjs admin@example.com "Full Name" > admin.sql
//   psql -h <host> -U <user> -d micomm_control -f admin.sql
//
// The password is read from ADMIN_PASSWORD so it never appears in the shell history or process
// list as an argument. Delete admin.sql afterwards: it holds the password hash.
import bcrypt from "bcryptjs";

const [email, fullName = "Administrator", role = "ORG_ADMIN"] = process.argv.slice(2);
const password = process.env.ADMIN_PASSWORD;

if (!email || !/^[^@\s]+@[^@\s]+$/.test(email)) {
    console.error("Usage: ADMIN_PASSWORD=... node scripts/create-admin.mjs <email> [\"Full Name\"] [ORG_ADMIN]");
    process.exit(1);
}
if (!password || password.length < 12) {
    console.error("Set ADMIN_PASSWORD to the new user's password (at least 12 characters).");
    process.exit(1);
}
if (role !== "ORG_ADMIN") {
    // A TENANT_ADMIN also needs a club_id; create those in the portal instead.
    console.error("Only ORG_ADMIN users are created with this script.");
    process.exit(1);
}

const quote = (s) => `'${String(s).replace(/'/g, "''")}'`;
const hash = bcrypt.hashSync(password, 10);

console.log(`INSERT INTO users (email, password_hash, full_name, role, status)
VALUES (${quote(email)}, ${quote(hash)}, ${quote(fullName)}, 'ORG_ADMIN', 'ACTIVE');`);
