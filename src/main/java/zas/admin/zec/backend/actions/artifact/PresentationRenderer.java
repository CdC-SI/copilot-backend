package zas.admin.zec.backend.actions.artifact;

import org.apache.poi.sl.usermodel.Placeholder;
import org.apache.poi.xslf.usermodel.SlideLayout;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFSlideLayout;
import org.apache.poi.xslf.usermodel.XSLFTextShape;
import org.openxmlformats.schemas.drawingml.x2006.main.CTNonVisualDrawingProps;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Rendu d'une présentation (F24a) dans le modèle PowerPoint officiel ({@value #TEMPLATE}) : fichier PPTX (POI) et
 * aperçu PNG d'une diapositive. Les diapositives d'exemple du modèle sont retirées ; chaque diapositive reprend la
 * mise en page du modèle (titre, titre et contenu, deux contenus), son pied de page (« titre / date ») et son numéro,
 * sauf la diapositive de titre qui n'en a pas dans le modèle.
 * Dans l'image du serveur, sans Arial, les aperçus sont rendus avec la police de repli : le PPTX garde celle du modèle.
 */
@Component
public class PresentationRenderer {

    static final String TEMPLATE = "templates/zas_pptx_default.pptx";
    static final int PREVIEW_WIDTH = 1280;
    private static final ZoneId ZONE = ZoneId.of("Europe/Zurich");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy");
    /** Caractères interdits en XML 1.0 (un saut de page copié-collé par exemple). */
    private static final Pattern XML_INVALID =
            Pattern.compile("[^\\t\\n\\r\\x{20}-\\x{D7FF}\\x{E000}-\\x{FFFD}\\x{10000}-\\x{10FFFF}]");

    /** Modèle sans ses diapositives d'exemple, préparé une fois. */
    private final byte[] template;

    public PresentationRenderer() {
        try (var ppt = new XMLSlideShow(new ClassPathResource(TEMPLATE).getInputStream())) {
            while (!ppt.getSlides().isEmpty()) {
                ppt.removeSlide(0);
            }
            this.template = write(ppt);
        } catch (IOException e) {
            throw new UncheckedIOException("Modèle PowerPoint illisible : " + TEMPLATE, e);
        }
    }

