package zas.admin.zec.backend.actions.task;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import zas.admin.zec.backend.config.properties.TaskProperties;
import zas.admin.zec.backend.persistence.repository.TaskRepository;

import java.time.Instant;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * Exécute les tâches en attente (F8). À chaque passage : prolonge le bail des tâches en cours sur cette instance, passe
 * en échec celles dont le bail est échu (instance arrêtée : pas de relance automatique, une tâche peut avoir des
 * effets), puis réserve des tâches dans la limite de {@code zia.tasks.concurrency}. Plusieurs
 * instances se partagent la file sans doublon ({@code FOR UPDATE SKIP LOCKED}). Ordonnanceur dédié : une autre tâche
 * planifiée ne retarde pas le renouvellement des baux. Une exécution est suivie par ({@code id}, {@code attempt}) : une
 * tâche annulée puis relancée peut avoir deux exécutions, dont seule la dernière garde son bail.
 */
@Slf4j
@Component
public class TaskWorker {

    static final String INTERRUPTED = "Tâche interrompue (redémarrage du service) : relancez-la.";
    static final String UNEXPECTED_ERROR = "La tâche a échoué.";
    static final String UNKNOWN_TYPE = "Ce type de tâche n'est plus pris en charge.";
    private static final int ERROR_MAX_LENGTH = 1000;

    private final TaskRepository repository;
    private final TaskService service;
    private final TaskProperties properties;
    private final ExecutorService executor;
    private final Set<Task> running = ConcurrentHashMap.newKeySet();

    @Autowired
    public TaskWorker(TaskRepository repository, TaskService service, TaskProperties properties) {
        this(repository, service, properties, Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("task-", 0).factory()));
    }

    TaskWorker(TaskRepository repository, TaskService service, TaskProperties properties, ExecutorService executor) {
        this.repository = repository;
        this.service = service;
        this.properties = properties;
        this.executor = executor;
    }

    @Bean
    static ThreadPoolTaskScheduler taskWorkerScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("task-worker-");
        return scheduler;
    }

    @Scheduled(fixedDelayString = "${zia.tasks.poll-interval:2s}", scheduler = "taskWorkerScheduler")
    public void poll() {
        try {
            var now = Instant.now();
            var leaseUntil = now.plus(properties.lease());
            repository.renewLeases(Set.copyOf(running), leaseUntil);
            var expired = repository.failExpired(now, INTERRUPTED);
            if (expired > 0) {
                log.warn("{} tâche(s) interrompue(s) (bail échu) passée(s) en échec", expired);
            }
            var free = properties.concurrency() - running.size();
            if (free > 0) {
                repository.claim(free, now, leaseUntil).forEach(this::dispatch);
            }
        } catch (Exception e) {
            log.error("Erreur du worker des tâches", e);
        }
    }

    @PreDestroy
    void shutdown() {
        // Les tâches interrompues passeront en échec à l'échéance de leur bail.
        executor.shutdownNow();
    }

    private void dispatch(Task task) {
        running.add(task);
        try {
            executor.execute(() -> execute(task));
        } catch (RejectedExecutionException e) {
            running.remove(task);
            log.warn("Tâche {} non exécutée (arrêt en cours)", task.id());
        }
    }

    private void execute(Task task) {
        try {
            var handler = service.handler(task.type()).orElseThrow(() -> new TaskFailedException(UNKNOWN_TYPE));
            log.info("Tâche {} ({}) démarrée, exécution {}", task.id(), task.type(), task.attempt());
            finish(task, TaskStatus.SUCCEEDED, handler.run(task), null);
        } catch (TaskFailedException e) {
            log.info("Tâche {} ({}) en échec : {}", task.id(), task.type(), e.getMessage());
            finish(task, TaskStatus.FAILED, null, e.getMessage());
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.error("Tâche {} ({}) en échec", task.id(), task.type(), e);
            finish(task, TaskStatus.FAILED, null, UNEXPECTED_ERROR);
        } finally {
            running.remove(task);
        }
    }

    private void finish(Task task, TaskStatus status, JsonNode result, String error) {
        var message = error != null && error.length() > ERROR_MAX_LENGTH ? error.substring(0, ERROR_MAX_LENGTH) : error;
        if (!repository.finish(task.id(), task.attempt(), status, result, message, Instant.now())) {
            log.info("Issue de la tâche {} ignorée : annulée ou relancée entre-temps", task.id());
        } else if (status == TaskStatus.SUCCEEDED) {
            log.info("Tâche {} ({}) terminée", task.id(), task.type());
        }
    }
}
