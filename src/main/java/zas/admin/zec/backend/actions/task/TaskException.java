package zas.admin.zec.backend.actions.task;

import org.springframework.http.HttpStatus;

/** Requête refusée sur une tâche (F8), rendue par {@code ExceptionsHandler} : statut et code court ({@code MESSAGE}). */
public class TaskException extends RuntimeException {

    private final HttpStatus status;

    TaskException(HttpStatus status, String code) {
        super(code);
        this.status = status;
    }

    static TaskException notFound() {
        return new TaskException(HttpStatus.NOT_FOUND, "TASK_NOT_FOUND");
    }

    /** Transition impossible depuis le statut actuel (ex. relancer une tâche en cours). */
    static TaskException conflict(TaskStatus status) {
        return new TaskException(HttpStatus.CONFLICT, "TASK_" + status);
    }

    public HttpStatus getStatus() {
        return status;
    }
}
