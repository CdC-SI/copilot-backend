package zas.admin.zec.backend.actions.task;

import tools.jackson.databind.JsonNode;

/**
 * Exécution d'un type de tâche (F8), déclarée comme bean. Appelée par le worker, hors requête HTTP et sans le jeton de
 * l'utilisateur : tout ce dont elle a besoin figure dans {@link Task#input()}. Une {@link TaskFailedException} donne
 * le message d'échec montré à l'utilisateur ; toute autre exception un message générique.
 */
public interface TaskHandler {

    /** Type de tâche traité, unique ({@link Task#type()}). */
    String type();

    /** Exécute la tâche et renvoie son résultat. */
    JsonNode run(Task task) throws Exception;
}