    public byte[] pptx(Artifact artifact) {
        var presentation = Presentation.parse(artifact.content());
        try (var ppt = build(artifact, presentation, 0)) {
            return write(ppt);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Aperçu PNG de la diapositive {@code number} (à partir de 1), {@value #PREVIEW_WIDTH} pixels de large.
     *
     * @throws ArtifactException diapositive inexistante
     */
    public byte[] png(Artifact artifact, int number) {
        var presentation = Presentation.parse(artifact.content());
        int count = presentation.slides().size();
        if (number < 1 || number > count) {
            throw ArtifactException.invalid("Diapositive n°%d inexistante (1 à %d).".formatted(number, count));
        }
        try (var ppt = build(artifact, presentation, number)) {
            var slides = ppt.getSlides();
            var size = ppt.getPageSize();
            double scale = PREVIEW_WIDTH / size.getWidth();
            var image = new BufferedImage(PREVIEW_WIDTH, (int) Math.round(size.getHeight() * scale),
                    BufferedImage.TYPE_INT_RGB);
            var graphics = image.createGraphics();
            try {
                graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                        RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
                graphics.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS,
                        RenderingHints.VALUE_FRACTIONALMETRICS_ON);
                graphics.setPaint(Color.WHITE);
                graphics.fillRect(0, 0, image.getWidth(), image.getHeight());
                graphics.scale(scale, scale);
                slides.get(number - 1).draw(graphics);
            } finally {
                graphics.dispose();
            }
            var out = new ByteArrayOutputStream();
            ImageIO.write(image, "png", out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Présentation remplie. Avec {@code only} (à partir de 1), seule cette diapositive est remplie, précédée de
     * diapositives vides qui lui conservent son numéro (aperçu).
     */
    private XMLSlideShow build(Artifact artifact, Presentation presentation, int only) throws IOException {
        var date = DATE.format(artifact.updatedAt().atZone(ZONE));
        var footer = safe(artifact.title()) + " / " + date;
        var ppt = new XMLSlideShow(new ByteArrayInputStream(template));
        var master = ppt.getSlideMasters().getFirst();
        var slides = presentation.slides();
        for (int i = 0; i < (only > 0 ? only : slides.size()); i++) {
            if (only > 0 && i < only - 1) {
                ppt.createSlide();
            } else {
                fill(ppt, master.getLayout(layout(slides.get(i))), slides.get(i), date, footer);
            }
        }
        return ppt;
    }

    private static SlideLayout layout(Presentation.Slide slide) {
        return switch (slide.layout()) {
            case Presentation.TITLE -> SlideLayout.TITLE;
            case Presentation.TWO_COLUMNS -> SlideLayout.TWO_OBJ;
            default -> slide.bullets().isEmpty() ? SlideLayout.TITLE_ONLY : SlideLayout.TITLE_AND_CONTENT;
        };
    }

    private static void fill(XMLSlideShow ppt, XSLFSlideLayout layout, Presentation.Slide plan, String date,
                             String footer) {
        var slide = ppt.createSlide(layout);
        copyFooter(slide, layout);
        for (var placeholder : slide.getPlaceholders()) {
            if (placeholder.getPlaceholder() == Placeholder.FOOTER) {
                placeholder.setText(footer);
            }
        }
        slide.getPlaceholder(0).setText(safe(plan.title()));
        if (Presentation.TITLE.equals(plan.layout())) {
            slide.getPlaceholder(1).setText(safe(plan.subtitle().isEmpty() ? date : plan.subtitle()));
        } else if (!plan.bullets().isEmpty()) {
            bullets(slide.getPlaceholder(1), plan.bullets());
            if (Presentation.TWO_COLUMNS.equals(plan.layout())) {
                bullets(slide.getPlaceholder(2), plan.secondColumn());
            }
        }
        if (!plan.notes().isEmpty()) {
            for (var placeholder : ppt.getNotesSlide(slide).getPlaceholders()) {
                if (placeholder.getPlaceholder() == Placeholder.BODY) {
                    placeholder.setText(safe(plan.notes()));
                }
            }
        }
    }

    private static void bullets(XSLFTextShape body, List<String> bullets) {
        body.clearText();
        for (var bullet : bullets) {
            var paragraph = body.addNewTextParagraph();
            paragraph.setIndentLevel(Presentation.level(bullet));
            paragraph.addNewTextRun().setText(safe(bullet.strip()));
        }
    }

    /**
     * Copie le pied de page et le numéro de la mise en page ({@code createSlide} ne le fait pas), avec des ids de forme
     * uniques. Lu depuis le XML : POI met en cache la liste des formes au premier accès et ne verrait pas les copies.
     */
    private static void copyFooter(XSLFSlide slide, XSLFSlideLayout layout) {
        int id = 1;
        for (var props : slide.getXmlObject().selectPath(
                "declare namespace p='http://schemas.openxmlformats.org/presentationml/2006/main' .//p:cNvPr")) {
            id = Math.max(id, (int) ((CTNonVisualDrawingProps) props).getId());
        }
        for (var placeholder : layout.getPlaceholders()) {
            var type = placeholder.getPlaceholder();
            if (type == Placeholder.FOOTER || type == Placeholder.SLIDE_NUMBER) {
                var copy = slide.getXmlObject().getCSld().getSpTree().addNewSp();
                copy.set(placeholder.getXmlObject().copy());
                copy.getNvSpPr().getCNvPr().setId(++id);
            }
        }
    }

    private static byte[] write(XMLSlideShow ppt) throws IOException {
        var out = new ByteArrayOutputStream();
        ppt.write(out);
        return out.toByteArray();
    }

    private static String safe(String text) {
        return XML_INVALID.matcher(text).replaceAll("");
    }
}
