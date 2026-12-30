package zas.admin.zec.backend.actions.analyze;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import zas.admin.zec.backend.actions.analyze.model.FeedbackReportConfig;
import zas.admin.zec.backend.config.ExceptionsHandler;
import zas.admin.zec.backend.persistence.entity.FeedbackCategory;
import zas.admin.zec.backend.persistence.entity.FeedbackStatus;
import zas.admin.zec.backend.persistence.entity.FeedbackType;

import java.time.Instant;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class FeedbackKPIControllerTest {

    private final FeedbackQueryService queryService = mock(FeedbackQueryService.class);
    private final FeedbackReportConfigService configService = mock(FeedbackReportConfigService.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new FeedbackKPIController(queryService, configService))
                .setControllerAdvice(new ExceptionsHandler())
                .build();
    }

    @Test
    void stats_passesRange() throws Exception {
        when(queryService.stats("7d", FeedbackType.ANSWER)).thenReturn(new FeedbackDTO.Stats(4, 3, 1, 0.75, List.of(), List.of(), List.of(), List.of()));

        mvc.perform(get("/api/feedback/stats").param("range", "7d"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.positiveRate").value(0.75));
    }

    @Test
    void messages_convertsFilters() throws Exception {
        when(queryService.listMessages("30d", true, FeedbackStatus.NEW, FeedbackCategory.WRONG_ANSWER, FeedbackType.ANSWER)).thenReturn(List.of(message()));

        mvc.perform(get("/api/feedback/messages").param("range", "30d").param("includeDetails", "true")
                        .param("status", "NEW").param("category", "WRONG_ANSWER"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].messageUuid").value("m1"))
                .andExpect(jsonPath("$[0].segmentOffset").value(3));
    }

    @Test
    void messages_defaultsWithoutFilters() throws Exception {
        mvc.perform(get("/api/feedback/messages")).andExpect(status().isOk());

        verify(queryService).listMessages(null, false, null, null, FeedbackType.ANSWER);
    }

    @Test
    void translationType_isPassedToStatsAndMessages() throws Exception {
        when(queryService.stats(null, FeedbackType.TRANSLATION)).thenReturn(new FeedbackDTO.Stats(0, 0, 0, 0, List.of(), List.of(), List.of(), List.of()));

        mvc.perform(get("/api/feedback/stats").param("type", "TRANSLATION")).andExpect(status().isOk());
        mvc.perform(get("/api/feedback/messages").param("type", "TRANSLATION")).andExpect(status().isOk());

        verify(queryService).listMessages(null, false, null, null, FeedbackType.TRANSLATION);
    }

    @Test
    void sources_convertsFilters() throws Exception {
        mvc.perform(get("/api/feedback/sources").param("status", "TREATED")).andExpect(status().isOk());

        verify(queryService).listSources(null, FeedbackStatus.TREATED, null);
    }

    @Test
    void updateStatuses_delegateToService() throws Exception {
        when(queryService.updateMessageFeedbackStatus(1L, FeedbackStatus.OBSOLETE)).thenReturn(message());

        mvc.perform(patch("/api/feedback/messages/1/status").contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"OBSOLETE\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(1));
        mvc.perform(patch("/api/feedback/sources/2/status").contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"TREATED\"}"))
                .andExpect(status().isOk());

        verify(queryService).updateSourceFeedbackStatus(2L, FeedbackStatus.TREATED);
    }

    @Test
    void bulkStatusUpdates_return204AndDelegateToService() throws Exception {
        mvc.perform(patch("/api/feedback/messages/status").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ids\":[1,2],\"status\":\"TREATED\"}"))
                .andExpect(status().isNoContent());
        mvc.perform(patch("/api/feedback/sources/status").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ids\":[3],\"status\":\"OBSOLETE\"}"))
                .andExpect(status().isNoContent());

        verify(queryService).updateMessageFeedbackStatuses(List.of(1L, 2L), FeedbackStatus.TREATED);
        verify(queryService).updateSourceFeedbackStatuses(List.of(3L), FeedbackStatus.OBSOLETE);
    }

    @Test
    void bulkStatusUpdate_invalidBody_returns400WithoutUpdate() throws Exception {
        for (var body : List.of("{\"ids\":[],\"status\":\"TREATED\"}", "{\"status\":\"TREATED\"}",
                "{\"ids\":[1]}", "{\"ids\":[null],\"status\":\"TREATED\"}")) {
            mvc.perform(patch("/api/feedback/messages/status").contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest());
        }
        var tooMany = LongStream.rangeClosed(1, 501).mapToObj(Long::toString).collect(Collectors.joining(","));
        mvc.perform(patch("/api/feedback/sources/status").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ids\":[" + tooMany + "],\"status\":\"TREATED\"}"))
                .andExpect(status().isBadRequest());

        verify(queryService, never()).updateMessageFeedbackStatuses(any(), any());
        verify(queryService, never()).updateSourceFeedbackStatuses(any(), any());
    }

    @Test
    void bulkStatusUpdate_unknownId_propagatesLikeTheSingleUpdate() {
        doThrow(new IllegalArgumentException("Feedbacks de message introuvables : [9]"))
                .when(queryService).updateMessageFeedbackStatuses(List.of(9L), FeedbackStatus.TREATED);

        // Aucun handler pour IllegalArgumentException (comme PATCH /messages/{id}/status) : erreur serveur de Spring Boot.
        assertThatThrownBy(() -> mvc.perform(patch("/api/feedback/messages/status").contentType(MediaType.APPLICATION_JSON)
                .content("{\"ids\":[9],\"status\":\"TREATED\"}")))
                .hasRootCauseInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void newCount_returnsCountsByKind() throws Exception {
        when(queryService.newCounts()).thenReturn(new FeedbackDTO.NewCounts(1, 2, 3, 4, 10));

        mvc.perform(get("/api/feedback/new-count"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answers").value(1))
                .andExpect(jsonPath("$.passages").value(2))
                .andExpect(jsonPath("$.translations").value(3))
                .andExpect(jsonPath("$.sources").value(4))
                .andExpect(jsonPath("$.total").value(10));
    }

    @Test
    void reportConfig_getAndValidUpdate() throws Exception {
        var config = new FeedbackReportConfig(true, "0 0 8 * * MON", "Europe/Zurich", List.of("a@zas.ch"), 7);
        when(configService.get()).thenReturn(config);
        when(configService.update(config)).thenReturn(config);

        mvc.perform(get("/api/feedback/report-config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recipients[0]").value("a@zas.ch"));
        mvc.perform(put("/api/feedback/report-config").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"cronExpression\":\"0 0 8 * * MON\",\"zoneId\":\"Europe/Zurich\",\"recipients\":[\"a@zas.ch\"],\"lookbackDays\":7}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lookbackDays").value(7));
    }

    @Test
    void reportConfig_invalidCron_returns400WithoutUpdate() throws Exception {
        mvc.perform(put("/api/feedback/report-config").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"cronExpression\":\"tous les lundis\",\"zoneId\":\"Europe/Zurich\",\"recipients\":[\"a@zas.ch\"],\"lookbackDays\":7}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.MESSAGE").value("L'expression cron est invalide"));
        verify(configService, never()).update(any());
    }

    private static FeedbackDTO.MessageFeedback message() {
        return new FeedbackDTO.MessageFeedback(1L, "u1", "c1", "m1", 1, null, Instant.parse("2024-01-01T10:00:00Z"),
                null, null, List.of(), FeedbackStatus.NEW, FeedbackCategory.WRONG_ANSWER,
                FeedbackType.ANSWER, null, null, 3, null, null, null, null, null, null, null);
    }
}
