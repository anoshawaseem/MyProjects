package com.micomm.email.template;

import static com.micomm.email.tenant.TenantTables.table;

import com.micomm.email.client.dto.TenantDatabaseDto;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Email templates in either tenant layout:
 * <ul>
 * <li>legacy ("1"): email_templates, shared by all of the club's products
 * (unchanged behaviour)</li>
 * <li>notifications ("2"): notification_templates rows with channel = 'EMAIL',
 * scoped to the product</li>
 * <li>"3" to "8": notification_templates rows with channel = 'EMAIL', scoped to
 * product_id (plus club_id in "3") and to the given product modules</li>
 * <li>"9": templates with EMAIL content in the normalised tables ({@link TemplateRepository});
 * deleting an email template removes its EMAIL content, and the template with its last channel</li>
 * </ul>
 * For layouts "3" and "4", {@code modules} is the set of modules the caller may see;
 * an empty set matches nothing. It is ignored for the older layouts.
 */
@Component
public class EmailTemplateRepository {

    private static final String EMAIL = "EMAIL";

    private final JdbcTemplate jdbcTemplate;
    private final TemplateRepository templates;

    private static final RowMapper<EmailTemplateDto> ROW_MAPPER = (rs, rowNum) -> new EmailTemplateDto(
            UUID.fromString(rs.getString("id")),
            rs.getString("module_code"),
            rs.getString("template_key"),
            rs.getString("name"),
            rs.getString("subject"),
            rs.getString("body"),
            rs.getObject("created_at", Timestamp.class) != null
                    ? rs.getObject("created_at", Timestamp.class).toInstant().atOffset(java.time.ZoneOffset.UTC)
                    : null,
            rs.getObject("updated_at", Timestamp.class) != null
                    ? rs.getObject("updated_at", Timestamp.class).toInstant().atOffset(java.time.ZoneOffset.UTC)
                    : null
    );

    private static final String COLUMNS = "id, name, subject, body, created_at, updated_at";
    private static final String MODULE_COLUMNS = ", module_code, template_key";
    private static final String NO_MODULE_COLUMNS = ", NULL AS module_code, NULL AS template_key";

    public EmailTemplateRepository(JdbcTemplate platformJdbcTemplate, TemplateRepository templates) {
        this.jdbcTemplate = platformJdbcTemplate;
        this.templates = templates;
    }

    /** A layout "9" template as an email template: its EMAIL content, if it has one. */
    static Optional<EmailTemplateDto> asEmail(TemplateDto template) {
        return template.content(EMAIL).map(c -> new EmailTemplateDto(template.id(), template.moduleCode(),
                template.templateKey(), template.name(), c.subject(), c.body(), template.createdAt(),
                c.updatedAt() != null && template.updatedAt() != null && c.updatedAt().isAfter(template.updatedAt())
                        ? c.updatedAt() : template.updatedAt()));
    }

    /** Table, selected columns and the row filter (and its arguments) every statement applies. */
    private record Scope(String table, String columns, String filter, List<Object> args) {
        Object[] argsWith(Object... leading) {
            List<Object> all = new ArrayList<>(List.of(leading));
            all.addAll(args);
            return all.toArray();
        }
    }

    private static Scope scope(TenantDatabaseDto tenant, UUID clubId, UUID productId, List<String> modules) {
        if (tenant.supportsModules()) {
            List<Object> args = new ArrayList<>();
            if (tenant.hasClubIdColumn()) {
                args.add(clubId);
            }
            args.add(productId);
            args.addAll(modules);
            // An empty module set must match nothing; "IN ()" is not valid SQL.
            String moduleFilter = modules.isEmpty() ? " AND false"
                    : " AND module_code IN (" + String.join(", ", Collections.nCopies(modules.size(), "?")) + ")";
            return new Scope(table(tenant.schemaName(), "notification_templates"), COLUMNS + MODULE_COLUMNS,
                    (tenant.hasClubIdColumn() ? " AND club_id = ?" : "") + " AND product_id = ?" + moduleFilter
                            + " AND channel = 'EMAIL'", args);
        }
        if (tenant.usesNotificationsLayout()) {
            return new Scope(table(tenant.schemaName(), "notification_templates"), COLUMNS + NO_MODULE_COLUMNS,
                    " AND channel = 'EMAIL' AND product_id = ?", List.of(productId));
        }
        return new Scope(table(tenant.schemaName(), "email_templates"), COLUMNS + NO_MODULE_COLUMNS, "", List.of());
    }

    public List<EmailTemplateDto> findAll(TenantDatabaseDto tenant, UUID clubId, UUID productId,
            List<String> modules) {
        if (tenant.templateContents()) {
            return templates.findAll(tenant, TemplateRepository.Scope.modules(productId, modules), EMAIL).stream()
                    .flatMap(t -> asEmail(t).stream()).toList();
        }
        Scope s = scope(tenant, clubId, productId, modules);
        return jdbcTemplate.query(
                "SELECT " + s.columns() + " FROM " + s.table() + " WHERE true" + s.filter()
                        + " ORDER BY created_at DESC",
                ROW_MAPPER, s.argsWith()
        );
    }

