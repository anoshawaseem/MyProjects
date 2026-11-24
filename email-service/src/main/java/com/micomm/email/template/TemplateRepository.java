package com.micomm.email.template;

import static com.micomm.email.tenant.TenantTables.table;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.micomm.email.client.dto.TenantDatabaseDto;

/**
 * Templates of layout "9" schemas, which store them normalised:
 *
 * <pre>
 * notification_templates          one row per template: product + module (both NULL for a
 *   │                             club-wide template), key, name, status
 *   └─ notification_template_contents   one row per channel: subject (EMAIL only), body, ...
 * </pre>
 *
 * Every read and write is limited to a {@link Scope}: the module templates of the product's
 * visible modules and/or the club-wide ones. Writes that touch both tables run in one transaction.
 * Only call this for tenants where {@link TenantDatabaseDto#templateContents()} is true.
 */
@Component
public class TemplateRepository {

    /** One template's content on one channel, as written. */
    public record Content(String channel, String subject, String body) {
    }

    /**
     * The templates a statement may see: module templates of {@code productId} in {@code modules}
     * (none when empty), plus the club-wide ones when {@code global}.
     */
    public record Scope(UUID productId, List<String> modules, boolean global) {

        public Scope {
            modules = modules != null ? List.copyOf(modules) : List.of();
        }

        public static Scope modules(UUID productId, List<String> modules) {
            return new Scope(productId, modules, false);
        }

        public static Scope globalOnly() {
            return new Scope(null, List.of(), true);
        }

        /** SQL condition on alias {@code t}, with its arguments appended to {@code args}. */
        String condition(List<Object> args) {
            List<String> parts = new ArrayList<>();
            if (!modules.isEmpty()) {
                parts.add("(t.product_id = ? AND t.module_code IN ("
                        + String.join(", ", Collections.nCopies(modules.size(), "?")) + "))");
                args.add(productId);
                args.addAll(modules);
            }
            if (global) {
                parts.add("t.product_id IS NULL");
            }
            return parts.isEmpty() ? "false" : "(" + String.join(" OR ", parts) + ")";
        }
    }

    private static final String SELECT = "SELECT t.id, t.product_id, t.module_code, t.template_key, t.name,"
            + " t.status, t.created_at, t.updated_at, c.channel, c.subject, c.body,"
            + " c.updated_at AS content_updated_at";

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactions;

    public TemplateRepository(JdbcTemplate platformJdbcTemplate) {
        this.jdbcTemplate = platformJdbcTemplate;
        this.transactions = new TransactionTemplate(
                new DataSourceTransactionManager(platformJdbcTemplate.getDataSource()));
    }

    /** Newest first; {@code channel} (optional) keeps only templates with content on that channel. */
    public List<TemplateDto> findAll(TenantDatabaseDto tenant, Scope scope, String channel) {
        List<Object> args = new ArrayList<>();
        String where = scope.condition(args);
        if (channel != null) {
            where += " AND EXISTS (SELECT 1 FROM " + contents(tenant)
                    + " x WHERE x.template_id = t.id AND x.channel = ?)";
            args.add(channel);
        }
        return query(tenant, where, " ORDER BY t.created_at DESC, t.id, c.channel", args);
    }

    public Optional<TemplateDto> findById(TenantDatabaseDto tenant, Scope scope, UUID id) {
        List<Object> args = new ArrayList<>(List.of(id));
        String where = "t.id = ? AND " + scope.condition(args);
        return query(tenant, where, " ORDER BY c.channel", args).stream().findFirst();
    }

    /** The active template for a module template type (e.g. MEMBERSHIP / WELCOME). */
    public Optional<TemplateDto> findByKey(TenantDatabaseDto tenant, UUID productId, String moduleCode,
            String templateKey) {
        List<Object> args = new ArrayList<>(List.of(productId, moduleCode, templateKey));
        return query(tenant, "t.product_id = ? AND t.module_code = ? AND t.template_key = ? AND t.status = 'ACTIVE'",
                " ORDER BY c.channel", args).stream().findFirst();
    }

    /** productId and moduleCode are both null for a club-wide template, both set for a module template. */
    public UUID create(TenantDatabaseDto tenant, UUID productId, String moduleCode, String templateKey, String name,
            List<Content> contents) {
        UUID id = UUID.randomUUID();
        transactions.executeWithoutResult(status -> {
            jdbcTemplate.update("INSERT INTO " + templates(tenant)
                    + " (id, product_id, module_code, template_key, name) VALUES (?, ?, ?, ?, ?)",
                    id, productId, moduleCode, templateKey, name);
            for (Content content : contents) {
                upsertContent(tenant, id, content);
            }
        });
        return id;
    }

    /**
     * Renames the template and makes its contents exactly {@code contents}: listed channels are
     * written, channels not listed are removed. False when the template is not in scope.
     */
    public boolean update(TenantDatabaseDto tenant, Scope scope, UUID id, String name, List<Content> contents) {
        Boolean updated = transactions.execute(status -> {
            if (!touch(tenant, scope, id, name)) {
                return false;
            }
            List<Object> args = new ArrayList<>(List.of(id));
            String keep = contents.isEmpty() ? ""
                    : " AND channel NOT IN (" + String.join(", ", Collections.nCopies(contents.size(), "?")) + ")";
            contents.forEach(c -> args.add(c.channel()));
            jdbcTemplate.update("DELETE FROM " + contents(tenant) + " WHERE template_id = ?" + keep, args.toArray());
            for (Content content : contents) {
                upsertContent(tenant, id, content);
            }
            return true;
        });
        return Boolean.TRUE.equals(updated);
    }

