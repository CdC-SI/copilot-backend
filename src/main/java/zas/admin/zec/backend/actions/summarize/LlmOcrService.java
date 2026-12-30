package zas.admin.zec.backend.actions.summarize;

import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.tika.Tika;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.content.Media;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.stereotype.Service;
import org.springframework.util.MimeTypeUtils;
import zas.admin.zec.backend.config.ChatClientConfig;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.function.BooleanSupplier;

@Slf4j
@Service
public class LlmOcrService {

    private static final List<String> IMAGE_MIME_TYPES = List.of(
            "image/png",
            "image/jpeg",
            "image/jpg",
            "image/gif",
            "image/bmp",
            "image/webp",
            "image/tiff"
    );

    private final ChatClient visionChatClient;
    private final Tika tika = new Tika();

    public LlmOcrService(@Qualifier(ChatClientConfig.VISION_CHAT_CLIENT_BUILDER) ChatClient.Builder visionChatClientBuilder) {
        this.visionChatClient = visionChatClientBuilder.build();
    }

    public String ocrFile(byte[] fileBytes) throws IOException {
        return ocrFile(fileBytes, () -> true);
    }

    /**
     * @param shouldContinue vérifié entre chaque page d'un PDF multi-page ; permet d'interrompre
     *                        une extraction longue si l'appelant a été annulé (ex. : pièce jointe supprimée).
     *                        N'interrompt pas un appel LLM déjà en cours (image, ou page PDF courante).
     */
    public String ocrFile(byte[] fileBytes, BooleanSupplier shouldContinue) throws IOException {
        String mimeType = detectMimeType(fileBytes);
        log.info("Detected MIME type: {}", mimeType);

        if ("application/pdf".equals(mimeType)) {
            return ocrPdfDocument(fileBytes, shouldContinue);
        } else if (IMAGE_MIME_TYPES.contains(mimeType)) {
            return ocrImage(fileBytes);
        } else {
            throw new UnsupportedFileTypeException(mimeType);
        }
    }

    /**
     * Indique si le contenu (type détecté via les magic numbers) peut être traité par {@link #ocrFile(byte[])}.
     */
    public boolean isPdf(byte[] fileBytes) throws IOException {
        return "application/pdf".equals(detectMimeType(fileBytes));
    }

    public boolean isSupported(byte[] fileBytes) throws IOException {
        var mimeType = detectMimeType(fileBytes);
        return "application/pdf".equals(mimeType) || IMAGE_MIME_TYPES.contains(mimeType);
    }

    /** Type de fichier non pris en charge par l'OCR. */
    public static class UnsupportedFileTypeException extends IllegalArgumentException {
        public UnsupportedFileTypeException(String mimeType) {
            super("Type de fichier non supporté: " + mimeType);
        }
    }

    private String detectMimeType(byte[] fileBytes) throws IOException {
        try (var bis = new ByteArrayInputStream(fileBytes)) {
            return tika.detect(bis);
        }
    }

    private String ocrPdfDocument(byte[] pdfBytes, BooleanSupplier shouldContinue) throws IOException {
        int dpi = 150;

        String ocrPrompt = """
                Tu es un OCR. Extrais fidèlement le texte de l'image.
                Respecte la mise en page (paragraphes, listes).
                Ne rajoute rien, ne résume pas.
                """;

        var sb = new StringBuilder(16_384);

        try (PDDocument doc = Loader.loadPDF(pdfBytes)) { // PDFBox 3.x
            var renderer = new PDFRenderer(doc);
            int pages = doc.getNumberOfPages();

            for (int i = 0; i < pages; i++) {
                if (!shouldContinue.getAsBoolean()) {
                    log.info("Extraction OCR interrompue après la page {} / {} (annulation demandée)", i, pages);
                    break;
                }

                byte[] pngBytes = renderPagePng(renderer, i, dpi);
                String pageText = performOcr(pngBytes, ocrPrompt);

                sb.append("\n\n=== PAGE ").append(i + 1).append(" / ").append(pages).append(" ===\n\n")
                        .append(pageText == null ? "" : pageText);
            }
        }

        return sb.toString().trim();
    }

    private String ocrImage(byte[] imageBytes) throws IOException {
        log.debug("Processing single image for OCR");

        String ocrPrompt = """
                Tu es un OCR. Extrais fidèlement le texte de l'image.
                Respecte la mise en page (paragraphes, listes).
                Ne rajoute rien, ne résume pas.
                """;

        byte[] pngBytes = convertToPng(imageBytes);
        return performOcr(pngBytes, ocrPrompt);
    }

    private byte[] convertToPng(byte[] imageBytes) throws IOException {
        try (var inputStream = new ByteArrayInputStream(imageBytes)) {
            BufferedImage image = ImageIO.read(inputStream);

            if (image == null) {
                throw new IOException("Impossible de lire l'image");
            }

            try (var baos = new ByteArrayOutputStream()) {
                ImageIO.write(image, "png", baos);
                return baos.toByteArray();
            }
        }
    }

    private String performOcr(byte[] pngBytes, String prompt) {
        var userMessage = UserMessage.builder()
                .text(prompt)
                .media(new Media(MimeTypeUtils.IMAGE_PNG, new ByteArrayResource(pngBytes)))
                .build();

        return visionChatClient.prompt(new Prompt(userMessage)).call().content();
    }

    private static byte[] renderPagePng(PDFRenderer renderer, int pageIndex, int dpi) throws IOException {
        BufferedImage image = renderer.renderImageWithDPI(pageIndex, dpi, ImageType.RGB);
        try (var baos = new ByteArrayOutputStream()) {
            ImageIO.write(image, "png", baos);
            return baos.toByteArray();
        }
    }
}

