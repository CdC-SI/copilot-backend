package zas.admin.zec.backend.actions.task;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import zas.admin.zec.backend.actions.authorize.UserService;
import zas.admin.zec.backend.config.security.RequireUser;
import zas.admin.zec.backend.config.security.UserToken;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * « Mes tâches » (F8) : tâches longues de l'utilisateur, des plus récentes aux plus anciennes (100 au plus).
 *
 * <ul>
 *   <li>{@code GET /api/tasks} : liste sans les résultats ; {@code ?unseen=true} : tâches terminées pas encore vues,
 *       interrogé périodiquement par le front pour notifier les fins de tâche ;</li>
 *   <li>{@code GET /api/tasks/{id}} : détail avec le résultat ;</li>
 *   <li>{@code POST /api/tasks/{id}/cancel} (en attente ou en cours), {@code /retry} (en échec ou annulée) : 409 sinon ;</li>
 *   <li>{@code POST /api/tasks/{id}/seen} : accusé de lecture d'une tâche terminée.</li>
 * </ul>
 * Une tâche inconnue ou d'un autre utilisateur donne 404. Les tâches sont créées par leurs usages, pas par cette API.
 */
@RestController
@RequireUser
@RequestMapping("/api/tasks")
public class TaskController {

    private final UserService userService;
    private final TaskService taskService;

    public TaskController(UserService userService, TaskService taskService) {
        this.userService = userService;
        this.taskService = taskService;
    }

    /** Tâche vue par l'utilisateur ; {@code error} : message d'échec à afficher. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record TaskView(UUID id, String type, String title, TaskStatus status, String conversationId,
                           JsonNode result, String error, Instant createdAt, Instant startedAt, Instant finishedAt,
                           boolean seen) {

        static TaskView of(Task task, boolean withResult) {
            return new TaskView(task.id(), task.type(), task.title(), task.status(), task.conversationId(),
                    withResult ? task.result() : null, task.error(), task.createdAt(), task.startedAt(),
                    task.finishedAt(), task.seenAt() != null);
        }
    }

    @GetMapping
    public ResponseEntity<List<TaskView>> list(@RequestParam(defaultValue = "false") boolean unseen,
                                               Authentication authentication) {
        var tasks = taskService.list(userId(authentication), unseen).stream()
                .map(task -> TaskView.of(task, false))
                .toList();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(tasks);
    }

    @GetMapping("/{id}")
    public ResponseEntity<TaskView> get(@PathVariable UUID id, Authentication authentication) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(TaskView.of(taskService.get(userId(authentication), id), true));
    }

    @PostMapping("/{id}/cancel")
    public TaskView cancel(@PathVariable UUID id, Authentication authentication) {
        return TaskView.of(taskService.cancel(userId(authentication), id), false);
    }

    @PostMapping("/{id}/retry")
    public TaskView retry(@PathVariable UUID id, Authentication authentication) {
        return TaskView.of(taskService.retry(userId(authentication), id, UserToken.bearer(authentication)), false);
    }

    @PostMapping("/{id}/seen")
    public ResponseEntity<Void> markSeen(@PathVariable UUID id, Authentication authentication) {
        taskService.markSeen(userId(authentication), id);
        return ResponseEntity.noContent().build();
    }

    private String userId(Authentication authentication) {
        return userService.getUuid(authentication.getName());
    }
}
