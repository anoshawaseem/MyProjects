package com.micomm.tenantmgmt.embed;

import java.util.UUID;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** Request / response shapes for embedded MiComm screens. */
public final class EmbedDtos {

    private EmbedDtos() {
    }

    /**
     * Sent by the partner application's SERVER, with its OAuth access token.
     *
     * @param productId    the club's product the screen sends for
     * @param parentOrigin the partner page that frames the screen, e.g. https://premiumbookconf.miclub.com.au;
     *                     must be on MiComm's allowed list (micomm.embed.allowed-origins)
     * @param userRef      optional: the partner's id of the signed-in user, for MiComm's audit log
     * @param userName     optional: their display name, for the audit log
     */
    public record CreateEmbedCodeRequest(
            @NotNull UUID productId,
            @NotBlank @Size(max = 255) String parentOrigin,
            @Size(max = 255) String userRef,
            @Size(max = 255) String userName) {
    }

    /** code: single-use, valid for expiresIn seconds. embedUrl: open it in the iframe as is. */
    public record EmbedCodeResponse(String code, String embedUrl, long expiresIn) {
    }

    /** Sent by the embedded page in the browser. */
    public record StartSessionRequest(@NotBlank @Size(max = 200) String code) {
    }

    /**
     * What the embedded page needs: a short-lived token for the email API (limited to the club
     * and to sending / reading templates), what it is for, and where to post results.
     */
    public record EmbedSession(String accessToken, long expiresIn, String screen, UUID clubId, String clubName,
            UUID productId, String productName, String defaultFromEmail, String parentOrigin, String userName) {
    }
}
