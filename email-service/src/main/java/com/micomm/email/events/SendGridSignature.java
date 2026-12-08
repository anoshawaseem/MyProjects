package com.micomm.email.events;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

/**
 * SendGrid's Signed Event Webhook: each post carries an ECDSA (P-256, SHA-256) signature over
 * the timestamp header followed by the raw body, checked with the verification key SendGrid
 * shows in Settings > Mail Settings > Event Webhook (base64 DER public key).
 */
public final class SendGridSignature {

    public static final String SIGNATURE_HEADER = "X-Twilio-Email-Event-Webhook-Signature";
    public static final String TIMESTAMP_HEADER = "X-Twilio-Email-Event-Webhook-Timestamp";

    private SendGridSignature() {
    }

    /** The verification key, or an exception explaining why it is not one. */
    public static PublicKey parseKey(String verificationKey) {
        if (verificationKey == null || verificationKey.isBlank()) {
            throw new IllegalArgumentException("The verification key is empty");
        }
        String base64 = verificationKey
                .replace("-----BEGIN PUBLIC KEY-----", "")
                .replace("-----END PUBLIC KEY-----", "")
                .replaceAll("\\s", "");
        try {
            return KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(base64)));
        } catch (IllegalArgumentException | GeneralSecurityException ex) {
            throw new IllegalArgumentException("This is not a SendGrid verification key (expected the base64 public key"
                    + " from Settings > Mail Settings > Event Webhook)");
        }
    }

    /** True if signature (base64 DER) is the key's signature over timestamp + body. */
    public static boolean verify(PublicKey key, String signature, String timestamp, byte[] body) {
        if (signature == null || signature.isBlank() || timestamp == null || timestamp.isBlank()) {
            return false;
        }
        try {
            Signature ecdsa = Signature.getInstance("SHA256withECDSA");
            ecdsa.initVerify(key);
            ecdsa.update(timestamp.getBytes(StandardCharsets.UTF_8));
            ecdsa.update(body);
            return ecdsa.verify(Base64.getDecoder().decode(signature.trim()));
        } catch (IllegalArgumentException | GeneralSecurityException ex) {
            return false;
        }
    }
}
