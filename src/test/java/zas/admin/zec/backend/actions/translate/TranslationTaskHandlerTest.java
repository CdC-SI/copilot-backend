package zas.admin.zec.backend.actions.translate;

import ch.admin.zas.jweb.zia.client.TranslationClient;
import ch.admin.zas.jweb.zia.exception.TranslationTimeoutException;
import ch.admin.zas.jweb.zia.model.translation.OutputFormat;
import ch.admin.zas.jweb.zia.model.translation.TranslatedDocument;
import ch.admin.zas.jweb.zia.model.translation.TranslationRequest;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import reactor.core.publisher.Mono;
import tools.jackson.databind.node.JsonNodeFactory;
import zas.admin.zec.backend.actions.converse.AttachmentStatus;
import zas.admin.zec.backend.actions.converse.AttachmentUploadedEvent;
import zas.admin.zec.backend.actions.task.Task;
import zas.admin.zec.backend.actions.task.TaskFailedException;
import zas.admin.zec.backend.actions.task.TaskStatus;
import zas.admin.zec.backend.config.properties.AttachmentOcrProperties;
import zas.admin.zec.backend.persistence.entity.AttachmentEntity;
import zas.admin.zec.backend.persistence.repository.AttachmentRepository;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** Traduction d'une pièce jointe en tâche de fond (F7) : appel de zia-translation et ajout du fichier traduit. */
class TranslationTaskHandlerTest {

