// Merge fields: {{name}} placeholders in an email's subject and body. The email-service fills them
// per recipient (TemplateRenderer); these helpers build what the send screens pass to it.

export const PLACEHOLDER = /\{\{\s*([A-Za-z][A-Za-z0-9_]*)\s*}}/g;

/** Fields MiComm fills itself from the club and product. */
export const AUTO_FIELDS = ["clubName", "productName"];

/** Offered as insert buttons on the send screens, besides any already in the content. */
export const SUGGESTED_FIELDS = [...AUTO_FIELDS, "memberName"];

/** Placeholder names in the given texts, in order of first appearance. */
export function placeholdersIn(...texts) {
    const names = new Set();
    for (const text of texts) {
        for (const match of (text ?? "").matchAll(PLACEHOLDER)) names.add(match[1]);
    }
    return [...names];
}

/** Recipient emails from a textarea: one per line, or separated by commas or semicolons. */
export function parseRecipients(text) {
    return [...new Set((text ?? "").split(/[\n,;]/).map((r) => r.trim()).filter(Boolean))];
}

/** Puts {{name}} at the cursor of an input or textarea; returns the new text and cursor position. */
export function insertToken(el, value, name) {
    const token = `{{${name}}}`;
    const start = el?.selectionStart ?? value.length;
    const end = el?.selectionEnd ?? value.length;
    return { text: value.slice(0, start) + token + value.slice(end), caret: start + token.length };
}

function filled(values) {
    return Object.fromEntries(Object.entries(values ?? {}).filter(([, v]) => v?.trim()));
}

/**
 * The send request's merge parts.
 *
 * auto: { clubName, productName } values; values: { all: {field: value}, byEmail: {email: {field: value}} }.
 * A recipient's own value wins over the one for everyone. Content without placeholders is sent
 * as written (no variables, so the server does not merge it).
 *
 * Returns { variables, recipients, missing }: missing lists fields some recipient has no value for.
 */
export function buildMergePayload({ subject, htmlBody, emails, auto, values }) {
    const used = placeholdersIn(subject, htmlBody);
    if (used.length === 0) return { variables: undefined, recipients: emails, missing: [] };

    const variables = { ...filled(auto), ...filled(values.all) };
    const recipients = emails.map((email) => {
        const own = filled(values.byEmail[email.toLowerCase()]);
        return Object.keys(own).length ? { email, variables: own } : email;
    });
    const missing = used.filter((field) => !variables[field]
        && recipients.some((r) => typeof r === "string" || !r.variables[field]));
    return { variables, recipients, missing };
}

export const emptyMergeValues = () => ({ all: {}, byEmail: {} });
