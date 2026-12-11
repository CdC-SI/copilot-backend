package zas.admin.zec.backend.actions.task;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.json.JsonMapper;
import zas.admin.zec.backend.persistence.repository.TaskRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** F8 : création, consultation et transitions des tâches demandées par l'utilisateur. */
class TaskServiceTest {

    private static final String USER = "user-a";
    private static final UUID ID = UUID.randomUUID();

    private final TaskRepository repository = mock(TaskRepository.class);
    private final TaskHandler handler = new TaskHandler() {
        @Override
        public String type() {
            return "summary";
        }

        @Override
        public tools.jackson.databind.JsonNode run(Task task, String userToken) {
            return null;
        }
    };
    private final TaskService service = new TaskService(repository, List.of(handler));

    @Test
    void submit_queuesTheTaskWithATruncatedTitle() {
        var input = JsonMapper.builder().build().readTree("{\"a\":1}");

        var task = service.submit(USER, "conv-1", "summary", "t".repeat(300), input);

        verify(repository).insert(task);
        assertEquals(TaskStatus.QUEUED, task.status());
        assertEquals(255, task.title().length());
        assertEquals("conv-1", task.conversationId());
        assertEquals(input, task.input());
        assertEquals(0, task.attempt());
        assertNotNull(task.createdAt());
        assertSame(handler, service.handler("summary").orElseThrow());
        assertTrue(service.handler("other").isEmpty());
    }

    @Test
    void submit_rejectsAnUnknownType() {
        assertThrows(IllegalArgumentException.class, () -> service.submit(USER, null, "other", "t", null));
        verify(repository, never()).insert(any());
    }

    @Test
    void get_returns404WhenTheTaskIsNotTheUsers() {
        when(repository.find(USER, ID)).thenReturn(Optional.empty());

        var e = assertThrows(TaskException.class, () -> service.get(USER, ID));

        assertEquals(HttpStatus.NOT_FOUND, e.getStatus());
        assertEquals("TASK_NOT_FOUND", e.getMessage());
    }

    @Test
    void cancelAndRetry_returnTheTask_or409WithItsStatus() {
        when(repository.cancel(eq(USER), eq(ID), any())).thenReturn(true, false);
        when(repository.requeue(USER, ID)).thenReturn(false);
        when(repository.find(USER, ID)).thenReturn(Optional.of(task(TaskStatus.CANCELLED)));

        assertEquals(TaskStatus.CANCELLED, service.cancel(USER, ID).status());
        var conflict = assertThrows(TaskException.class, () -> service.cancel(USER, ID));
        assertEquals(HttpStatus.CONFLICT, conflict.getStatus());
        assertEquals("TASK_CANCELLED", conflict.getMessage());
        assertEquals("TASK_CANCELLED", assertThrows(TaskException.class, () -> service.retry(USER, ID, "Bearer t")).getMessage());
        assertNull(service.userToken(ID));
    }

    @Test
    void theUserToken_isKeptInMemoryFromSubmitOrRetry_untilCancelled() {
        var withToken = service.submit(USER, "conv-1", "summary", "t", null, "Bearer a");
        var withoutToken = service.submit(USER, "conv-1", "summary", "t", null);
        assertEquals("Bearer a", service.userToken(withToken.id()));
        assertNull(service.userToken(withoutToken.id()));

        when(repository.requeue(USER, ID)).thenReturn(true);
        when(repository.cancel(eq(USER), eq(ID), any())).thenReturn(true);
        when(repository.find(USER, ID)).thenReturn(Optional.of(task(TaskStatus.QUEUED)));
        service.retry(USER, ID, "Bearer b");
        assertEquals("Bearer b", service.userToken(ID));
        service.cancel(USER, ID);
        assertNull(service.userToken(ID));

        service.forgetUserToken(withToken.id());
        assertNull(service.userToken(withToken.id()));
    }

    @Test
    void markSeen_listAndDeleteDelegateToTheRepository() {
        when(repository.find(USER, ID)).thenReturn(Optional.of(task(TaskStatus.SUCCEEDED)));
        when(repository.findByUser(USER, true)).thenReturn(List.of());

        service.markSeen(USER, ID);
        service.deleteByConversation(USER, "conv-1");

        verify(repository).markSeen(eq(USER), eq(ID), any());
        verify(repository).deleteByConversation(USER, "conv-1");
        assertEquals(List.of(), service.list(USER, true));
    }

    static Task task(TaskStatus status) {
        return new Task(ID, USER, null, "summary", "Résumé", status, null, null, null, 1, Instant.EPOCH, null, null, null);
    }
}
