package com.micomm.email.template;

import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Request bodies of the channel-aware templates API (/api/v1/templates). */
public final class TemplateRequests {

    private TemplateRequests() {
    }

    /**
     * One channel's content. EMAIL: subject + HTML body. SMS: text (at most 1600 characters, ten
     * segments). WHATSAPP: text. No subject on channels other than EMAIL.
     */
    public record ContentRequest(
            @NotNull @Pattern(regexp = "^(?i)(EMAIL|SMS|WHATSAPP)$", message = "must be EMAIL, SMS or WHATSAPP")
            String channel,
            @Size(max = 500) String subject,
            @NotBlank @Size(max = 100_000) String body) {
    }

    /**
     * A new template. A module template gives moduleCode (and, for a module template type such as
     * WELCOME, templateKey); a club-wide template sets global = true and gives neither. productId
     * locates the club's schema and, for module templates, is the product the template belongs to.
     */
    public record CreateTemplateRequest(
            @NotNull UUID clubId,
            @NotNull UUID productId,
            @Size(max = 50) String moduleCode,
            @Size(max = 100) @Pattern(regexp = "^[A-Z][A-Z0-9_]*$") String templateKey,
            Boolean global,
            @NotBlank @Size(max = 255) String name,
            @NotEmpty @Size(max = 3) List<@NotNull @Valid ContentRequest> contents) {

        public boolean isGlobal() {
            return Boolean.TRUE.equals(global);
        }
    }

    /** Replaces the template's name and its contents: channels not listed are removed. */
    public record UpdateTemplateRequest(
            @NotBlank @Size(max = 255) String name,
            @NotEmpty @Size(max = 3) List<@NotNull @Valid ContentRequest> contents) {
    }
}
