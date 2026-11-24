package com.micomm.email.template;

import java.util.List;
import java.util.UUID;

import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.micomm.common.dto.ApiResponse;
import com.micomm.email.template.TemplateRequests.CreateTemplateRequest;
import com.micomm.email.template.TemplateRequests.UpdateTemplateRequest;

import jakarta.validation.Valid;

/**
 * Templates with content per channel (EMAIL, SMS, WHATSAPP), for clubs on schema layout "9".
 * {@code module} limits a call to that product module's templates (plus the club's global ones);
 * {@code global} (list only) picks global templates only (true) or module ones only (false);
 * {@code channel} (list only) keeps templates with content on that channel.
 */
@RestController
@RequestMapping("/api/v1/templates")
public class TemplateController {

    private final TemplateService service;

    public TemplateController(TemplateService service) {
        this.service = service;
    }

    @GetMapping
    public ApiResponse<List<TemplateDto>> list(
            @RequestParam UUID clubId,
            @RequestParam UUID productId,
            @RequestParam(required = false) String module,
            @RequestParam(required = false) Boolean global,
            @RequestParam(required = false) String channel) {
        return ApiResponse.ok(service.list(clubId, productId, module, global, channel));
    }

    @GetMapping("/{templateId}")
    public ApiResponse<TemplateDto> get(
            @RequestParam UUID clubId,
            @RequestParam UUID productId,
            @RequestParam(required = false) String module,
            @PathVariable UUID templateId) {
        return ApiResponse.ok(service.get(clubId, productId, module, templateId));
    }

    @PostMapping
    public ApiResponse<TemplateDto> create(@Valid @RequestBody CreateTemplateRequest request) {
        return ApiResponse.ok(service.create(request));
    }

    @PutMapping("/{templateId}")
    public ApiResponse<TemplateDto> update(
            @RequestParam UUID clubId,
            @RequestParam UUID productId,
            @RequestParam(required = false) String module,
            @PathVariable UUID templateId,
            @Valid @RequestBody UpdateTemplateRequest request) {
        return ApiResponse.ok(service.update(clubId, productId, module, templateId, request));
    }

    @DeleteMapping("/{templateId}")
    public ApiResponse<Void> delete(
            @RequestParam UUID clubId,
            @RequestParam UUID productId,
            @RequestParam(required = false) String module,
            @PathVariable UUID templateId) {
        service.delete(clubId, productId, module, templateId);
        return ApiResponse.ok(null);
    }
}
