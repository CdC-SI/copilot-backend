package zas.admin.zec.backend.actions.task;

/** Échec d'une tâche dont le message est destiné à l'utilisateur (« Mes tâches »). */
public class TaskFailedException extends RuntimeException {

    public TaskFailedException(String message) {
        super(message);
    }
}
