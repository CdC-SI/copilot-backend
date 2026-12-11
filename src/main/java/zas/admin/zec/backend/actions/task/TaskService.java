package zas.admin.zec.backend.actions.task;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import zas.admin.zec.backend.persistence.repository.TaskRepository;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Tâches longues des utilisateurs (F8) : création par un usage (type de tâche déclaré par un {@link TaskHandler}),
 * consultation, annulation, relance et accusé de lecture (« Mes tâches »). L'exécution revient au {@link TaskWorker}.
 */
@Service
public class TaskService {

    private static final int TITLE_MAX_LENGTH = 255;

    private final TaskRepository repository;
    private final Map<String, TaskHandler> handlers;

    @Autowired
    public TaskService(TaskRepository repository, ObjectProvider<TaskHandler> handlers) {
        this(repository, handlers.orderedStream().toList());
    }

    TaskService(TaskRepository repository, List<TaskHandler> handlers) {
        this.repository = repository;
        this.handlers = handlers.stream().collect(Collectors.toUnmodifiableMap(TaskHandler::type, Function.identity()));
    }

    /**
     * Crée une tâche en attente pour l'utilisateur ; {@code conversationId} (facultatif) la lie à une conversation,
     * avec laquelle elle est supprimée.
     *
     * @throws IllegalArgumentException si aucun {@link TaskHandler} ne traite {@code type}
     */
    public Task submit(String userId, String conversationId, String type, String title, JsonNode input) {
        if (!handlers.containsKey(type)) {
            throw new IllegalArgumentException("Type de tâche inconnu : " + type);
        }
        var shortTitle = title.length() > TITLE_MAX_LENGTH ? title.substring(0, TITLE_MAX_LENGTH) : title;
        var task = new Task(UUID.randomUUID(), userId, conversationId, type, shortTitle, TaskStatus.QUEUED, input, null,
                null, 0, Instant.now(), null, null, null);
        repository.insert(task);
        return task;
    }

    public List<Task> list(String userId, boolean unseen) {
        return repository.findByUser(userId, unseen);
    }

    /** @throws TaskException 404 si la tâche n'existe pas ou n'appartient pas à l'utilisateur */
    public Task get(String userId, UUID id) {
        return repository.find(userId, id).orElseThrow(TaskException::notFound);
    }

    /** Annule une tâche en attente ou en cours (une exécution en cours s'achève, mais son issue est ignorée). */
    public Task cancel(String userId, UUID id) {
        return transition(userId, id, repository.cancel(userId, id, Instant.now()));
    }

    /** Relance une tâche en échec ou annulée. */
    public Task retry(String userId, UUID id) {
        return transition(userId, id, repository.requeue(userId, id));
    }

    /** Accusé de lecture d'une tâche terminée (sans effet sur une tâche non terminée). */
    public void markSeen(String userId, UUID id) {
        repository.markSeen(userId, id, Instant.now());
        get(userId, id);
    }

    public void deleteByConversation(String userId, String conversationId) {
        repository.deleteByConversation(userId, conversationId);
    }

    Optional<TaskHandler> handler(String type) {
        return Optional.ofNullable(handlers.get(type));
    }

    /** Tâche après une transition : 409 si son statut ne la permettait pas, 404 si elle n'existe pas. */
    private Task transition(String userId, UUID id, boolean applied) {
        var task = get(userId, id);
        if (!applied) {
            throw TaskException.conflict(task.status());
        }
        return task;
    }
}
