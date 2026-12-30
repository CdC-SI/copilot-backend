package zas.admin.zec.backend.actions.task;

/** Cycle de vie d'une tâche (F8) : {@code QUEUED → RUNNING → SUCCEEDED | FAILED | CANCELLED}. */
public enum TaskStatus {
    QUEUED, RUNNING, SUCCEEDED, FAILED, CANCELLED
}
