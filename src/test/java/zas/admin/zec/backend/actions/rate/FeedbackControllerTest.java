package zas.admin.zec.backend.actions.rate;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import zas.admin.zec.backend.actions.authorize.UserService;
import zas.admin.zec.backend.persistence.entity.FeedbackCategory;
import zas.admin.zec.backend.persistence.entity.TranslationErrorType;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class FeedbackControllerTest {

    private final UserService userService = mock(UserService.class);
    private final FeedbackService feedbackService = mock(FeedbackService.class);
    private final TestingAuthenticationToken principal = new TestingAuthenticationToken("jdoe", null);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        when(userService.getUuid("jdoe")).thenReturn("uuid-1");
        mvc = MockMvcBuilders.standaloneSetup(new FeedbackController(userService, feedbackService)).build();
    }

    @Test
    void answerFeedback_isStoredForTheUserUuid() throws Exception {
        mvc.perform(post("/api/conversations/feedbacks").param("type", "answer").principal(principal)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"conversationId\":\"c1\",\"messageId\":\"m1\",\"isPositive\":false,\"comment\":\"faux\",\"category\":\"WRONG_ANSWER\"}"))
                .andExpect(status().isOk());

        verify(feedbackService).sendFeedback("uuid-1",
                new Feedback("c1", "m1", false, "faux", null, null, FeedbackCategory.WRONG_ANSWER, null, null, null));
    }

    @Test
    void sourceFeedback_isRoutedByTypeParameter() throws Exception {
        mvc.perform(post("/api/conversations/feedbacks").param("type", "source").principal(principal)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"conversationId\":\"c1\",\"messageId\":\"m1\",\"documentId\":\"d1\",\"isPositive\":true}"))
                .andExpect(status().isOk());

        verify(feedbackService).sendFeedback("uuid-1",
                new SourceFeedback("c1", "m1", "d1", true, null, null, null, null));
    }

    @Test
    void getSourceFeedbacks_returnsFeedbacksOfTheUser() throws Exception {
        when(feedbackService.getFeedbacks("uuid-1", "c1", "m1"))
                .thenReturn(List.of(new SourceFeedback("c1", "m1", "d1", true, null, null, null, null)));

        mvc.perform(get("/api/conversations/feedbacks").param("type", "source")
                        .param("conversationId", "c1").param("messageId", "m1").principal(principal))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].documentId").value("d1"));
    }

    @Test
    void unknownType_isNotMapped() throws Exception {
        mvc.perform(post("/api/conversations/feedbacks").param("type", "other").principal(principal)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().is4xxClientError());
    }

    @Test
    void translationFeedback_isRoutedByTypeParameter() throws Exception {
        mvc.perform(post("/api/conversations/feedbacks").param("type", "translation").principal(principal)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"conversationId\":\"c1\",\"messageId\":\"m1\",\"translationIndex\":1,\"isPositive\":false,"
                                + "\"segment\":\"impuissance\",\"errorType\":\"TERMINOLOGY\",\"correction\":\"impotent\"}"))
                .andExpect(status().isOk());

        verify(feedbackService).sendFeedback("uuid-1", new TranslationFeedback("c1", "m1", 1, false, "impuissance",
                null, null, TranslationErrorType.TERMINOLOGY, "impotent", null));
    }

    @Test
    void translationError_withoutErrorType_isRejected() throws Exception {
        mvc.perform(post("/api/conversations/feedbacks").param("type", "translation").principal(principal)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"conversationId\":\"c1\",\"messageId\":\"m1\",\"isPositive\":false,\"segment\":\"x\"}"))
                .andExpect(status().isBadRequest());

        verify(feedbackService, never()).sendFeedback(eq("uuid-1"), any(TranslationFeedback.class));
    }

    @Test
    void translationFeedback_onAMessageWithoutTranslation_is404() throws Exception {
        doThrow(new TranslationNotFoundException("c1", "m1")).when(feedbackService)
                .sendFeedback(eq("uuid-1"), any(TranslationFeedback.class));

        mvc.perform(post("/api/conversations/feedbacks").param("type", "translation").principal(principal)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"conversationId\":\"c1\",\"messageId\":\"m1\",\"isPositive\":true}"))
                .andExpect(status().isNotFound());
    }
}
