package com.micomm.tenantmgmt.embed;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.micomm.common.audit.AuditActions;
import com.micomm.common.audit.AuditEvent;
import com.micomm.common.security.ClientScopes;
import com.micomm.common.security.JwtTokenProvider;
import com.micomm.common.security.MicommActor;
import com.micomm.tenantmgmt.audit.ClubAuditLog;
import com.micomm.tenantmgmt.club.Club;
import com.micomm.tenantmgmt.club.ClubRepository;
import com.micomm.tenantmgmt.embed.EmbedCodeRepository.RedeemedCode;
import com.micomm.tenantmgmt.embed.EmbedDtos.CreateEmbedCodeRequest;
import com.micomm.tenantmgmt.embed.EmbedDtos.EmbedCodeResponse;
import com.micomm.tenantmgmt.embed.EmbedDtos.EmbedSession;
import com.micomm.tenantmgmt.oauth.OAuthClientDtos.ActiveClient;
import com.micomm.tenantmgmt.oauth.OAuthClientRepository;
import com.micomm.tenantmgmt.product.ClubProductRepository;
import com.micomm.tenantmgmt.product.Product;
import com.micomm.tenantmgmt.product.ProductRepository;
import com.micomm.tenantmgmt.provider.ProviderNotConfiguredException;
import com.micomm.tenantmgmt.provider.ProviderResolutionService;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;

/**
 * Embedded MiComm screens for partner applications (e.g. PBS showing MiComm's email send screen).
 *
 * 1. The partner's server, holding an OAuth access token with email:send, asks for a code
 *    ({@link #createCode}). The code is random, single-use and lives about a minute.
 * 2. The partner page opens {@code <portal>/embed/send-email?code=...} in an iframe.
 * 3. That page swaps the code for a session ({@link #startSession}): a short-lived access token
 *    limited to the application's club and to sending email and reading templates.
 *
 * The browser never holds the application's private key or its own access token, and the
 * embedded screen can only be framed by, and post results to, an allowed partner origin.
 */
@Service
public class EmbedService {

    public static final String SEND_EMAIL = "SEND_EMAIL";

    /** The most an embedded screen's token may do; further limited to the application's own scopes. */
    private static final List<String> EMBED_SCOPES = List.of(ClientScopes.EMAIL_SEND, ClientScopes.TEMPLATES_READ);

    private static final SecureRandom RANDOM = new SecureRandom();

    private final OAuthClientRepository clientRepository;
    private final EmbedCodeRepository codeRepository;
    private final ClubRepository clubRepository;
    private final ProductRepository productRepository;
    private final ClubProductRepository clubProductRepository;
    private final ProviderResolutionService providerResolutionService;
    private final JwtTokenProvider jwtTokenProvider;
    private final ClubAuditLog clubAuditLog;
    private final ObjectMapper objectMapper;
    private final Set<String> allowedOrigins;
    private final String portalUrl;
    private final Duration codeLifetime;
    private final Duration sessionLifetime;

    public EmbedService(OAuthClientRepository clientRepository, EmbedCodeRepository codeRepository,
            ClubRepository clubRepository, ProductRepository productRepository,
            ClubProductRepository clubProductRepository, ProviderResolutionService providerResolutionService,
            JwtTokenProvider jwtTokenProvider, ClubAuditLog clubAuditLog, ObjectMapper objectMapper,
            @Value("${micomm.embed.allowed-origins:}") List<String> allowedOrigins,
            @Value("${micomm.embed.portal-url:http://localhost:5173}") String portalUrl,
            @Value("${micomm.embed.code-lifetime:60s}") Duration codeLifetime,
            @Value("${micomm.embed.session-lifetime:30m}") Duration sessionLifetime) {
        this.clientRepository = clientRepository;
        this.codeRepository = codeRepository;
        this.clubRepository = clubRepository;
        this.productRepository = productRepository;
        this.clubProductRepository = clubProductRepository;
        this.providerResolutionService = providerResolutionService;
        this.jwtTokenProvider = jwtTokenProvider;
        this.clubAuditLog = clubAuditLog;
        this.objectMapper = objectMapper;
        this.allowedOrigins = allowedOrigins.stream().map(EmbedService::normaliseOrigin)
                .filter(o -> !o.isEmpty()).collect(Collectors.toUnmodifiableSet());
        this.portalUrl = portalUrl.replaceAll("/+$", "");
        this.codeLifetime = codeLifetime;
        this.sessionLifetime = sessionLifetime;
    }

