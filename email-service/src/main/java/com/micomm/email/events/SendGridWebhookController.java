package com.micomm.email.events;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.micomm.common.dto.ApiResponse;
import com.micomm.email.events.DeliveryEventService.Result;
import com.micomm.email.events.DeliveryEventService.WebhookRejectedException;

/**
 * SendGrid Event Webhook. Each SendGrid account (MiComm provider account) has its own URL,
 * set in SendGrid under Settings > Mail Settings > Event Webhook with signing turned on:
 * {@code https://<domain>/api/v1/webhooks/sendgrid/{providerAccountId}}.
 *
 * Open to the internet (no MiComm login): a post is accepted only with a valid signature from
 * the account's key. 200: done. 503: some events could not be recorded yet; SendGrid posts the
 * batch again later (already recorded events are skipped).
 */
@RestController
@RequestMapping("/api/v1/webhooks/sendgrid")
public class SendGridWebhookController {

    private final DeliveryEventService service;

    public SendGridWebhookController(DeliveryEventService service) {
        this.service = service;
    }

    @PostMapping("/{providerAccountId}")
    public ResponseEntity<ApiResponse<Result>> events(
            @PathVariable UUID providerAccountId,
            @RequestHeader(value = SendGridSignature.SIGNATURE_HEADER, required = false) String signature,
            @RequestHeader(value = SendGridSignature.TIMESTAMP_HEADER, required = false) String timestamp,
            @RequestBody(required = false) byte[] body) {
        Result result = service.receiveSendGrid(providerAccountId, signature, timestamp,
                body != null ? body : new byte[0]);
        return ResponseEntity.status(result.retry() ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.OK)
                .body(ApiResponse.ok(result));
    }

    @ExceptionHandler(WebhookRejectedException.class)
    public ResponseEntity<ApiResponse<Void>> rejected(WebhookRejectedException ex) {
        return ResponseEntity.status(ex.status()).body(ApiResponse.error(ex.getMessage()));
    }
}
