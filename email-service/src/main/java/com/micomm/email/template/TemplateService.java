package com.micomm.email.template;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Service;

import com.micomm.common.audit.AuditActions;
import com.micomm.common.audit.AuditEvent;
import com.micomm.common.security.ClubAccessGuard;
import com.micomm.email.audit.EmailAuditLog;
import com.micomm.email.client.TenantManagementClient;
import com.micomm.email.client.dto.TenantDatabaseDto;
import com.micomm.email.template.TemplateRequests.ContentRequest;
import com.micomm.email.template.TemplateRequests.CreateTemplateRequest;
import com.micomm.email.template.TemplateRequests.UpdateTemplateRequest;
import com.micomm.email.tenant.TenantModules;

/**
 * Templates with content per channel (EMAIL, SMS, WHATSAPP), for clubs on layout "9". One
 * template, e.g. MEMBERSHIP / WELCOME, holds its email (subject + HTML) and its SMS text side by
 * side; a send picks each channel's content. Module templates follow the module rules of the email
 * templates (a module screen sees only its module; without a module, all enabled modules); global
 * templates belong to the club, not a product, and are visible from every product.
 */
@Service
public class TemplateService {

    static final int SMS_MAX_LENGTH = 1600;

    private final TemplateRepository repository;
    private final TenantManagementClient tenantManagementClient;
    private final ClubAccessGuard clubAccessGuard;
    private final EmailAuditLog auditLog;

    public TemplateService(TemplateRepository repository, TenantManagementClient tenantManagementClient,
            ClubAccessGuard clubAccessGuard, EmailAuditLog auditLog) {
        this.repository = repository;
        this.tenantManagementClient = tenantManagementClient;
        this.clubAccessGuard = clubAccessGuard;
        this.auditLog = auditLog;
    }

    /**
     * {@code global}: null lists module and global templates, true only global ones, false only
     * module ones. {@code channel} keeps the templates that have content on it.
     */
    public List<TemplateDto> list(UUID clubId, UUID productId, String module, Boolean global, String channel) {
        String moduleCode = TenantModules.normalize(module);
        TenantDatabaseDto tenant = resolveTenant(clubId, productId, moduleCode);
        return repository.findAll(tenant, scope(tenant, productId, moduleCode, global), normalizeChannel(channel));
    }

    public TemplateDto get(UUID clubId, UUID productId, String module, UUID templateId) {
        String moduleCode = TenantModules.normalize(module);
        TenantDatabaseDto tenant = resolveTenant(clubId, productId, moduleCode);
        return find(tenant, scope(tenant, productId, moduleCode, null), templateId);
    }

    public TemplateDto create(CreateTemplateRequest request) {
        String moduleCode = TenantModules.normalize(request.moduleCode());
        TenantDatabaseDto tenant = resolveTenant(request.clubId(), request.productId(), moduleCode);
        List<TemplateRepository.Content> contents = contents(request.contents());
        UUID id;
        if (request.isGlobal()) {
            if (moduleCode != null || request.templateKey() != null) {
                throw new IllegalArgumentException("A global template belongs to no module: leave out 'moduleCode'"
                        + " and 'templateKey'");
            }
            id = repository.create(tenant, null, null, null, request.name(), contents);
        } else {
            if (moduleCode == null) {
                throw new IllegalArgumentException("'moduleCode' is required, or set 'global' to true for a"
                        + " club-wide template");
            }
            TenantModules.requireEnabled(tenant, moduleCode);
            id = repository.create(tenant, request.productId(), moduleCode, request.templateKey(), request.name(),
                    contents);
        }
        record(request.clubId(), request.productId(), request.isGlobal(),
                request.isGlobal() ? AuditActions.GLOBAL_TEMPLATE_CREATED : AuditActions.TEMPLATE_CREATED, id,
                request.name(), moduleCode, request.templateKey(), contents);
        return find(tenant, scope(tenant, request.productId(), moduleCode, null), id);
    }

    public TemplateDto update(UUID clubId, UUID productId, String module, UUID templateId,
            UpdateTemplateRequest request) {
        String moduleCode = TenantModules.normalize(module);
        TenantDatabaseDto tenant = resolveTenant(clubId, productId, moduleCode);
        TemplateRepository.Scope scope = scope(tenant, productId, moduleCode, null);
        TemplateDto existing = find(tenant, scope, templateId);
        List<TemplateRepository.Content> contents = contents(request.contents());
        if (!repository.update(tenant, scope, templateId, request.name(), contents)) {
            throw new TemplateNotFoundException(templateId);
        }
        record(clubId, productId, existing.global(),
                existing.global() ? AuditActions.GLOBAL_TEMPLATE_UPDATED : AuditActions.TEMPLATE_UPDATED, templateId,
                request.name(), existing.moduleCode(), existing.templateKey(), contents);
        return find(tenant, scope, templateId);
    }

