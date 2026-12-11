package zas.admin.zec.backend.persistence.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import zas.admin.zec.backend.actions.task.Task;
import zas.admin.zec.backend.actions.task.TaskStatus;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Tâches longues des utilisateurs ({@code task}, F8). Les transitions sont des mises à jour conditionnelles sur le
 * statut : une tâche n'est réservée que par une instance ({@code FOR UPDATE SKIP LOCKED}) et seule sa dernière
 * exécution ({@code attempt}) en enregistre l'issue.
 */
@Repository
public class TaskRepository {

    /** Nombre maximal de tâches listées (les plus récentes). */
    static final int LIST_LIMIT = 100;
    private static final String COLUMNS = """
            id, user_uuid, conversation_uuid, type, title, status, input, result, error, attempt,
            created_at, started_at, finished_at, seen_at""";
    /** Liste : métadonnées seules, l'entrée et le résultat sont lus au détail. */
    private static final String SUMMARY_COLUMNS = COLUMNS.replace("input, result", "NULL AS input, NULL AS result");
    private static final String FINISHED = "('SUCCEEDED', 'FAILED', 'CANCELLED')";

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper mapper;
    private final RowMapper<Task> rowMapper;

    public TaskRepository(JdbcTemplate jdbcTemplate, ObjectMapper mapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.mapper = mapper;
        this.rowMapper = (row, i) -> new Task(
                row.getObject("id", UUID.class),
                row.getString("user_uuid"),
                row.getString("conversation_uuid"),
                row.getString("type"),
                row.getString("title"),
                TaskStatus.valueOf(row.getString("status")),
                json(row.getString("input")),
                json(row.getString("result")),
                row.getString("error"),
                row.getInt("attempt"),
                instant(row.getTimestamp("created_at")),
                instant(row.getTimestamp("started_at")),
                instant(row.getTimestamp("finished_at")),
                instant(row.getTimestamp("seen_at")));
    }

    @Transactional
    public void insert(Task task) {
        jdbcTemplate.update("""
                        INSERT INTO task (id, user_uuid, conversation_uuid, type, title, status, input, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?)""",
                task.id(), task.userId(), task.conversationId(), task.type(), task.title(), task.status().name(),
                mapper.writeValueAsString(task.input()), Timestamp.from(task.createdAt()));
    }

    public Optional<Task> find(String userId, UUID id) {
        return jdbcTemplate.query("SELECT " + COLUMNS + " FROM task WHERE id = ? AND user_uuid = ?", rowMapper, id, userId)
                .stream().findFirst();
    }

    /** Tâches de l'utilisateur, des plus récentes aux plus anciennes ; {@code unseen} : terminées et pas encore vues. */
    public List<Task> findByUser(String userId, boolean unseen) {
        var filter = unseen ? " AND status IN " + FINISHED + " AND seen_at IS NULL" : "";
        return jdbcTemplate.query("SELECT " + SUMMARY_COLUMNS + " FROM task WHERE user_uuid = ?" + filter
                + " ORDER BY created_at DESC LIMIT " + LIST_LIMIT, rowMapper, userId);
    }

    /** Réserve au plus {@code limit} tâches en attente (les plus anciennes) et les passe en cours, sous bail. */
    @Transactional
    public List<Task> claim(int limit, Instant now, Instant leaseUntil) {
        return jdbcTemplate.query("""
                        UPDATE task SET status = 'RUNNING', attempt = attempt + 1, started_at = ?, lease_until = ?
                        WHERE id IN (SELECT id FROM task WHERE status = 'QUEUED' ORDER BY created_at LIMIT ?
                                     FOR UPDATE SKIP LOCKED)
                        RETURNING\s""" + COLUMNS,
                rowMapper, Timestamp.from(now), Timestamp.from(leaseUntil), limit);
    }

    /** Prolonge le bail des exécutions ({@code id}, {@code attempt}) encore en cours parmi {@code executions}. */
    @Transactional
    public void renewLeases(Collection<Task> executions, Instant leaseUntil) {
        if (executions.isEmpty()) {
            return;
        }
        jdbcTemplate.update(connection -> {
            var statement = connection.prepareStatement("""
                    UPDATE task SET lease_until = ?
                    WHERE status = 'RUNNING' AND (id, attempt) IN (SELECT * FROM unnest(?::uuid[], ?::int[]))""");
            statement.setTimestamp(1, Timestamp.from(leaseUntil));
            statement.setArray(2, connection.createArrayOf("uuid", executions.stream().map(Task::id).toArray()));
            statement.setArray(3, connection.createArrayOf("integer", executions.stream().map(Task::attempt).toArray()));
            return statement;
        });
    }

    /** Enregistre l'issue de l'exécution {@code attempt}, si la tâche est encore en cours dans cette exécution. */
    @Transactional
    public boolean finish(UUID id, int attempt, TaskStatus status, JsonNode result, String error, Instant now) {
        return jdbcTemplate.update("""
                        UPDATE task SET status = ?, result = ?::jsonb, error = ?, finished_at = ?, lease_until = NULL
                        WHERE id = ? AND attempt = ? AND status = 'RUNNING'""",
                status.name(), result == null ? null : mapper.writeValueAsString(result), error, Timestamp.from(now),
                id, attempt) > 0;
    }

    /** Passe en échec les tâches en cours dont le bail est échu (instance arrêtée) ; renvoie leur nombre. */
    @Transactional
    public int failExpired(Instant now, String error) {
        return jdbcTemplate.update("""
                        UPDATE task SET status = 'FAILED', error = ?, finished_at = ?, lease_until = NULL
                        WHERE status = 'RUNNING' AND lease_until < ?""",
                error, Timestamp.from(now), Timestamp.from(now));
    }

    /** Annule une tâche en attente ou en cours ; annulée par l'utilisateur, elle est d'emblée vue. */
    @Transactional
    public boolean cancel(String userId, UUID id, Instant now) {
        return jdbcTemplate.update("""
                        UPDATE task SET status = 'CANCELLED', finished_at = ?, seen_at = ?, lease_until = NULL
                        WHERE id = ? AND user_uuid = ? AND status IN ('QUEUED', 'RUNNING')""",
                Timestamp.from(now), Timestamp.from(now), id, userId) > 0;
    }

    /** Remet en attente une tâche en échec ou annulée (résultat et erreur effacés). */
    @Transactional
    public boolean requeue(String userId, UUID id) {
        return jdbcTemplate.update("""
                        UPDATE task SET status = 'QUEUED', result = NULL, error = NULL, started_at = NULL,
                                        finished_at = NULL, seen_at = NULL
                        WHERE id = ? AND user_uuid = ? AND status IN ('FAILED', 'CANCELLED')""",
                id, userId) > 0;
    }

    /** Marque comme vue une tâche terminée (sans effet si elle l'est déjà ou n'est pas terminée). */
    @Transactional
    public void markSeen(String userId, UUID id, Instant now) {
        jdbcTemplate.update("UPDATE task SET seen_at = ? WHERE id = ? AND user_uuid = ? AND seen_at IS NULL AND status IN "
                + FINISHED, Timestamp.from(now), id, userId);
    }

    @Transactional
    public void deleteByConversation(String userId, String conversationId) {
        jdbcTemplate.update("DELETE FROM task WHERE user_uuid = ? AND conversation_uuid = ?", userId, conversationId);
    }

    private JsonNode json(String value) {
        return value == null ? null : mapper.readTree(value);
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
