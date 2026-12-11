package zas.admin.zec.backend.persistence;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import zas.admin.zec.backend.actions.task.Task;
import zas.admin.zec.backend.actions.task.TaskStatus;
import zas.admin.zec.backend.persistence.repository.TaskRepository;
import zas.admin.zec.backend.tools.document.AbstractDocumentLookupIT;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tâches longues (V28 : {@code task}, F8) : transitions conditionnelles sur le statut et l'exécution. Hors transaction
 * de test (réservation {@code FOR UPDATE SKIP LOCKED}) : chaque test retire ses lignes.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class TaskRepositoryIT extends AbstractDocumentLookupIT {

    private static final String USER = "task-it-user";
    private static final String OTHER = "task-it-other";
    private static final Instant T0 = Instant.now().truncatedTo(ChronoUnit.MILLIS);

    @Autowired
    private TaskRepository repository;
    @Autowired
    private PlatformTransactionManager transactionManager;

    /** Dans une transaction : le pool n'est pas en autocommit. */
    @AfterEach
    void cleanUp() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                jdbcTemplate.update("DELETE FROM task WHERE user_uuid IN (?, ?)", USER, OTHER));
    }

    @Test
    void claimRunsTheOldestQueuedTasksOnce_andOnlyTheLastAttemptFinishes() {
        var first = insert(USER, "conv-1", T0);
        var second = insert(USER, null, T0.plusSeconds(1));

        var claimed = repository.claim(1, T0.plusSeconds(2), T0.plusSeconds(60));
        assertEquals(List.of(first.id()), claimed.stream().map(Task::id).toList());
        var running = claimed.getFirst();
        assertEquals(TaskStatus.RUNNING, running.status());
        assertEquals(1, running.attempt());
        assertEquals(T0.plusSeconds(2), running.startedAt());
        assertEquals("rente", running.input().get("topic").asString());

        assertEquals(List.of(second.id()), repository.claim(5, T0, T0.plusSeconds(60)).stream().map(Task::id).toList());
        assertEquals(List.of(), repository.claim(5, T0, T0.plusSeconds(60)));

        assertFalse(repository.finish(first.id(), 2, TaskStatus.SUCCEEDED, null, null, T0), "autre exécution : ignorée");
        assertTrue(repository.finish(first.id(), 1, TaskStatus.SUCCEEDED, JSON.readTree("{\"summary\":\"ok\"}"), null,
                T0.plusSeconds(3)));
        assertFalse(repository.finish(first.id(), 1, TaskStatus.FAILED, null, "x", T0), "déjà terminée");

        var done = repository.find(USER, first.id()).orElseThrow();
        assertEquals(TaskStatus.SUCCEEDED, done.status());
        assertEquals("ok", done.result().get("summary").asString());
        assertEquals(T0.plusSeconds(3), done.finishedAt());
        assertEquals("conv-1", done.conversationId());
        assertTrue(repository.find(OTHER, first.id()).isEmpty(), "tâche d'un autre utilisateur");
    }

    @Test
    void expiredLeasesFail_onlyTheCurrentExecutionRenewsItsLease() {
        var renewed = insert(USER, null, T0);
        var expired = insert(USER, null, T0.plusSeconds(1));
        var claimed = repository.claim(2, T0, T0.plusSeconds(10)).stream()
                .filter(task -> task.id().equals(renewed.id())).findFirst().orElseThrow();
        var staleExecution = new Task(expired.id(), USER, null, "test", "Tâche", TaskStatus.RUNNING, null, null, null, 0,
                T0, T0, null, null);

        repository.renewLeases(Set.of(claimed, staleExecution), T0.plusSeconds(100));
        repository.renewLeases(Set.of(), T0.plusSeconds(100));
        assertEquals(1, repository.failExpired(T0.plusSeconds(50), "interrompue"));

        var failed = repository.find(USER, expired.id()).orElseThrow();
        assertEquals(TaskStatus.FAILED, failed.status());
        assertEquals("interrompue", failed.error());
        assertEquals(TaskStatus.RUNNING, repository.find(USER, renewed.id()).orElseThrow().status());
        assertEquals(0, jdbcTemplate.queryForObject("SELECT count(*) FROM task WHERE id = ? AND lease_until IS NOT NULL",
                Integer.class, expired.id()));
    }

    @Test
    void cancelThenRetry_requeuesTheTask_andIgnoresTheCancelledExecution() {
        var task = insert(USER, null, T0);
        repository.claim(1, T0, T0.plusSeconds(60));

        assertFalse(repository.cancel(OTHER, task.id(), T0), "autre utilisateur");
        assertTrue(repository.cancel(USER, task.id(), T0.plusSeconds(1)));
        assertFalse(repository.cancel(USER, task.id(), T0.plusSeconds(1)), "déjà annulée");
        var cancelled = repository.find(USER, task.id()).orElseThrow();
        assertEquals(TaskStatus.CANCELLED, cancelled.status());
        assertNotNull(cancelled.seenAt(), "annulée par l'utilisateur : vue");

        assertFalse(repository.requeue(OTHER, task.id()));
        assertTrue(repository.requeue(USER, task.id()));
        assertFalse(repository.requeue(USER, task.id()), "déjà en attente");
        var requeued = repository.find(USER, task.id()).orElseThrow();
        assertEquals(TaskStatus.QUEUED, requeued.status());
        assertNull(requeued.seenAt());
        assertNull(requeued.finishedAt());

        assertEquals(2, repository.claim(1, T0, T0.plusSeconds(60)).getFirst().attempt());
        assertFalse(repository.finish(task.id(), 1, TaskStatus.SUCCEEDED, null, null, T0), "exécution annulée");
        assertTrue(repository.finish(task.id(), 2, TaskStatus.FAILED, null, "échec", T0));
    }

    @Test
    void unseenListsFinishedTasksNotYetSeen_newestFirst() {
        var older = insert(USER, null, T0.plusSeconds(1));
        var newer = insert(USER, null, T0.plusSeconds(2));
        repository.claim(2, T0, T0.plusSeconds(60));
        repository.finish(older.id(), 1, TaskStatus.SUCCEEDED, null, null, T0);
        repository.finish(newer.id(), 1, TaskStatus.FAILED, null, "échec", T0);
        var queued = insert(USER, null, T0);
        insert(OTHER, null, T0);

        assertEquals(List.of(newer.id(), older.id(), queued.id()), ids(repository.findByUser(USER, false)));
        assertEquals(List.of(newer.id(), older.id()), ids(repository.findByUser(USER, true)));
        var listed = repository.findByUser(USER, false).getLast();
        assertNull(listed.input(), "liste : sans l'entrée");
        assertNotNull(repository.find(USER, queued.id()).orElseThrow().input());

        repository.markSeen(USER, older.id(), T0);
        repository.markSeen(USER, queued.id(), T0);
        repository.markSeen(OTHER, newer.id(), T0);
        assertEquals(List.of(newer.id()), ids(repository.findByUser(USER, true)));
        assertNull(repository.find(USER, queued.id()).orElseThrow().seenAt(), "pas terminée : pas vue");
    }

    @Test
    void deleteByConversation_removesOnlyTheUserTasksOfThatConversation() {
        var linked = insert(USER, "conv-1", T0);
        var otherConversation = insert(USER, "conv-2", T0);
        var otherUser = insert(OTHER, "conv-1", T0);

        repository.deleteByConversation(USER, "conv-1");

        assertTrue(repository.find(USER, linked.id()).isEmpty());
        assertTrue(repository.find(USER, otherConversation.id()).isPresent());
        assertTrue(repository.find(OTHER, otherUser.id()).isPresent());
    }

    private Task insert(String userId, String conversationId, Instant createdAt) {
        var task = new Task(UUID.randomUUID(), userId, conversationId, "test", "Tâche", TaskStatus.QUEUED,
                JSON.readTree("{\"topic\":\"rente\"}"), null, null, 0, createdAt, null, null, null);
        repository.insert(task);
        return task;
    }

    private static List<UUID> ids(List<Task> tasks) {
        return tasks.stream().map(Task::id).toList();
    }
}
