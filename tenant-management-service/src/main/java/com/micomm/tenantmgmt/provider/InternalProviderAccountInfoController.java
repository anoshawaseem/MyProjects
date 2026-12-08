package com.micomm.tenantmgmt.provider;

import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.micomm.common.dto.ApiResponse;

/**
 * Internal-only (X-Internal-Api-Key): a provider account without its secret, for email-service
 * to check provider webhooks (whose account it is, and its event webhook verification key).
 * data is null when there is no such account.
 */
@RestController
@RequestMapping("/internal/provider-accounts")
public class InternalProviderAccountInfoController {

    private final ProviderAccountService providerAccountService;

    @Value("${micomm.internal.api-key}")
    private String internalApiKey;

    public InternalProviderAccountInfoController(ProviderAccountService providerAccountService) {
        this.providerAccountService = providerAccountService;
    }

    @GetMapping("/{id}")
    public ApiResponse<ProviderAccountInfoDto> get(
            @RequestHeader("X-Internal-Api-Key") String apiKey,
            @PathVariable UUID id) {
        if (!internalApiKey.equals(apiKey)) {
            throw new AccessDeniedException("Invalid internal API key");
        }
        return ApiResponse.ok(providerAccountService.info(id).orElse(null));
    }
}
