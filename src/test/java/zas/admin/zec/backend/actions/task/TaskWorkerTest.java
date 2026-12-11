package zas.admin.zec.backend.actions.task;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import zas.admin.zec.backend.config.properties.TaskProperties;
import zas.admin.zec.backend.persistence.repository.TaskRepository;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** F8 : boucle du worker (baux, tâches interrompues, réservation dans la limite de la capacité) et issue des tâches. */
class TaskWorkerTest {

    private static final JsonNode RESULT = JsonMapper.builder().build().readTree("{\"ok\":true}");

    private final TaskRepository repository = mock(TaskRepository.class);
    private final ManualExecutor executor = new ManualExecutor();
    private final List<Task> runs = new ArrayList<>();
    private final List<String> tokens = new ArrayList<>();
    private Runnable duringRun = () -> { };
    private final TaskHandler handler = new TaskHandler() {
        @Override
        public String type() {
            return "ok";
        }

        @Override
        public JsonNode run(Task task, String userToken) throws Exception {
            runs.add(task);
            tokens.add(userToken);
            duringRun.run();
            return switch (task.title()) {
                case "fail" -> throw new TaskFailedException("Dossier introuvable.");
                case "crash" -> throw new IllegalStateException("bug");
                case "long" -> throw new TaskFailedException("x".repeat(1200));
                case "mutate" -> {
                    ((ObjectNode) task.input()).put("changed", true);
                    yield RESULT;
                }
                default -> RESULT;
            };
        }
    };
    private final TaskWorker worker = new TaskWorker(repository, new TaskService(repository, List.of(handler)),
            new TaskProperties(Duration.ofSeconds(2), Duration.ofMinutes(2), 2), executor);

    @Test
    void poll_claimsUpToTheFreeCapacity_andRenewsTheLeasesOfRunningTasks() {
        var first = task("ok", "a");
        var second = task("ok", "b");
        when(repository.claim(eq(2), any(), any())).thenReturn(List.of(first, second));

        worker.poll();
        verify(repository).renewLeases(eq(Set.of()), any());
        verify(repository).failExpired(any(), eq(TaskWorker.INTERRUPTED));

        worker.poll();
        verify(repository).renewLeases(eq(Set.of(first, second)), any());
        verify(repository, times(1)).claim(anyInt(), any(), any());

        executor.runAll();
        verify(repository).finish(eq(first.id()), eq(1), eq(TaskStatus.SUCCEEDED), eq(RESULT), isNull(), any());
        verify(repository).finish(eq(second.id()), eq(1), eq(TaskStatus.SUCCEEDED), eq(RESULT), isNull(), any());
        assertEquals(List.of(first, second), runs);

        worker.poll();
        verify(repository, times(2)).claim(eq(2), any(), any());
    }

    @Test
    void aCancelledThenRetriedTask_isTrackedPerExecution() {
        var cancelled = task("ok", "a");
        var retried = new Task(cancelled.id(), "user-a", null, "ok", "a", TaskStatus.RUNNING, null, null, null, 2,
                Instant.EPOCH, Instant.EPOCH, null, null);
        when(repository.claim(anyInt(), any(), any())).thenReturn(List.of(cancelled), List.of(retried), List.of());

        worker.poll();
        worker.poll();
        worker.poll();
        verify(repository).renewLeases(eq(Set.of(cancelled, retried)), any());
        verify(repository).claim(eq(1), any(), any());

        executor.runOne();
        worker.poll();
        verify(repository).renewLeases(eq(Set.of(retried)), any());
    }

    @Test
    void aHandlerMutatingItsInput_stillFreesItsSlot() {
        var task = new Task(UUID.randomUUID(), "user-a", null, "ok", "mutate", TaskStatus.RUNNING,
                JsonMapper.builder().build().createObjectNode(), null, null, 1, Instant.EPOCH, Instant.EPOCH, null, null);
        when(repository.claim(anyInt(), any(), any())).thenReturn(List.of(task), List.of());

        worker.poll();
        executor.runAll();
        worker.poll();

        verify(repository, times(2)).claim(eq(2), any(), any());
    }

