package zas.admin.zec.backend.actions.task;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;
import zas.admin.zec.backend.actions.authorize.UserService;
import zas.admin.zec.backend.config.ExceptionsHandler;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** F8 : contrat HTTP de « Mes tâches ». */
class TaskControllerTest {

    private static final UUID ID = UUID.randomUUID();

    private final UserService userService = mock(UserService.class);
    private final TaskService service = mock(TaskService.class);
    private final JwtAuthenticationToken principal = new JwtAuthenticationToken(Jwt.withTokenValue("tok")
            .header("alg", "none").subject("jdoe").build());
    private final Task done = new Task(ID, "user-a", "conv-1", "summary", "Résumé du dossier", TaskStatus.SUCCEEDED,
            JsonMapper.builder().build().readTree("{\"secret\":1}"),
            JsonMapper.builder().build().readTree("{\"summary\":\"ok\"}"), null, 1,
            Instant.parse("2026-01-01T10:00:00Z"), Instant.parse("2026-01-01T10:00:01Z"),
            Instant.parse("2026-01-01T10:00:05Z"), null);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        when(userService.getUuid("jdoe")).thenReturn("user-a");
        mvc = MockMvcBuilders.standaloneSetup(new TaskController(userService, service))
                .setControllerAdvice(new ExceptionsHandler())
                .build();
    }

    @Test
    void list_returnsTheTasksWithoutResultNorInput() throws Exception {
        when(service.list("user-a", false)).thenReturn(List.of(done));
        when(service.list("user-a", true)).thenReturn(List.of());

        mvc.perform(get("/api/tasks").principal(principal))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$[0].id").value(ID.toString()))
                .andExpect(jsonPath("$[0].type").value("summary"))
                .andExpect(jsonPath("$[0].title").value("Résumé du dossier"))
                .andExpect(jsonPath("$[0].status").value("SUCCEEDED"))
                .andExpect(jsonPath("$[0].conversationId").value("conv-1"))
                .andExpect(jsonPath("$[0].seen").value(false))
                .andExpect(jsonPath("$[0].finishedAt").exists())
                .andExpect(jsonPath("$[0].result").doesNotExist())
                .andExpect(jsonPath("$[0].input").doesNotExist())
                .andExpect(jsonPath("$[0].userId").doesNotExist())
                .andExpect(jsonPath("$[0].error").doesNotExist());
        mvc.perform(get("/api/tasks").param("unseen", "true").principal(principal))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void get_returnsTheResult_or404() throws Exception {
        when(service.get("user-a", ID)).thenReturn(done);
        var unknown = UUID.randomUUID();
        when(service.get("user-a", unknown)).thenThrow(TaskException.notFound());

        mvc.perform(get("/api/tasks/{id}", ID).principal(principal))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.result.summary").value("ok"))
                .andExpect(jsonPath("$.input").doesNotExist());
        mvc.perform(get("/api/tasks/{id}", unknown).principal(principal))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.MESSAGE").value("TASK_NOT_FOUND"));
    }

    @Test
    void cancelAndRetry_returnTheTask_or409() throws Exception {
        var queued = new Task(ID, "user-a", null, "summary", "Résumé", TaskStatus.QUEUED, null, null, null, 1,
                Instant.EPOCH, null, null, null);
        // La relance transmet le jeton de sa requête : la tâche peut agir au nom de l'utilisateur (F7).
        when(service.retry("user-a", ID, "Bearer tok")).thenReturn(queued);
        when(service.cancel("user-a", ID)).thenThrow(TaskException.conflict(TaskStatus.SUCCEEDED));

        mvc.perform(post("/api/tasks/{id}/retry", ID).principal(principal))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("QUEUED"))
                .andExpect(jsonPath("$.conversationId").doesNotExist());
        mvc.perform(post("/api/tasks/{id}/cancel", ID).principal(principal))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.MESSAGE").value("TASK_SUCCEEDED"));
    }

    @Test
    void markSeen_returns204() throws Exception {
        mvc.perform(post("/api/tasks/{id}/seen", ID).principal(principal))
                .andExpect(status().isNoContent());

        verify(service).markSeen("user-a", ID);
    }
}
