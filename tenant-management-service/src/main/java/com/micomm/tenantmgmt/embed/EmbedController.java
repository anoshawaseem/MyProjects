package com.micomm.tenantmgmt.embed;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import com.micomm.common.dto.ApiResponse;
import com.micomm.tenantmgmt.embed.EmbedDtos.CreateEmbedCodeRequest;
import com.micomm.tenantmgmt.embed.EmbedDtos.EmbedCodeResponse;
import com.micomm.tenantmgmt.embed.EmbedDtos.EmbedSession;
import com.micomm.tenantmgmt.embed.EmbedDtos.StartSessionRequest;
import com.micomm.tenantmgmt.embed.EmbedService.EmbedAuthException;
import com.micomm.tenantmgmt.embed.EmbedService.EmbedCodeInvalidException;

import jakarta.validation.Valid;

/**
 * Embedded MiComm screens (see {@link EmbedService}).
 *
 * POST /oauth/embed-codes  partner application's server, with its OAuth access token
 * POST /embed/session      the embedded page in the browser, with the single-use code
 *
 * Both are open in SecurityConfig: the first checks the application's token itself (this
 * service's filter only accepts users' tokens), the second is authenticated by the code.
 */
@RestController
public class EmbedController {

    private final EmbedService embedService;

    public EmbedController(EmbedService embedService) {
        this.embedService = embedService;
    }

    @PostMapping("/oauth/embed-codes")
    public ResponseEntity<ApiResponse<EmbedCodeResponse>> createCode(
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @Valid @RequestBody CreateEmbedCodeRequest request) {
        String token = authorization != null && authorization.startsWith("Bearer ")
                ? authorization.substring(7).trim() : null;
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(ApiResponse.ok(embedService.createCode(token, request)));
    }

    @PostMapping("/embed/session")
    public ResponseEntity<ApiResponse<EmbedSession>> startSession(@Valid @RequestBody StartSessionRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.ok(embedService.startSession(request.code())));
    }

    @ExceptionHandler({ EmbedAuthException.class, EmbedCodeInvalidException.class })
    public ResponseEntity<ApiResponse<Void>> unauthorized(RuntimeException ex) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).cacheControl(CacheControl.noStore())
                .body(ApiResponse.error(ex.getMessage()));
    }
}