    @Test
    void failures_recordAUserMessage() {
        var failed = task("ok", "fail");
        var crashed = task("ok", "crash");
        var unknown = task("gone", "a");
        var tooLong = task("ok", "long");
        when(repository.claim(anyInt(), any(), any())).thenReturn(List.of(failed, crashed), List.of(unknown, tooLong));

        worker.poll();
        executor.runAll();
        worker.poll();
        executor.runAll();

        verify(repository).finish(eq(failed.id()), eq(1), eq(TaskStatus.FAILED), isNull(), eq("Dossier introuvable."), any());
        verify(repository).finish(eq(crashed.id()), eq(1), eq(TaskStatus.FAILED), isNull(), eq(TaskWorker.UNEXPECTED_ERROR), any());
        verify(repository).finish(eq(unknown.id()), eq(1), eq(TaskStatus.FAILED), isNull(), eq(TaskWorker.UNKNOWN_TYPE), any());
        verify(repository).finish(eq(tooLong.id()), eq(1), eq(TaskStatus.FAILED), isNull(), eq("x".repeat(1000)), any());
    }

    @Test
    void anIgnoredOutcome_orARepositoryError_doesNotStopTheWorker() {
        var task = task("ok", "a");
        when(repository.failExpired(any(), any())).thenThrow(new IllegalStateException("db")).thenReturn(1);
        when(repository.claim(anyInt(), any(), any())).thenReturn(List.of(task));
        when(repository.finish(any(), anyInt(), any(), any(), any(), any())).thenReturn(false);

        worker.poll();
        verify(repository, never()).claim(anyInt(), any(), any());
        worker.poll();
        executor.runAll();

        verify(repository).finish(eq(task.id()), eq(1), eq(TaskStatus.SUCCEEDED), eq(RESULT), isNull(), any());
    }

    @Test
    void theUserToken_isPassedToTheHandler_andForgottenOnceItsExecutionEnds() {
        var service = new TaskService(repository, List.of(handler));
        var tokenWorker = new TaskWorker(repository, service,
                new TaskProperties(Duration.ofSeconds(2), Duration.ofMinutes(2), 2), executor);
        var recorded = service.submit("user-a", null, "ok", "a", null, "******");
        var ignored = service.submit("user-a", null, "ok", "b", null, "******");
        when(repository.claim(anyInt(), any(), any())).thenReturn(List.of(running(recorded), running(ignored)));
        when(repository.finish(eq(recorded.id()), anyInt(), any(), any(), any(), any())).thenReturn(true);

        tokenWorker.poll();
        executor.runAll();

        assertEquals(List.of("******", "******"), tokens);
        assertNull(service.userToken(recorded.id()));
        // Issue ignorée (annulée entre-temps) : le jeton de cette exécution est oublié aussi.
        assertNull(service.userToken(ignored.id()));
    }

    @Test
    void anExecutionCancelledAndRetriedBeforeItStarts_leavesTheTokenToTheRetry() {
        var service = new TaskService(repository, List.of(handler));
        var tokenWorker = new TaskWorker(repository, service,
                new TaskProperties(Duration.ofSeconds(2), Duration.ofMinutes(2), 2), executor);
        var task = service.submit("user-a", null, "ok", "a", null, "old");
        var first = running(task);
        var retried = new Task(task.id(), "user-a", null, "ok", "a", TaskStatus.RUNNING, null, null, null, 2,
                Instant.EPOCH, Instant.EPOCH, null, null);
        when(repository.claim(anyInt(), any(), any())).thenReturn(List.of(first), List.of(retried));
        when(repository.find("user-a", task.id())).thenReturn(Optional.of(cancelled(first)));
        when(repository.requeue("user-a", task.id())).thenReturn(true);

        tokenWorker.poll();                              // exécution 1 réservée, pas encore démarrée
        service.retry("user-a", task.id(), "new");       // annulée puis relancée entre-temps
        executor.runOne();                               // l'exécution 1 démarre : le jeton n'est pas le sien
        assertEquals("new", service.userToken(task.id()).value());
        tokenWorker.poll();
        executor.runAll();

        assertEquals(Arrays.asList(null, "new"), tokens);
    }

