package com.micomm.tenantmgmt.embed;

import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Control-database access for embed_codes. Codes are stored only as SHA-256 hashes. */
@Repository
public class EmbedCodeRepository {

    /** A code that was just redeemed. */
    public record RedeemedCode(UUID oauthClientId, UUID clubId, UUID productId, String screen, String parentOrigin,
            String userRef, String userName) {
    }

    private final JdbcTemplate jdbcTemplate;

    public EmbedCodeRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void insert(String codeHash, UUID oauthClientId, UUID clubId, UUID productId, String screen,
            String parentOrigin, String userRef, String userName, OffsetDateTime expiresAt) {
        jdbcTemplate.update("INSERT INTO embed_codes (code_hash, oauth_client_id, club_id, product_id, screen,"
                + " parent_origin, user_ref, user_name, expires_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                codeHash, oauthClientId, clubId, productId, screen, parentOrigin, userRef, userName, expiresAt);
    }

    /**
     * Marks the code used and returns it, in one statement, so two requests with the same code
     * cannot both succeed. Empty when the code is unknown, expired or already used.
     */
    public Optional<RedeemedCode> redeem(String codeHash) {
        return jdbcTemplate.query("""
                UPDATE embed_codes SET used_at = now()
                WHERE code_hash = ? AND used_at IS NULL AND expires_at > now()
                RETURNING oauth_client_id, club_id, product_id, screen, parent_origin, user_ref, user_name
                """, (rs, n) -> new RedeemedCode(rs.getObject("oauth_client_id", UUID.class),
                rs.getObject("club_id", UUID.class), rs.getObject("product_id", UUID.class), rs.getString("screen"),
                rs.getString("parent_origin"), rs.getString("user_ref"), rs.getString("user_name")), codeHash)
                .stream().findFirst();
    }

    public int deleteExpired() {
        return jdbcTemplate.update("DELETE FROM embed_codes WHERE expires_at < now() - interval '1 day'");
    }
}
