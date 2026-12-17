package zas.admin.zec.backend.tools;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.support.ToolCallbacks;
import zas.admin.zec.backend.actions.artifact.Artifact;
import zas.admin.zec.backend.actions.artifact.ArtifactException;
import zas.admin.zec.backend.actions.artifact.ArtifactService;
import zas.admin.zec.backend.actions.artifact.Presentation;
import zas.admin.zec.backend.rag.ToolCallRecord;

import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** Tools des présentations (F24a) : création, lecture et modification, refus rendus à l'agent. */
class PresentationToolTest {

    private static final UUID ID = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-01-01T10:00:00Z");
    private static final Presentation.Slide SLIDE = new Presentation.Slide(null, "Points", null, List.of("Un"), null,
            null);
    private static final String PLAN = new Presentation(List.of(SLIDE)).toJson();

    private final ArtifactService service = mock(ArtifactService.class);
    private final PresentationTool tool = new PresentationTool(service);

    private static ToolContext context() {
        Map<String, Object> context = new HashMap<>();
        context.put(ToolContextKeys.CTX_CONVERSATION_ID, "conv");
        context.put(ToolContextKeys.CTX_USER_ID, "user");
        return new ToolContext(context);
    }

    private static Artifact presentation(UUID id, String title, String content) {
        return new Artifact(id, "user", "conv", Artifact.PRESENTATION, title, content, NOW, NOW);
    }

    @Test
    void toolsAreExposedUnderTheirNames() {
        var names = Arrays.stream(ToolCallbacks.from(tool)).map(c -> c.getToolDefinition().name()).toList();
        assertEquals(List.of("create_presentation", "edit_presentation", "read_presentation"),
                names.stream().sorted().toList());
        var editSchema = Arrays.stream(ToolCallbacks.from(tool))
                .filter(c -> c.getToolDefinition().name().equals("edit_presentation")).findFirst().orElseThrow()
                .getToolDefinition().inputSchema();
        assertTrue(editSchema.contains("\"secondColumn\"") && editSchema.contains("\"number\""), editSchema);
    }

    @Test
    void createPresentation_returnsTheIdWithoutTheContent() {
        when(service.create("user", "conv", Artifact.PRESENTATION, "Rente AI", PLAN))
                .thenReturn(presentation(ID, "Rente AI", PLAN));

        var result = tool.createPresentation("Rente AI", List.of(SLIDE), context());

        assertTrue(result.contains(ID.toString()) && result.contains("1 diapositives"), result);
        when(service.create(eq("user"), eq("conv"), eq(Artifact.PRESENTATION), eq("t"), any()))
                .thenThrow(ArtifactException.invalid("Présentation vide : au moins une diapositive."));
        var refused = tool.createPresentation("t", null, context());
        assertEquals("<error>Création impossible : Présentation vide : au moins une diapositive.</error>", refused);
        assertEquals(ToolCallRecord.STATUS_INVALID_ARGUMENTS, ToolCallRecorder.statusOf(refused));
    }

    @Test
    void withoutConversationContext_nothingIsDone() {
        assertEquals(PresentationTool.CONTEXT_MISSING,
                tool.createPresentation("t", List.of(SLIDE), new ToolContext(Map.of())));
        assertEquals(PresentationTool.CONTEXT_MISSING, tool.readPresentation(null, null));
        assertEquals(PresentationTool.CONTEXT_MISSING,
                tool.editPresentation(null, List.of(SLIDE), null, null, new ToolContext(Map.of())));
        verifyNoInteractions(service);
    }

    @Test
    void exhaustedBudget_isReported() {
        Map<String, Object> context = new HashMap<>(context().getContext());
        context.put(ToolContextKeys.CTX_TOOL_CALL_BUDGET, new AtomicInteger(0));
        var exhausted = new ToolContext(context);

        assertEquals(ToolCallBudget.EXHAUSTED_MESSAGE, tool.createPresentation("t", List.of(SLIDE), exhausted));
        assertEquals(ToolCallBudget.EXHAUSTED_MESSAGE, tool.readPresentation(null, exhausted));
        assertEquals(ToolCallBudget.EXHAUSTED_MESSAGE, tool.editPresentation(null, null, null, "t", exhausted));
        verifyNoInteractions(service);
    }

