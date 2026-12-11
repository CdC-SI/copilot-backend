package zas.admin.zec.backend.actions.task;

import tools.jackson.databind.JsonNode;

/**
 * Exécution d'un type de tâche (F8), déclarée comme bean. Appelée par le worker, hors requête HTTP : tout ce dont elle
 * a besoin figure dans {@link Task#input()}, hormis le jeton Blue de l'utilisateur (gardé en mémoire, voir
 * {@link TaskService}). Une {@link TaskFailedException} donne
 * le message d'échec montré à l'utilisateur ; toute autre exception un message générique.
 */
public interface TaskHandler {

    /** Type de tâche traité, unique ({@link Task#type()}). */
    String type();

    /**
     * Exécute la tâche et renvoie son résultat.
     *
     * @param userToken jeton Blue de la requête qui a créé ou relancé la tâche, {@code null} s'il est inconnu
     *                  (instance redémarrée entre-temps)
     */
    JsonNode run(Task task, String userToken) throws Exception;
}