    public void delete(UUID clubId, UUID productId, String module, UUID templateId) {
        String moduleCode = TenantModules.normalize(module);
        TenantDatabaseDto tenant = resolveTenant(clubId, productId, moduleCode);
        TemplateRepository.Scope scope = scope(tenant, productId, moduleCode, null);
        TemplateDto existing = find(tenant, scope, templateId);
        if (!repository.delete(tenant, scope, templateId)) {
            throw new TemplateNotFoundException(templateId);
        }
        record(clubId, productId, existing.global(),
                existing.global() ? AuditActions.GLOBAL_TEMPLATE_DELETED : AuditActions.TEMPLATE_DELETED, templateId,
                existing.name(), existing.moduleCode(), existing.templateKey(), List.of());
    }

    /**
     * The active template a send refers to, by id (a module template of a visible module, or a
     * global one) or by module + template key. The caller has authorized the club and resolved a
     * layout "9" tenant.
     */
    public TemplateDto findForSend(TenantDatabaseDto tenant, UUID productId, String moduleCode, UUID templateId,
            String templateKey) {
        TemplateDto template;
        if (templateId != null) {
            template = find(tenant, scope(tenant, productId, moduleCode, null), templateId);
        } else {
            TenantModules.requireEnabled(tenant, moduleCode);
            template = repository.findByKey(tenant, productId, moduleCode, templateKey)
                    .orElseThrow(() -> new TemplateNotFoundException(moduleCode + "/" + templateKey));
        }
        if (!template.active()) {
            throw new IllegalArgumentException("Template " + template.id() + " is inactive");
        }
        return template;
    }

    /** Validates and normalises the contents: one per channel, the channel's own rules. */
    static List<TemplateRepository.Content> contents(List<ContentRequest> requested) {
        List<TemplateRepository.Content> contents = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (ContentRequest c : requested) {
            String channel = c.channel().toUpperCase(Locale.ROOT);
            if (!seen.add(channel)) {
                throw new IllegalArgumentException("Give each channel's content once; " + channel + " is repeated");
            }
            boolean hasSubject = c.subject() != null && !c.subject().isBlank();
            if ("EMAIL".equals(channel) && !hasSubject) {
                throw new IllegalArgumentException("EMAIL content needs a 'subject'");
            }
            if (!"EMAIL".equals(channel) && hasSubject) {
                throw new IllegalArgumentException(channel + " content has no subject; put the whole message in 'body'");
            }
            if ("SMS".equals(channel) && c.body().length() > SMS_MAX_LENGTH) {
                throw new IllegalArgumentException("SMS content is " + c.body().length() + " characters; the limit is "
                        + SMS_MAX_LENGTH + " (10 segments)");
            }
            contents.add(new TemplateRepository.Content(channel, hasSubject ? c.subject() : null, c.body()));
        }
        return contents;
    }

    private TemplateDto find(TenantDatabaseDto tenant, TemplateRepository.Scope scope, UUID templateId) {
        return repository.findById(tenant, scope, templateId)
                .orElseThrow(() -> new TemplateNotFoundException(templateId));
    }

    /** Module templates of the visible modules and/or global ones, per {@code global} (null = both). */
    private static TemplateRepository.Scope scope(TenantDatabaseDto tenant, UUID productId, String moduleCode,
            Boolean global) {
        List<String> modules = Boolean.TRUE.equals(global) ? List.of() : TenantModules.visible(tenant, moduleCode);
        return new TemplateRepository.Scope(productId, modules, !Boolean.FALSE.equals(global));
    }

    private static String normalizeChannel(String channel) {
        if (channel == null || channel.isBlank()) {
            return null;
        }
        String c = channel.toUpperCase(Locale.ROOT);
        if (!List.of("EMAIL", "SMS", "WHATSAPP").contains(c)) {
            throw new IllegalArgumentException("'channel' must be EMAIL, SMS or WHATSAPP");
        }
        return c;
    }

    /** Global templates belong to no product: logged club-wide, located through the request's product. */
    private void record(UUID clubId, UUID productId, boolean global, String action, UUID templateId, String name,
            String moduleCode, String templateKey, List<TemplateRepository.Content> contents) {
        auditLog.record(productId, AuditEvent.of(clubId, global ? null : productId, action,
                global ? "GLOBAL_TEMPLATE" : "TEMPLATE", templateId)
                .with("name", name).with("module", moduleCode).with("templateKey", templateKey)
                .with("channels", contents.isEmpty() ? null
                        : contents.stream().map(TemplateRepository.Content::channel).toList()));
    }

    /** Authorizes the club, then resolves its schema, which must be on layout "9". */
    private TenantDatabaseDto resolveTenant(UUID clubId, UUID productId, String moduleCode) {
        clubAccessGuard.requireClubAccess(clubId);
        TenantDatabaseDto tenant = tenantManagementClient.resolveTenantDatabase(clubId, productId, moduleCode);
        if (!tenant.templateContents()) {
            throw new IllegalArgumentException("Templates with SMS and WhatsApp content need a club created with"
                    + " schema layout 9 or later (this club is on layout " + tenant.schemaVersion() + ");"
                    + " use /api/v1/emails/templates for email templates");
        }
        return tenant;
    }
}
