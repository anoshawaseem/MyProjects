import apiClient from "./apiClient";

export async function listProviderTypes() {
    const res = await apiClient.get("/provider-types");
    return res.data.data;
}

export async function listProviderAccounts(clubId) {
    const res = await apiClient.get(`/clubs/${clubId}/provider-accounts`);
    return res.data.data;
}

export async function createProviderAccount(clubId, providerTypeId, name, secretReference, configJson) {
    const res = await apiClient.post(`/clubs/${clubId}/provider-accounts`, {
        providerTypeId, name, secretReference, configJson,
    });
    return res.data.data;
}

/**
 * Sets the key that verifies a SendGrid account's delivery events (Event Webhook); "" removes it.
 * Returns the updated account.
 */
export async function setEventWebhookKey(clubId, id, verificationKey) {
    const res = await apiClient.put(`/clubs/${clubId}/provider-accounts/${id}/event-webhook`, { verificationKey });
    return res.data.data;
}

/** The URL to paste into SendGrid's Event Webhook for this account. */
export function eventWebhookUrl(providerAccountId) {
    return `${import.meta.env.VITE_EMAIL_API_BASE_URL}/webhooks/sendgrid/${providerAccountId}`;
}

/** True once the account's event webhook verification key is set. */
export function hasEventWebhookKey(account) {
    try {
        return Boolean(JSON.parse(account.configJson ?? "{}")?.eventWebhookVerificationKey);
    } catch {
        return false;
    }
}

export async function deleteProviderAccount(clubId, id) {
    await apiClient.delete(`/clubs/${clubId}/provider-accounts/${id}`);
}

export async function getClubProductProviders(clubId, productId) {
    const res = await apiClient.get(`/clubs/${clubId}/products/${productId}/providers`);
    return res.data.data;
}

/** Modules that send through their own account: [{ moduleCode, channel, providerAccountId }]. */
export async function getModuleProviders(clubId, productId) {
    const res = await apiClient.get(`/clubs/${clubId}/products/${productId}/module-providers`);
    return res.data.data;
}

export async function assignModuleProvider(clubId, productId, moduleCode, channel, providerAccountId) {
    const res = await apiClient.put(`/clubs/${clubId}/products/${productId}/module-providers`, {
        moduleCode, channel, providerAccountId,
    });
    return res.data.data;
}

/** The module goes back to the product's provider for this channel. */
export async function clearModuleProvider(clubId, productId, moduleCode, channel) {
    const res = await apiClient.delete(`/clubs/${clubId}/products/${productId}/module-providers`, {
        params: { moduleCode, channel },
    });
    return res.data.data;
}

export async function assignClubProductProvider(clubId, productId, channel, providerAccountId) {
    const res = await apiClient.put(`/clubs/${clubId}/products/${productId}/providers`, {
        channel, providerAccountId,
    });
    return res.data.data;
}