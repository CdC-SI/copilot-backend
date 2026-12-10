package zas.admin.zec.backend.persistence.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Dossier d'un assuré épinglé à une conversation ({@code conversation_dossier}, F9c) : au plus un NAVS (formaté
 * {@code 756.XXXX.XXXX.XX}) par utilisateur et conversation.
 */
@Repository
public class ConversationDossierRepository {

    private final JdbcTemplate jdbcTemplate;

    public ConversationDossierRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<String> findNavs(String userId, String conversationId) {
        return jdbcTemplate.queryForList("""
                        SELECT navs FROM conversation_dossier WHERE user_uuid = ? AND conversation_uuid = ?""",
                String.class, userId, conversationId).stream().findFirst();
    }

    /** NAVS épinglés aux conversations de l'utilisateur, par conversation. */
    public Map<String, String> findNavsByConversation(String userId) {
        var navsByConversation = new HashMap<String, String>();
        jdbcTemplate.query("SELECT conversation_uuid, navs FROM conversation_dossier WHERE user_uuid = ?",
                (ResultSet row) -> {
                    navsByConversation.put(row.getString("conversation_uuid"), row.getString("navs"));
                }, userId);
        return navsByConversation;
    }

    /** Épingle le dossier (remplace le précédent). */
    @Transactional
    public void save(String userId, String conversationId, String navs, Instant updatedAt) {
        jdbcTemplate.update("""
                        INSERT INTO conversation_dossier (user_uuid, conversation_uuid, navs, updated_at)
                        VALUES (?, ?, ?, ?)
                        ON CONFLICT (user_uuid, conversation_uuid)
                        DO UPDATE SET navs = EXCLUDED.navs, updated_at = EXCLUDED.updated_at""",
                userId, conversationId, navs, Timestamp.from(updatedAt));
    }

    /** Retire le dossier de la conversation (sans effet s'il n'y en a pas). */
    @Transactional
    public void delete(String userId, String conversationId) {
        jdbcTemplate.update("DELETE FROM conversation_dossier WHERE user_uuid = ? AND conversation_uuid = ?",
                userId, conversationId);
    }
}
