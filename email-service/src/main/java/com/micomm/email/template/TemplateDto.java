package com.micomm.email.template;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * A template with its content per channel (layout "9"). global = club-wide: no product module,
 * usable from every product; otherwise moduleCode (and optionally templateKey) say where it belongs.
 */
public record TemplateDto(UUID id, String moduleCode, String templateKey, String name, String status,
        boolean global, List<TemplateContentDto> contents, OffsetDateTime createdAt, OffsetDateTime updatedAt) {

    public TemplateDto {
        contents = contents != null ? List.copyOf(contents) : List.of();
    }

    public Optional<TemplateContentDto> content(String channel) {
        return contents.stream().filter(c -> c.channel().equals(channel)).findFirst();
    }

    public boolean active() {
        return "ACTIVE".equals(status);
    }
}
