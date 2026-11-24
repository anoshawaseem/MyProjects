import emailApiClient from "./emailApiClient";

/**
 * Templates with content per channel (EMAIL, SMS, WHATSAPP); clubs created on schema layout 9
 * or later. Other clubs get a 400 whose message says so.
 */

function unwrap(response, fallback) {
    if (!response.data.success) {
        throw new Error(response.data.errorMessage ?? fallback);
    }
    return response.data.data;
}

/** global: undefined = module + global templates, true = global only, false = module only. */
export async function listChannelTemplates(clubId, productId, { module, global, channel } = {}) {
    const response = await emailApiClient.get("/templates", {
        params: { clubId, productId, module, global, channel },
    });
    return unwrap(response, "Failed to load templates");
}

export async function createChannelTemplate(payload) {
    return unwrap(await emailApiClient.post("/templates", payload), "Failed to create template");
}

/** Replaces the template's name and contents: channels left out are removed. */
export async function updateChannelTemplate(clubId, productId, templateId, { name, contents }, module) {
    const response = await emailApiClient.put(`/templates/${templateId}`, { name, contents }, {
        params: { clubId, productId, module },
    });
    return unwrap(response, "Failed to update template");
}

export async function deleteChannelTemplate(clubId, productId, templateId, module) {
    const response = await emailApiClient.delete(`/templates/${templateId}`, {
        params: { clubId, productId, module },
    });
    return unwrap(response, "Failed to delete template");
}

/** The template's other channels as the API takes them back (so an SMS edit leaves them as they are). */
export function contentsWithout(template, channel) {
    return template.contents
        .filter((c) => c.channel !== channel)
        .map(({ channel: ch, subject, body }) => (subject ? { channel: ch, subject, body } : { channel: ch, body }));
}