    /** Step 1: the partner's server, authenticated by {@code bearerToken}, asks for a code. */
    public EmbedCodeResponse createCode(String bearerToken, CreateEmbedCodeRequest request) {
        ActiveClient client = applicationOf(bearerToken);
        String origin = normaliseOrigin(request.parentOrigin());
        if (!allowedOrigins.contains(origin)) {
            throw new AccessDeniedException("parentOrigin " + origin + " may not embed MiComm screens;"
                    + " ask MiComm to add it to the allowed origins");
        }
        if (clubProductRepository.findByClubId(client.clubId()).stream()
                .noneMatch(cp -> cp.getProductId().equals(request.productId()) && "ACTIVE".equals(cp.getStatus()))) {
            throw new IllegalArgumentException("Product " + request.productId() + " is not active for this club");
        }

        String code = newCode();
        codeRepository.insert(sha256(code), client.id(), client.clubId(), request.productId(), SEND_EMAIL, origin,
                blankToNull(request.userRef()), blankToNull(request.userName()),
                OffsetDateTime.now().plus(codeLifetime));
        return new EmbedCodeResponse(code, portalUrl + "/embed/send-email?code=" + code, codeLifetime.toSeconds());
    }

    /** Step 3: the embedded page swaps its code for a session. */
    public EmbedSession startSession(String code) {
        RedeemedCode redeemed = codeRepository.redeem(sha256(code.trim()))
                .orElseThrow(() -> new EmbedCodeInvalidException(
                        "This link has expired or was already used; open the screen again from your application"));
        // The application may have been revoked since it asked for the code.
        ActiveClient client = clientRepository.findActiveById(redeemed.oauthClientId())
                .filter(c -> c.clubId().equals(redeemed.clubId()))
                .orElseThrow(() -> new EmbedCodeInvalidException("The application is no longer allowed to use MiComm"));

        List<String> scopes = EMBED_SCOPES.stream().filter(client.scopes()::contains).toList();
        // Audit logs name the application, and the partner's user when it said who that is.
        String actorName = redeemed.userName() == null ? client.name()
                : truncate(client.name() + " (" + redeemed.userName() + ")", 100);
        String token = jwtTokenProvider.generateClientToken(client.id(), client.clientId(), actorName,
                client.clubId(), scopes, sessionLifetime);

        Club club = clubRepository.findById(redeemed.clubId()).orElseThrow();
        Product product = productRepository.findById(redeemed.productId()).orElseThrow();
        clubAuditLog.record(AuditEvent.of(client.clubId(), redeemed.productId(), AuditActions.EMBED_SESSION_STARTED,
                "OAUTH_CLIENT", client.id()).with("screen", redeemed.screen())
                .with("parentOrigin", redeemed.parentOrigin()).with("userRef", redeemed.userRef())
                .by(MicommActor.apiClient(client.id(), actorName, client.clientId())));

        return new EmbedSession(token, sessionLifetime.toSeconds(), redeemed.screen(), club.getId(), club.getName(),
                product.getId(), product.getName(), defaultFromEmail(club.getId(), product.getId()),
                redeemed.parentOrigin(), redeemed.userName());
    }

    /** The active OAuth application behind an access token that may send email. */
    private ActiveClient applicationOf(String bearerToken) {
        if (bearerToken == null || bearerToken.isBlank()) {
            throw new EmbedAuthException("Send the application's access token as 'Authorization: Bearer <token>'");
        }
        Claims claims;
        try {
            claims = jwtTokenProvider.parseClaims(bearerToken);
        } catch (JwtException | IllegalArgumentException ex) {
            throw new EmbedAuthException("The access token is invalid or expired");
        }
        if (!jwtTokenProvider.isClientToken(claims)) {
            throw new EmbedAuthException("Use the application's OAuth access token, not a user's");
        }
        if (!jwtTokenProvider.getScopes(claims).contains(ClientScopes.EMAIL_SEND)) {
            throw new AccessDeniedException("The access token lacks the '" + ClientScopes.EMAIL_SEND + "' scope");
        }
        ActiveClient client = clientRepository.findActive(jwtTokenProvider.getClientId(claims))
                .orElseThrow(() -> new EmbedAuthException("The application is revoked or expired"));
        if (!client.clubId().equals(jwtTokenProvider.getClubId(claims))) {
            throw new EmbedAuthException("The access token does not belong to this application");
        }
        return client;
    }

    /** The from address set on the product's email provider account, if any (pre-fills the form). */
    private String defaultFromEmail(UUID clubId, UUID productId) {
        try {
            String config = providerResolutionService.resolve(clubId, productId, "EMAIL").configJson();
            if (config == null || config.isBlank()) {
                return null;
            }
            String value = objectMapper.readTree(config).path("fromEmail").asText(null);
            return value == null || value.isBlank() ? null : value;
        } catch (ProviderNotConfiguredException | com.fasterxml.jackson.core.JsonProcessingException ex) {
            return null;
        }
    }

    /** "https://Example.com/" -> "https://example.com" (an origin has no path or trailing slash). */
    static String normaliseOrigin(String origin) {
        return origin == null ? "" : origin.trim().replaceAll("/+$", "").toLowerCase(Locale.ROOT);
    }

    private static String newCode() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }

    /** No or unusable application token (401). */
    public static class EmbedAuthException extends RuntimeException {
        public EmbedAuthException(String message) {
            super(message);
        }
    }

    /** Unknown, expired or used code (401: the embedded page asks the user to reopen it). */
    public static class EmbedCodeInvalidException extends RuntimeException {
        public EmbedCodeInvalidException(String message) {
            super(message);
        }
    }
}