    @Test
    void theTokenOfARetryDuringTheExecution_isKept() {
        var service = new TaskService(repository, List.of(handler));
        var tokenWorker = new TaskWorker(repository, service,
                new TaskProperties(Duration.ofSeconds(2), Duration.ofMinutes(2), 2), executor);
        var task = service.submit("user-a", null, "ok", "a", null, "old");
        when(repository.claim(anyInt(), any(), any())).thenReturn(List.of(running(task)));
        when(repository.find("user-a", task.id())).thenReturn(Optional.of(cancelled(running(task))));
        when(repository.requeue("user-a", task.id())).thenReturn(true);
        duringRun = () -> service.retry("user-a", task.id(), "new");

        tokenWorker.poll();
        executor.runAll();

        assertEquals(List.of("old"), tokens);
        assertEquals("new", service.userToken(task.id()).value());
    }

    @Test
    void aRejectedTask_freesItsSlot() {
        executor.shutdown();
        when(repository.claim(anyInt(), any(), any())).thenReturn(List.of(task("ok", "a")));

        worker.poll();
        worker.poll();

        verify(repository, times(2)).claim(eq(2), any(), any());
    }

    @Test
    void start_pollsOnItsOwnThread_andShutdownStopsIt() throws InterruptedException {
        var polled = new CountDownLatch(1);
        when(repository.claim(anyInt(), any(), any())).thenAnswer(invocation -> {
            polled.countDown();
            return List.of();
        });
        var polling = new TaskWorker(repository, new TaskService(repository, List.of(handler)),
                new TaskProperties(Duration.ofMillis(10), Duration.ofMinutes(2), 2), executor);

        polling.start();
        try {
            assertTrue(polled.await(5, TimeUnit.SECONDS));
        } finally {
            polling.shutdown();
        }
    }

    @Test
    void shutdown_stopsTheExecutor() {
        worker.shutdown();
        assertTrue(executor.isShutdown());
    }

    private static Task cancelled(Task task) {
        return new Task(task.id(), task.userId(), null, task.type(), task.title(), TaskStatus.CANCELLED, null, null, null,
                task.attempt(), Instant.EPOCH, Instant.EPOCH, Instant.EPOCH, null);
    }

    private static Task running(Task task) {
        return new Task(task.id(), task.userId(), null, task.type(), task.title(), TaskStatus.RUNNING, null, null, null, 1,
                Instant.EPOCH, Instant.EPOCH, null, null);
    }

    private static Task task(String type, String title) {
        return new Task(UUID.randomUUID(), "user-a", null, type, title, TaskStatus.RUNNING, null, null, null, 1,
                Instant.EPOCH, Instant.EPOCH, null, null);
    }

    /** Exécute les tâches soumises à la demande, sur le thread du test. */
    private static final class ManualExecutor extends AbstractExecutorService {
        private final List<Runnable> pending = new ArrayList<>();
        private boolean shutdown;

        void runOne() {
            pending.removeFirst().run();
        }

        void runAll() {
            var batch = List.copyOf(pending);
            pending.clear();
            batch.forEach(Runnable::run);
        }

        @Override
        public void execute(Runnable command) {
            if (shutdown) {
                throw new RejectedExecutionException();
            }
            pending.add(command);
        }

        @Override
        public void shutdown() {
            shutdown = true;
        }

        @Override
        public List<Runnable> shutdownNow() {
            shutdown = true;
            return List.copyOf(pending);
        }

        @Override
        public boolean isShutdown() {
            return shutdown;
        }

        @Override
        public boolean isTerminated() {
            return shutdown;
        }

        @Override
        public boolean awaitTermination(long timeout, TimeUnit unit) {
            return true;
        }
    }
}