    /** Renames the template and writes one channel's content, leaving the others. False when not in scope. */
    public boolean putContent(TenantDatabaseDto tenant, Scope scope, UUID id, String name, Content content) {
        Boolean updated = transactions.execute(status -> {
            if (!touch(tenant, scope, id, name)) {
                return false;
            }
            upsertContent(tenant, id, content);
            return true;
        });
        return Boolean.TRUE.equals(updated);
    }

    /**
     * Removes one channel's content; the template goes too when that was its last channel.
     * False when the template is not in scope or has no content on that channel.
     */
    public boolean deleteContent(TenantDatabaseDto tenant, Scope scope, UUID id, String channel) {
        Boolean deleted = transactions.execute(status -> {
            List<Object> args = new ArrayList<>(List.of(id, channel, id));
            String where = scope.condition(args);
            int rows = jdbcTemplate.update("DELETE FROM " + contents(tenant) + " WHERE template_id = ? AND channel = ?"
                    + " AND EXISTS (SELECT 1 FROM " + templates(tenant) + " t WHERE t.id = ? AND " + where + ")",
                    args.toArray());
            if (rows == 0) {
                return false;
            }
            jdbcTemplate.update("DELETE FROM " + templates(tenant) + " t WHERE t.id = ? AND NOT EXISTS"
                    + " (SELECT 1 FROM " + contents(tenant) + " c WHERE c.template_id = t.id)", id);
            return true;
        });
        return Boolean.TRUE.equals(deleted);
    }

    /** Deletes the template with all its contents. False when not in scope. */
    public boolean delete(TenantDatabaseDto tenant, Scope scope, UUID id) {
        List<Object> args = new ArrayList<>(List.of(id));
        String where = scope.condition(args);
        return jdbcTemplate.update("DELETE FROM " + templates(tenant) + " t WHERE t.id = ? AND " + where,
                args.toArray()) > 0;
    }

    /** Sets the name and bumps updated_at of a template in scope; false when it is not. */
    private boolean touch(TenantDatabaseDto tenant, Scope scope, UUID id, String name) {
        List<Object> args = new ArrayList<>(List.of(name, id));
        String where = scope.condition(args);
        return jdbcTemplate.update("UPDATE " + templates(tenant) + " t SET name = ?, updated_at = now()"
                + " WHERE t.id = ? AND " + where, args.toArray()) > 0;
    }

    private void upsertContent(TenantDatabaseDto tenant, UUID templateId, Content content) {
        jdbcTemplate.update("INSERT INTO " + contents(tenant) + " (template_id, channel, subject, body)"
                + " VALUES (?, ?, ?, ?) ON CONFLICT (template_id, channel) DO UPDATE"
                + " SET subject = EXCLUDED.subject, body = EXCLUDED.body, updated_at = now()",
                templateId, content.channel(), content.subject(), content.body());
    }

    /** Templates with their contents (one result row per channel), grouped back into templates. */
    private List<TemplateDto> query(TenantDatabaseDto tenant, String where, String orderBy, List<Object> args) {
        Map<UUID, TemplateRow> rows = new LinkedHashMap<>();
        jdbcTemplate.query(SELECT + " FROM " + templates(tenant) + " t LEFT JOIN " + contents(tenant)
                + " c ON c.template_id = t.id WHERE " + where + orderBy, rs -> {
                    UUID id = rs.getObject("id", UUID.class);
                    TemplateRow row = rows.computeIfAbsent(id, k -> TemplateRow.of(rs));
                    if (rs.getString("channel") != null) {
                        row.contents().add(new TemplateContentDto(rs.getString("channel"), rs.getString("subject"),
                                rs.getString("body"), toOffset(rs.getTimestamp("content_updated_at"))));
                    }
                }, args.toArray());
        return rows.values().stream().map(TemplateRow::toDto).toList();
    }

    private record TemplateRow(UUID id, UUID productId, String moduleCode, String templateKey, String name,
            String status, OffsetDateTime createdAt, OffsetDateTime updatedAt, List<TemplateContentDto> contents) {

        static TemplateRow of(ResultSet rs) {
            try {
                return new TemplateRow(rs.getObject("id", UUID.class), rs.getObject("product_id", UUID.class),
                        rs.getString("module_code"), rs.getString("template_key"), rs.getString("name"),
                        rs.getString("status"), toOffset(rs.getTimestamp("created_at")),
                        toOffset(rs.getTimestamp("updated_at")), new ArrayList<>());
            } catch (SQLException ex) {
                throw new IllegalStateException(ex);
            }
        }

        TemplateDto toDto() {
            return new TemplateDto(id, moduleCode, templateKey, name, status, productId == null, contents,
                    createdAt, updatedAt);
        }
    }

    private static String templates(TenantDatabaseDto tenant) {
        return table(tenant.schemaName(), "notification_templates");
    }

    private static String contents(TenantDatabaseDto tenant) {
        return table(tenant.schemaName(), "notification_template_contents");
    }

    private static OffsetDateTime toOffset(Timestamp ts) {
        return ts != null ? ts.toInstant().atOffset(ZoneOffset.UTC) : null;
    }
}
