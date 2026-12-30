package zas.admin.zec.backend.actions.converse;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import reactor.core.publisher.Flux;
import reactor.util.context.ContextView;
import zas.admin.zec.backend.actions.authorize.UserService;
import zas.admin.zec.backend.config.ExceptionsHandler;
import zas.admin.zec.backend.config.properties.ConversationStreamProperties;
import zas.admin.zec.backend.config.security.DossierAccess;
import zas.admin.zec.backend.config.security.UserToken;
import zas.admin.zec.backend.tools.SecurityLogging;
import zas.admin.zec.backend.tools.ToolApprovalService.DecisionOutcome;
import zas.admin.zec.backend.tools.ToolApprovalService.Verdict;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** F3b : endpoint Stop et refus (409) d'une génération, renvoyés avant l'ouverture du flux SSE ; T6 : reprise du flux. */
class ConversationControllerGenerationTest {

    private static final String USER = "user";
    private static final ConversationStreamProperties STREAM = new ConversationStreamProperties(Duration.ofSeconds(15));

    private final UserService userService = mock(UserService.class);
    private final ConversationService conversationService = mock(ConversationService.class);
    private final TestingAuthenticationToken authentication = new TestingAuthenticationToken("jdoe", null);
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        when(userService.getUuid("jdoe")).thenReturn(USER);
        mockMvc = MockMvcBuilders
                .standaloneSetup(new ConversationController(userService, conversationService, mock(SecurityLogging.class), STREAM))
                .setControllerAdvice(new ExceptionsHandler())
                .build();
    }

    @Test
    @DisplayName("Stop d'une génération en cours : 202")
    void stop_accepted() throws Exception {
        when(conversationService.stopGeneration(USER, "conv", "m1")).thenReturn(true);

        mockMvc.perform(post("/api/conversations/conv/generations/m1/stop").principal(authentication))
                .andExpect(status().isAccepted());
    }

    @Test
    @DisplayName("Stop d'une génération inconnue ou terminée : 404")
    void stop_unknown() throws Exception {
        mockMvc.perform(post("/api/conversations/conv/generations/m1/stop").principal(authentication))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("T1 : approbation d'un appel de tool : 204")
    void approval_approved() throws Exception {
        when(conversationService.decideToolApproval(USER, "conv", "appr-1", Verdict.APPROVE, null))
                .thenReturn(DecisionOutcome.RECORDED);

        mockMvc.perform(post("/api/conversations/conv/approvals/appr-1").principal(authentication)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"APPROVE\"}"))
                .andExpect(status().isNoContent());
    }

    @Test
    @DisplayName("T1 : refus d'un appel de tool : 204")
    void approval_rejected() throws Exception {
        when(conversationService.decideToolApproval(USER, "conv", "appr-1", Verdict.REJECT, null))
                .thenReturn(DecisionOutcome.RECORDED);

        mockMvc.perform(post("/api/conversations/conv/approvals/appr-1").principal(authentication)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"REJECT\"}"))
                .andExpect(status().isNoContent());
    }

    @Test
    @DisplayName("F9a : autorisation pour la conversation : 204")
    void approval_approvedForTheConversation() throws Exception {
        when(conversationService.decideToolApproval(USER, "conv", "appr-1", Verdict.APPROVE_FOR_CONVERSATION, null))
                .thenReturn(DecisionOutcome.RECORDED);

        mockMvc.perform(post("/api/conversations/conv/approvals/appr-1").principal(authentication)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"APPROVE_FOR_CONVERSATION\"}"))
                .andExpect(status().isNoContent());
    }

    @Test
    @DisplayName("F9a : autorisation pour la conversation d'un tool qui ne s'y prête pas : 400")
    void approval_notGrantableForTheConversation() throws Exception {
        when(conversationService.decideToolApproval(USER, "conv", "appr-1", Verdict.APPROVE_FOR_CONVERSATION, null))
                .thenReturn(DecisionOutcome.NOT_GRANTABLE);

        mockMvc.perform(post("/api/conversations/conv/approvals/appr-1").principal(authentication)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"APPROVE_FOR_CONVERSATION\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("F25b : approbation avec les arguments modifiés par l'utilisateur : 204")
    void approval_approvedWithEditedArguments() throws Exception {
        when(conversationService.decideToolApproval(USER, "conv", "appr-1", Verdict.APPROVE,
                Map.of("subject", "Objet corrigé", "to", List.of("anne.dupont@zas.admin.ch"))))
                .thenReturn(DecisionOutcome.RECORDED);

        mockMvc.perform(post("/api/conversations/conv/approvals/appr-1").principal(authentication)
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"decision":"APPROVE","arguments":{"subject":"Objet corrigé",\
                                "to":["anne.dupont@zas.admin.ch"]}}"""))
                .andExpect(status().isNoContent());
    }

    @Test
    @DisplayName("F25b : arguments modifiés refusés (tool non modifiable ou refus) : 400")
    void approval_notEditable() throws Exception {
        when(conversationService.decideToolApproval(USER, "conv", "appr-1", Verdict.REJECT, Map.of("subject", "x")))
                .thenReturn(DecisionOutcome.NOT_EDITABLE);

        mockMvc.perform(post("/api/conversations/conv/approvals/appr-1").principal(authentication)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"REJECT\",\"arguments\":{\"subject\":\"x\"}}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("T1 : demande inconnue, tranchée ou d'un autre utilisateur : 404")
    void approval_unknown() throws Exception {
        when(conversationService.decideToolApproval(USER, "conv", "appr-1", Verdict.APPROVE, null))
                .thenReturn(DecisionOutcome.UNKNOWN);
        mockMvc.perform(post("/api/conversations/conv/approvals/appr-1").principal(authentication)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"APPROVE\"}"))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("T1 : décision absente : 400")
    void approval_missingDecision() throws Exception {
        mockMvc.perform(post("/api/conversations/conv/approvals/appr-1").principal(authentication)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("T2 : le jeton Blue de l'utilisateur est transmis à la génération dans le contexte Reactor")
    void askQuestion_putsUserTokenInReactorContext() {
        when(conversationService.streamAnswer(any(), eq(USER), any())).thenReturn(Flux.empty());
        var jwt = Jwt.withTokenValue("jwt-value").header("alg", "none").claim("sub", "jdoe").build();
        var controller = new ConversationController(userService, conversationService, mock(SecurityLogging.class), STREAM);

        controller.askQuestion(new Question("Question ?", null, null, null, null, "conv", true, null),
                new JwtAuthenticationToken(jwt)).blockLast();

        var context = ArgumentCaptor.forClass(ContextView.class);
        verify(conversationService).streamAnswer(any(), eq(USER), context.capture());
        assertTrue(context.getValue().<String>get(UserToken.CONTEXT_KEY).contains("jwt-value"));
        assertFalse(context.getValue().<Boolean>get(DossierAccess.CONTEXT_KEY));
    }

    @Test
    @DisplayName("T6 : reprise du flux après Last-Event-ID, événements numérotés")
    void resume_streamsEventsAfterLastEventId() throws Exception {
        when(conversationService.resumeAnswer(USER, "conv", "m1", 4)).thenReturn(Optional.of(Flux.just(
                new GenerationRegistry.Event(5, ChatStreamEvent.done("m1", false)))));

        var result = mockMvc.perform(get("/api/conversations/conv/generations/m1/events")
                        .header("Last-Event-ID", "4")
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .principal(authentication))
                .andExpect(request().asyncStarted())
                .andReturn();

        String body = mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(body.contains("id:5\nevent:done"), body);
    }

    @Test
    @DisplayName("T6 : reprise sans Last-Event-ID : depuis le premier événement")
    void resume_withoutLastEventId_startsFromTheBeginning() throws Exception {
        when(conversationService.resumeAnswer(USER, "conv", "m1", -1)).thenReturn(Optional.of(Flux.empty()));

        mockMvc.perform(get("/api/conversations/conv/generations/m1/events")
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .principal(authentication))
                .andExpect(request().asyncStarted());

        verify(conversationService).resumeAnswer(USER, "conv", "m1", -1);
    }

    @Test
    @DisplayName("T6 : reprise d'une génération inconnue, terminée ou d'un autre utilisateur : 404")
    void resume_unknown() throws Exception {
        when(conversationService.resumeAnswer(USER, "conv", "m1", -1)).thenReturn(Optional.empty());

        mockMvc.perform(get("/api/conversations/conv/generations/m1/events")
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .principal(authentication))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("génération refusée : 409 JSON avec le code, malgré Accept: text/event-stream")
    void askQuestion_conflict_returnsJson409() throws Exception {
        when(conversationService.streamAnswer(any(), eq(USER), any())).thenThrow(
                new ConversationConflictException(ConversationConflictException.TURN_NOT_REPLACEABLE));

        mockMvc.perform(multipart("/api/conversations")
                        .param("query", "Question ?")
                        .param("conversationId", "conv")
                        .param("replaceMessageId", "a1")
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .principal(authentication))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.MESSAGE").value(ConversationConflictException.TURN_NOT_REPLACEABLE));
    }
}
