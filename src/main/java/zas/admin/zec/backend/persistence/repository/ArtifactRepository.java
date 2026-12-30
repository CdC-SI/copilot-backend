package zas.admin.zec.backend.persistence.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import zas.admin.zec.backend.actions.artifact.Artifact;

import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Artefacts des conversations ({@code artifact}, F4a), toujours lus par leur propriétaire et leur conversation. */
@Repository
public class ArtifactRepository {

    private static final String COLUMNS = "id, user_uuid, conversation_uuid, type, title, content, created_at, updated_at";
    /** Liste : métadonnées seules, le contenu est lu au détail. */
    private static final String SUMMARY_COLUMNS = COLUMNS.replace("content", "NULL AS content");
    private static final RowMapper<Artifact> ROW_MAPPER = (row, i) -> new Artifact(
            row.getObject("id", UUID.class),
            row.getString("user_uuid"),
            row.getString("conversation_uuid"),
            row.getString("type"),
            row.getString("title"),
            row.getString("content"),
            row.getTimestamp("created_at").toInstant(),
            row.getTimestamp("updated_at").toInstant());

    private final JdbcTemplate jdbcTemplate;

    public ArtifactRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional
    public void insert(Artifact artifact) {
        jdbcTemplate.update("""
                        INSERT INTO artifact (id, user_uuid, conversation_uuid, type, title, content, created_at, updated_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?)""",
                artifact.id(), artifact.userId(), artifact.conversationId(), artifact.type(), artifact.title(),
                artifact.content(), Timestamp.from(artifact.createdAt()), Timestamp.from(artifact.updatedAt()));
    }

    /** Artefacts de la conversation, sans contenu, du plus ancien au plus récent. */
    public List<Artifact> findByConversation(String userId, String conversationId) {
        return jdbcTemplate.query("SELECT " + SUMMARY_COLUMNS
                + " FROM artifact WHERE user_uuid = ? AND conversation_uuid = ? ORDER BY created_at, id",
                ROW_MAPPER, userId, conversationId);
    }

    /** @param forUpdate verrouille la ligne jusqu'à la fin de la transaction (lecture puis modification). */
    public Optional<Artifact> find(String userId, String conversationId, UUID id, boolean forUpdate) {
        return jdbcTemplate.query("SELECT " + COLUMNS
                        + " FROM artifact WHERE id = ? AND user_uuid = ? AND conversation_uuid = ?"
                        + (forUpdate ? " FOR UPDATE" : ""),
                ROW_MAPPER, id, userId, conversationId).stream().findFirst();
    }

    @Transactional
    public void update(Artifact artifact) {
        jdbcTemplate.update("""
                        UPDATE artifact SET title = ?, content = ?, updated_at = ?
                        WHERE id = ? AND user_uuid = ? AND conversation_uuid = ?""",
                artifact.title(), artifact.content(), Timestamp.from(artifact.updatedAt()), artifact.id(),
                artifact.userId(), artifact.conversationId());
    }

    @Transactional
    public void deleteByConversation(String userId, String conversationId) {
        jdbcTemplate.update("DELETE FROM artifact WHERE user_uuid = ? AND conversation_uuid = ?", userId, conversationId);
    }
}
