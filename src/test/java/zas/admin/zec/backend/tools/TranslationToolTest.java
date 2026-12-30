package zas.admin.zec.backend.tools;

import ch.admin.zas.jweb.zia.client.TranslationClient;
import ch.admin.zas.jweb.zia.exception.ZiaAuthenticationException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.beans.factory.ObjectProvider;
import reactor.core.publisher.Sinks;
import tools.jackson.databind.JsonNode;
import zas.admin.zec.backend.actions.task.Task;
import zas.admin.zec.backend.actions.task.TaskService;
import zas.admin.zec.backend.actions.translate.PlainTextTranslator;
import zas.admin.zec.backend.actions.translate.PlainTextTranslator.Translation;
import zas.admin.zec.backend.actions.translate.TranslationTaskHandler;
import zas.admin.zec.backend.persistence.entity.AttachmentEntity;
import zas.admin.zec.backend.persistence.repository.AttachmentRepository;
import zas.admin.zec.backend.rag.token.Token;
import zas.admin.zec.backend.rag.token.TranslationToken;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** Tools de traduction (F7) : texte traduit directement, pièce jointe traduite en tâche de fond. */
class TranslationToolTest {

    private final TranslationClient client = mock(TranslationClient.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<TranslationClient> provider = mock(ObjectProvider.class);
    private final PlainTextTranslator translator = mock(PlainTextTranslator.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<PlainTextTranslator> translatorProvider = mock(ObjectProvider.class);
    private final AttachmentRepository repository = mock(AttachmentRepository.class);
    private final TaskService taskService = mock(TaskService.class);
    private final TranslationTool tool = new TranslationTool(provider, translatorProvider, repository, taskService);

    TranslationToolTest() {
        when(provider.getIfAvailable()).thenReturn(client);
        when(translatorProvider.getIfAvailable()).thenReturn(translator);
    }

    private static ToolContext context(String token) {
        Map<String, Object> context = new HashMap<>();
        context.put(ToolContextKeys.CTX_CONVERSATION_ID, "conv");
        context.put(ToolContextKeys.CTX_USER_ID, "user");
        if (token != null) {
            context.put(ToolContextKeys.CTX_USER_TOKEN, token);
        }
        return new ToolContext(context);
    }

    private static AttachmentEntity attachment(long id, String filename) {
        var entity = new AttachmentEntity();
        entity.setId(id);
        entity.setFilename(filename);
        return entity;
    }

    @Test
    void availableOnlyWhenTheClientIsConfigured() {
        assertTrue(tool.available());
        when(provider.getIfAvailable()).thenReturn(null);
        assertFalse(tool.available());
    }

    @Test
    void translateTextReturnsTheTranslationOfTheService() {
        when(translator.translate("Bonjour", "de", "Bearer t")).thenReturn(new Translation("Hallo", Map.of()));

        assertEquals("Hallo", tool.translateText("Bonjour", " DE ", context("Bearer t")));
    }

    @Test
    void translateTextSendsTheTranslationToTheStreamOnlyOnSuccess() {
        Sinks.Many<Token> sink = Sinks.many().unicast().onBackpressureBuffer();
        var context = new ToolContext(Map.of(ToolContextKeys.CTX_USER_TOKEN, "Bearer t",
                ToolContextKeys.CTX_STATUS_SINK, sink));
        var metadata = Map.<String, Object>of("model", "Qwen3", "promptVersion", "a1b2c3d4", "targetLanguage", "de");
        when(translator.translate("Bonjour", "de", "Bearer t"))
                .thenReturn(new Translation("Hallo", metadata), new Translation("Hallo", Map.of()), null);

        tool.translateText("Bonjour", "de", context);
        tool.translateText("Bonjour", "de", context);
        tool.translateText("Bonjour", "de", context);
        sink.tryEmitComplete();

        // Métadonnées de zia-translation, sinon (ancienne version du service) la langue cible demandée.
        var tokens = sink.asFlux().collectList().block();
        assertEquals(List.of(new TranslationToken("Bonjour", "Hallo", metadata),
                new TranslationToken("Bonjour", "Hallo", Map.of("targetLanguage", "de"))), tokens);
        assertEquals("", tokens.getFirst().content(), "le jeton n'ajoute rien au texte de la réponse");
        assertEquals(Map.of(), tokens.getFirst().metadata());
    }

    @Test
    void translateTextExplainsWhyNothingWasTranslated() {
        assertEquals(TranslationTool.UNSUPPORTED_LANGUAGE.formatted("es"),
                tool.translateText("Bonjour", "es", context("Bearer t")));
        assertEquals(TranslationTool.FAILED.formatted("texte vide."), tool.translateText(" ", "de", context("Bearer t")));
        assertEquals(TranslationTool.FAILED.formatted("service de traduction indisponible."),
                tool.translateText("Bonjour", "de", context(null)));
        assertEquals(TranslationTool.FAILED.formatted("service de traduction indisponible."),
                tool.translateText("Bonjour", "de", null));
        verifyNoInteractions(translator);

        when(translator.translate(anyString(), anyString(), anyString())).thenReturn(null);
        assertEquals(TranslationTool.FAILED.formatted("réponse vide du service de traduction."),
                tool.translateText("Bonjour", "de", context("Bearer t")));

        when(translator.translate(anyString(), anyString(), anyString()))
                .thenThrow(new ZiaAuthenticationException("expiré"));
        assertEquals(TranslationTool.FAILED.formatted("Votre session a expiré : relancez la traduction."),
                tool.translateText("Bonjour", "de", context("Bearer t")));
    }

    @Test
    void exhaustedBudgetStopsBothTools() {
        var context = context("Bearer t");
        var map = new HashMap<>(context.getContext());
        map.put(ToolContextKeys.CTX_TOOL_CALL_BUDGET, new AtomicInteger(0));
        var exhausted = new ToolContext(map);

        assertEquals(ToolCallBudget.EXHAUSTED_MESSAGE, tool.translateText("Bonjour", "de", exhausted));
        assertEquals(ToolCallBudget.EXHAUSTED_MESSAGE, tool.translateFile(null, "de", null, exhausted));
        verifyNoInteractions(client, repository, taskService);
    }

    @Test
    void translateFileSubmitsATaskWithTheUserToken() {
        when(repository.findAllByConversationIdAndUserId("conv", "user"))
                .thenReturn(List.of(attachment(1, "notes.png"), attachment(7, "Rapport.pdf")));
        var task = mock(Task.class);
        when(task.id()).thenReturn(UUID.randomUUID());
        when(taskService.submit(eq("user"), eq("conv"), eq(TranslationTaskHandler.TYPE), anyString(), any(), anyString()))
                .thenReturn(task);

        String result = tool.translateFile("rapport", "it", null, context("Bearer t"));

        var input = ArgumentCaptor.forClass(JsonNode.class);
        verify(taskService).submit(eq("user"), eq("conv"), eq(TranslationTaskHandler.TYPE),
                eq("Traduction de « Rapport.pdf » (IT)"), input.capture(), eq("Bearer t"));
        assertEquals(7, input.getValue().get("attachmentId").asLong());
        assertEquals("it", input.getValue().get("targetLanguage").asString());
        assertEquals(TranslationTaskHandler.FORMAT_PDF, input.getValue().get("format").asString());
        assertTrue(result.startsWith("Traduction de « Rapport.pdf » (it, pdf) lancée en tâche de fond."), result);
    }

    @Test
    void translateFileCanProduceMarkdownFromTheOnlyAttachment() {
        when(repository.findAllByConversationIdAndUserId("conv", "user")).thenReturn(List.of(attachment(3, "a.pdf")));
        var task = mock(Task.class);
        when(taskService.submit(anyString(), anyString(), anyString(), anyString(), any(), anyString())).thenReturn(task);

        tool.translateFile(null, "fr", "Markdown", context("Bearer t"));

        var input = ArgumentCaptor.forClass(JsonNode.class);
        verify(taskService).submit(anyString(), anyString(), anyString(), anyString(), input.capture(), anyString());
        assertEquals(TranslationTaskHandler.FORMAT_MARKDOWN, input.getValue().get("format").asString());
    }

    @Test
    void translateFileExplainsWhyNoTaskWasSubmitted() {
        assertEquals(TranslationTool.UNSUPPORTED_LANGUAGE.formatted("null"), tool.translateFile(null, null, null,
                context("Bearer t")));
        assertEquals(TranslationTool.CONTEXT_MISSING, tool.translateFile(null, "de", null, null));
        assertEquals(TranslationTool.FAILED.formatted("service de traduction indisponible."),
                tool.translateFile(null, "de", null, context(" ")));
        when(provider.getIfAvailable()).thenReturn(null);
        assertEquals(TranslationTool.FAILED.formatted("service de traduction indisponible."),
                tool.translateFile(null, "de", null, context("Bearer t")));
        when(provider.getIfAvailable()).thenReturn(client);
        when(repository.findAllByConversationIdAndUserId("conv", "user")).thenReturn(List.of());
        assertEquals("Aucune pièce jointe n'est attachée à cette conversation.",
                tool.translateFile(null, "de", null, context("Bearer t")));
        verifyNoInteractions(taskService);
    }
}