    public Optional<EmailTemplateDto> findById(TenantDatabaseDto tenant, UUID clubId, UUID productId,
            List<String> modules, UUID id) {
        if (tenant.templateContents()) {
            return templates.findById(tenant, TemplateRepository.Scope.modules(productId, modules), id)
                    .flatMap(EmailTemplateRepository::asEmail);
        }
        Scope s = scope(tenant, clubId, productId, modules);
        List<EmailTemplateDto> results = jdbcTemplate.query(
                "SELECT " + s.columns() + " FROM " + s.table() + " WHERE id = ?" + s.filter(),
                ROW_MAPPER, s.argsWith(id)
        );
        return results.stream().findFirst();
    }

    /** Layouts "3" and "4" only: the club's template for a module template type (e.g. MEMBERSHIP / WELCOME). */
    public Optional<EmailTemplateDto> findByKey(TenantDatabaseDto tenant, UUID clubId, UUID productId,
            String moduleCode, String templateKey) {
        if (tenant.templateContents()) {
            return templates.findByKey(tenant, productId, moduleCode, templateKey)
                    .flatMap(EmailTemplateRepository::asEmail);
        }
        Scope s = scope(tenant, clubId, productId, List.of(moduleCode));
        List<EmailTemplateDto> results = jdbcTemplate.query(
                "SELECT " + s.columns() + " FROM " + s.table() + " WHERE template_key = ?" + s.filter()
                        + " AND status = 'ACTIVE'",
                ROW_MAPPER, s.argsWith(templateKey)
        );
        return results.stream().findFirst();
    }

    /** moduleCode / templateKey are stored for layouts "3" and "4" only (the caller enforces that). */
    public UUID create(TenantDatabaseDto tenant, UUID clubId, UUID productId, String moduleCode,
            String templateKey, String name, String subject, String body) {
        if (tenant.templateContents()) {
            return templates.create(tenant, productId, moduleCode, templateKey, name,
                    List.of(new TemplateRepository.Content(EMAIL, subject, body)));
        }
        UUID id = UUID.randomUUID();
        if (tenant.hasClubIdColumn()) {
            jdbcTemplate.update(
                    "INSERT INTO " + table(tenant.schemaName(), "notification_templates")
                            + " (id, club_id, product_id, module_code, template_key, channel, name, subject, body,"
                            + " created_at, updated_at) VALUES (?, ?, ?, ?, ?, 'EMAIL', ?, ?, ?, now(), now())",
                    id, clubId, productId, moduleCode, templateKey, name, subject, body
            );
        } else if (tenant.supportsModules()) {
            jdbcTemplate.update(
                    "INSERT INTO " + table(tenant.schemaName(), "notification_templates")
                            + " (id, product_id, module_code, template_key, channel, name, subject, body,"
                            + " created_at, updated_at) VALUES (?, ?, ?, ?, 'EMAIL', ?, ?, ?, now(), now())",
                    id, productId, moduleCode, templateKey, name, subject, body
            );
        } else if (tenant.usesNotificationsLayout()) {
            jdbcTemplate.update(
                    "INSERT INTO " + table(tenant.schemaName(), "notification_templates")
                            + " (id, product_id, channel, name, subject, body, created_at, updated_at)"
                            + " VALUES (?, ?, 'EMAIL', ?, ?, ?, now(), now())",
                    id, productId, name, subject, body
            );
        } else {
            jdbcTemplate.update(
                    "INSERT INTO " + table(tenant.schemaName(), "email_templates")
                            + " (id, name, subject, body, created_at, updated_at) VALUES (?, ?, ?, ?, now(), now())",
                    id, name, subject, body
            );
        }
        return id;
    }

    public boolean update(TenantDatabaseDto tenant, UUID clubId, UUID productId, List<String> modules, UUID id,
            String name, String subject, String body) {
        if (tenant.templateContents()) {
            // Only a template that is an email template (has EMAIL content) can be updated through here.
            TemplateRepository.Scope scope = TemplateRepository.Scope.modules(productId, modules);
            return templates.findById(tenant, scope, id).flatMap(EmailTemplateRepository::asEmail).isPresent()
                    && templates.putContent(tenant, scope, id, name,
                            new TemplateRepository.Content(EMAIL, subject, body));
        }
        Scope s = scope(tenant, clubId, productId, modules);
        int rows = jdbcTemplate.update(
                "UPDATE " + s.table() + " SET name = ?, subject = ?, body = ?, updated_at = now() WHERE id = ?"
                        + s.filter(),
                s.argsWith(name, subject, body, id)
        );
        return rows > 0;
    }

    /** Layout "9": removes the template's EMAIL content (and the template, if that was its only channel). */
    public boolean delete(TenantDatabaseDto tenant, UUID clubId, UUID productId, List<String> modules, UUID id) {
        if (tenant.templateContents()) {
            return templates.deleteContent(tenant, TemplateRepository.Scope.modules(productId, modules), id, EMAIL);
        }
        Scope s = scope(tenant, clubId, productId, modules);
        int rows = jdbcTemplate.update("DELETE FROM " + s.table() + " WHERE id = ?" + s.filter(), s.argsWith(id));
        return rows > 0;
    }
}
