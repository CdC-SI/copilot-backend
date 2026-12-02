package zas.admin.zec.backend.persistence.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;

/**
 * Autorisations « pour cette conversation » des tools soumis à approbation ({@code tool_approval_grant}, F9a) : une par
 * utilisateur, conversation et tool.
 */
@Repository
public class ToolApprovalGrantRepository {

    private final JdbcTemplate jdbcTemplate;

    public ToolApprovalGrantRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public boolean exists(String userId, String conversationId, String tool) {
        Integer count = jdbcTemplate.queryForObject("""
                        SELECT COUNT(*) FROM tool_approval_grant
                        WHERE user_uuid = ? AND conversation_uuid = ? AND tool_name = ?""",
                Integer.class, userId, conversationId, tool);
        return count != null && count > 0;
    }

    /**
     * Enregistre l'autorisation (sans effet si elle existe déjà), validée dès le retour dans sa propre transaction (les
     * connexions ne sont pas en auto-commit) : elle est visible des appels de tool suivants avant que l'appel approuvé
     * ne reprenne.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void grant(String userId, String conversationId, String tool, Instant grantedAt) {
        jdbcTemplate.update("""
                        INSERT INTO tool_approval_grant (user_uuid, conversation_uuid, tool_name, granted_at)
                        VALUES (?, ?, ?, ?)
                        ON CONFLICT (user_uuid, conversation_uuid, tool_name) DO NOTHING""",
                userId, conversationId, tool, Timestamp.from(grantedAt));
    }

    /** Retire toutes les autorisations d'une conversation, dans la transaction de sa suppression. */
    @Transactional
    public void deleteAll(String userId, String conversationId) {
        jdbcTemplate.update("DELETE FROM tool_approval_grant WHERE user_uuid = ? AND conversation_uuid = ?",
                userId, conversationId);
    }
}