    private final TranslationClient client = mock(TranslationClient.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<TranslationClient> provider = mock(ObjectProvider.class);
    private final AttachmentRepository repository = mock(AttachmentRepository.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final AttachmentEntity source = new AttachmentEntity();

    TranslationTaskHandlerTest() {
        when(provider.getIfAvailable()).thenReturn(client);
        source.setId(5L);
        source.setFilename("rapport.pdf");
        source.setFileBytes(new byte[]{1, 2});
        when(repository.findByIdAndConversationIdAndUserId(5L, "conv", "user")).thenReturn(Optional.of(source));
        when(repository.save(any())).thenAnswer(invocation -> {
            AttachmentEntity entity = invocation.getArgument(0);
            entity.setId(9L);
            return entity;
        });
    }

    private TranslationTaskHandler handler(AttachmentOcrProperties.Engine engine) {
        return new TranslationTaskHandler(provider, repository,
                new TransactionTemplate(mock(PlatformTransactionManager.class)), events,
                new AttachmentOcrProperties(engine, 1000, Duration.ofSeconds(5), Duration.ofHours(1)));
    }

    private static Task task(String format) {
        var input = JsonNodeFactory.instance.objectNode().put("attachmentId", 5L).put("targetLanguage", "de")
                .put("format", format);
        return new Task(UUID.randomUUID(), "user", "conv", TranslationTaskHandler.TYPE, "t", TaskStatus.RUNNING, input,
                null, null, 1, Instant.now(), Instant.now(), null, null);
    }

    private static TranslatedDocument document(String content, MediaType type) {
        return new TranslatedDocument(UUID.randomUUID(), content.getBytes(StandardCharsets.UTF_8), type, "x");
    }

    private AttachmentEntity saved() {
        var captor = ArgumentCaptor.forClass(AttachmentEntity.class);
        verify(repository).save(captor.capture());
        return captor.getValue();
    }

    @Test
    void markdownTranslationIsAddedAsAProcessedAttachment() {
        when(client.translateAsync(eq(OutputFormat.MARKDOWN), any(TranslationRequest.class), eq("Bearer t")))
                .thenReturn(Mono.just(document("# Bericht", MediaType.TEXT_MARKDOWN)));

        var result = handler(AttachmentOcrProperties.Engine.PIPELINE).run(task("markdown"), "Bearer t");

        assertEquals(9, result.get("attachmentId").asLong());
        assertEquals("rapport (DE).md", result.get("filename").asString());
        var saved = saved();
        assertEquals("conv", saved.getConversationId());
        assertEquals("user", saved.getUserId());
        assertEquals(AttachmentStatus.PROCESSED, saved.getStatus());
        assertEquals("# Bericht", saved.getContent());
        assertEquals(9L, saved.getFileSize());
        assertNull(saved.getNextPollAt());
        verifyNoInteractions(events);
        var request = ArgumentCaptor.forClass(TranslationRequest.class);
        verify(client).translateAsync(eq(OutputFormat.MARKDOWN), request.capture(), eq("Bearer t"));
        assertEquals("de", request.getValue().targetLanguage());
    }

    @Test
    void pdfTranslationIsExtractedLikeAnUpload() {
        when(client.translateAsync(eq(OutputFormat.PDF), any(), any()))
                .thenReturn(Mono.just(document("%PDF", MediaType.APPLICATION_PDF)));

        var result = handler(AttachmentOcrProperties.Engine.PIPELINE).run(task("pdf"), "Bearer t");

        assertEquals("rapport (DE).pdf", result.get("filename").asString());
        var saved = saved();
        assertEquals(AttachmentStatus.PENDING, saved.getStatus());
        assertNull(saved.getContent());
        assertNotNull(saved.getNextPollAt());
        verify(events).publishEvent(new AttachmentUploadedEvent(9L, true));
    }

    @Test
    void pdfTranslationGoesToTheLlmOcrWithoutThePipeline() {
        when(client.translateAsync(any(), any(), any())).thenReturn(Mono.just(document("%PDF", MediaType.APPLICATION_PDF)));

        handler(AttachmentOcrProperties.Engine.LLM).run(task("pdf"), "Bearer t");

        assertNull(saved().getNextPollAt());
        verify(events).publishEvent(new AttachmentUploadedEvent(9L, false));
    }

    @Test
    void failuresEndTheTaskWithAUserMessage() {
        var handler = handler(AttachmentOcrProperties.Engine.PIPELINE);
        assertEquals(TranslationTaskHandler.TOKEN_MISSING,
                assertThrows(TaskFailedException.class, () -> handler.run(task("pdf"), null)).getMessage());

        when(repository.findByIdAndConversationIdAndUserId(5L, "conv", "user")).thenReturn(Optional.empty());
        assertEquals(TranslationTaskHandler.SOURCE_MISSING,
                assertThrows(TaskFailedException.class, () -> handler.run(task("pdf"), "Bearer t")).getMessage());

        when(repository.findByIdAndConversationIdAndUserId(5L, "conv", "user")).thenReturn(Optional.of(source));
        when(client.translateAsync(any(), any(), any())).thenReturn(Mono.empty());
        assertEquals(TranslationErrors.JOB_FAILED,
                assertThrows(TaskFailedException.class, () -> handler.run(task("pdf"), "Bearer t")).getMessage());

        when(client.translateAsync(any(), any(), any()))
                .thenReturn(Mono.error(new TranslationTimeoutException(UUID.randomUUID(), Duration.ofMinutes(30))));
        assertEquals(TranslationErrors.TIMEOUT,
                assertThrows(TaskFailedException.class, () -> handler.run(task("pdf"), "Bearer t")).getMessage());
        verify(repository, never()).save(any());

        when(provider.getIfAvailable()).thenReturn(null);
        assertEquals(TranslationTaskHandler.UNAVAILABLE,
                assertThrows(TaskFailedException.class, () -> handler.run(task("pdf"), "Bearer t")).getMessage());
    }

    @Test
    void typeAndTranslatedFilename() {
        assertEquals("translation", handler(AttachmentOcrProperties.Engine.LLM).type());
        assertEquals("scan (IT).pdf", TranslationTaskHandler.translatedFilename("scan.png", "it", OutputFormat.PDF));
        assertEquals("notes (FR).md", TranslationTaskHandler.translatedFilename("notes", "fr", OutputFormat.MARKDOWN));
        assertEquals(".env (EN).md", TranslationTaskHandler.translatedFilename(".env", "en", OutputFormat.MARKDOWN));
    }

    @Test
    void theTranslatedFilenameFitsTheColumn() {
        var name = TranslationTaskHandler.translatedFilename("a".repeat(251) + ".pdf", "de", OutputFormat.PDF);
        assertEquals(255, name.length());
        assertTrue(name.endsWith("a (DE).pdf"), name);

        // Un caractère hors BMP n'est pas coupé en deux.
        var emoji = TranslationTaskHandler.translatedFilename("a".repeat(245) + "😀xyz.pdf", "de", OutputFormat.PDF);
        assertEquals("a".repeat(245) + " (DE).pdf", emoji);
    }
}