    @Test
    void readPresentation_picksTheOnlyPresentation_ignoringDocuments() {
        var document = new Artifact(UUID.randomUUID(), "user", "conv", Artifact.DOCUMENT, "Courrier", null, NOW, NOW);
        when(service.list("user", "conv")).thenReturn(List.of(document));
        assertEquals(PresentationTool.NO_PRESENTATION, tool.readPresentation(null, context()));
        assertEquals(PresentationTool.UNKNOWN_PRESENTATION.formatted(document.id()),
                tool.readPresentation(document.id().toString(), context()));

        when(service.list("user", "conv")).thenReturn(List.of(document, presentation(ID, "Rente AI", null)));
        when(service.get("user", "conv", ID)).thenReturn(presentation(ID, "Rente AI", PLAN));
        var read = tool.readPresentation(null, context());
        assertTrue(read.contains("Rente AI") && read.endsWith(PLAN), read);

        var other = UUID.randomUUID();
        when(service.list("user", "conv")).thenReturn(List.of(presentation(ID, "Rente AI", null),
                presentation(other, "Budget", null)));
        var several = tool.readPresentation(null, context());
        assertTrue(several.contains(ID + " — Rente AI") && several.contains(other + " — Budget"), several);
        when(service.get("user", "conv", other)).thenThrow(ArtifactException.notFound());
        assertEquals(PresentationTool.UNKNOWN_PRESENTATION.formatted(other),
                tool.readPresentation(other.toString(), context()));
    }

    @Test
    void editPresentation_replacesAllSlidesOrSomeByNumber() {
        when(service.list("user", "conv")).thenReturn(List.of(presentation(ID, "Rente AI", null)));
        when(service.update("user", "conv", ID, null, PLAN)).thenReturn(presentation(ID, "Rente AI", PLAN));
        when(service.replaceSlides(eq("user"), eq("conv"), eq(ID), anyMap(), eq("Rente")))
                .thenReturn(presentation(ID, "Rente", PLAN));

        assertTrue(tool.editPresentation(null, List.of(SLIDE), null, null, context()).contains("modifiée"));
        var replacements = Arrays.asList(new PresentationTool.SlideReplacement(2, SLIDE),
                new PresentationTool.SlideReplacement(2, SLIDE), null);
        assertTrue(tool.editPresentation(ID.toString(), null, replacements, "Rente", context()).contains("« Rente »"));
        verify(service).replaceSlides("user", "conv", ID, Map.of(2, SLIDE), "Rente");
        tool.editPresentation(null, null, null, "Rente", context());
        verify(service).replaceSlides("user", "conv", ID, Map.of(), "Rente");
    }

    @Test
    void editPresentation_refusals() {
        var replacements = List.of(new PresentationTool.SlideReplacement(9, SLIDE));
        assertEquals(PresentationTool.NOTHING_TO_EDIT, tool.editPresentation(null, List.of(), null, " ", context()));
        assertEquals(PresentationTool.SLIDES_AND_REPLACEMENTS,
                tool.editPresentation(null, List.of(SLIDE), replacements, null, context()));
        verifyNoInteractions(service);

        when(service.list("user", "conv")).thenReturn(List.of(presentation(ID, "Rente AI", null)));
        when(service.replaceSlides("user", "conv", ID, Map.of(9, SLIDE), null))
                .thenThrow(ArtifactException.invalid("Diapositive n°9 inexistante (1 à 1)."));
        assertEquals("<error>Modification impossible : Diapositive n°9 inexistante (1 à 1).</error>",
                tool.editPresentation(null, null, replacements, null, context()));
    }
}
