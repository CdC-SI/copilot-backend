package zas.admin.zec.backend.actions.converse;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import zas.admin.zec.backend.actions.summarize.LlmOcrService;
import zas.admin.zec.backend.actions.upload.EmbeddingServiceClient;
import zas.admin.zec.backend.actions.upload.validation.UploadErrorCode;
import zas.admin.zec.backend.persistence.entity.AttachmentEntity;
import zas.admin.zec.backend.persistence.repository.AttachmentRepository;

import java.io.IOException;
import java.util.Optional;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Câblage du traitement OCR LLM d'une pièce jointe (image, ou PDF si {@code attachment-ocr.engine=llm}) :
 * annulation coopérative via le {@link BooleanSupplier} passé à {@link LlmOcrService#ocrFile(byte[], BooleanSupplier)}.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AttachmentAsyncProcessorTest {

    private static final long ID = 1L;
    private static final byte[] FILE_BYTES = {1, 2, 3};

    @Mock
    private AttachmentRepository attachmentRepository;
    @Mock
    private LlmOcrService ocrService;
    @Mock
    private AttachmentJobProcessor jobProcessor;
    @Mock
    private EmbeddingServiceClient pipelineClient;

    private AttachmentAsyncProcessor processor;

    @BeforeEach
    void setUp() {
        processor = new AttachmentAsyncProcessor(attachmentRepository, ocrService,
                new TransactionTemplate(mock(PlatformTransactionManager.class)), jobProcessor, pipelineClient);

        var entity = new AttachmentEntity();
        entity.setId(ID);
        entity.setFileBytes(FILE_BYTES);
        entity.setStatus(AttachmentStatus.PENDING);
        when(attachmentRepository.findById(ID)).thenReturn(Optional.of(entity));
    }

    @Test
    void processOcr_success_marksProcessedAndWiresCancellationSupplier() throws IOException {
        when(ocrService.ocrFile(any(byte[].class), any())).thenReturn("texte extrait");

        processor.processOcr(ID);

        var bytesCaptor = ArgumentCaptor.forClass(byte[].class);
        var supplierCaptor = ArgumentCaptor.forClass(BooleanSupplier.class);
        verify(ocrService).ocrFile(bytesCaptor.capture(), supplierCaptor.capture());
        assertThat(bytesCaptor.getValue()).isEqualTo(FILE_BYTES);

        // Le supplier délègue à l'existence de la pièce jointe : supprimée (annulation) -> false, sinon -> true.
        when(attachmentRepository.existsById(ID)).thenReturn(true);
        assertThat(supplierCaptor.getValue().getAsBoolean()).isTrue();
        when(attachmentRepository.existsById(ID)).thenReturn(false);
        assertThat(supplierCaptor.getValue().getAsBoolean()).isFalse();

        var entity = attachmentRepository.findById(ID).orElseThrow();
        assertThat(entity.getStatus()).isEqualTo(AttachmentStatus.PROCESSED);
        assertThat(entity.getContent()).isEqualTo("texte extrait");
    }

    @Test
    void processOcr_attachmentDeletedBeforeStart_doesNotCallOcr() {
        when(attachmentRepository.findById(ID)).thenReturn(Optional.empty());

        processor.processOcr(ID);

        verifyNoInteractions(ocrService);
    }

    @Test
    void processOcr_ocrFailure_marksFailed() throws IOException {
        when(ocrService.ocrFile(any(byte[].class), any())).thenThrow(new IOException("illisible"));

        processor.processOcr(ID);

        var entity = attachmentRepository.findById(ID).orElseThrow();
        assertThat(entity.getStatus()).isEqualTo(AttachmentStatus.FAILED);
        assertThat(entity.getErrorCode()).isEqualTo(UploadErrorCode.FILE_CONTENT_INVALID);
    }
}
