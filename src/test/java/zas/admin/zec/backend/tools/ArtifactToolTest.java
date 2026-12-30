package zas.admin.zec.backend.tools;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.support.ToolCallbacks;
import zas.admin.zec.backend.actions.artifact.Artifact;
import zas.admin.zec.backend.actions.artifact.ArtifactException;
import zas.admin.zec.backend.actions.artifact.ArtifactService;
import zas.admin.zec.backend.rag.ToolCallRecord;

import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Tools des documents (F4a) : création, lecture et modification, refus rendus à l'agent. */
class ArtifactToolTest {

    private static final UUID ID = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-01-01T10:00:00Z");

    private final ArtifactService service = mock(ArtifactService.class);
    private final ArtifactTool tool = new ArtifactTool(service);

    private static ToolContext context() {
        Map<String, Object> context = new HashMap<>();
        context.put(ToolContextKeys.CTX_CONVERSATION_ID, "conv");
        context.put(ToolContextKeys.CTX_USER_ID, "user");
        return new ToolContext(context);
    }

    private static Artifact document(UUID id, String title, String content) {
        return new Artifact(id, "user", "conv", Artifact.DOCUMENT, title, content, NOW, NOW);
    }

    @Test
    void toolsAreExposedUnderTheirNames() {
        var names = Arrays.stream(ToolCallbacks.from(tool)).map(c -> c.getToolDefinition().name()).toList();
        assertEquals(List.of("create_document", "edit_document", "read_document"), names.stream().sorted().toList());
        var editSchema = Arrays.stream(ToolCallbacks.from(tool))
                .filter(c -> c.getToolDefinition().name().equals("edit_document")).findFirst().orElseThrow()
                .getToolDefinition().inputSchema();
        assertTrue(editSchema.contains("\"find\"") && editSchema.contains("\"replace\""), editSchema);
    }

    @Test
    void createDocument_returnsTheIdWithoutTheContent() {
        when(service.create("user", "conv", Artifact.DOCUMENT, "Courrier", "# Texte"))
                .thenReturn(document(ID, "Courrier", "# Texte"));

        var result = tool.createDocument("Courrier", "# Texte", context());

        assertTrue(result.contains(ID.toString()) && result.contains("Ne recopiez pas"), result);
        when(service.create("user", "conv", Artifact.DOCUMENT, " ", "x"))
                .thenThrow(ArtifactException.invalid("Titre vide."));
        var refused = tool.createDocument(" ", "x", context());
        assertEquals("<error>Création impossible : Titre vide.</error>", refused);
        assertEquals(ToolCallRecord.STATUS_INVALID_ARGUMENTS, ToolCallRecorder.statusOf(refused));
        assertEquals(ToolCallRecord.STATUS_OK, ToolCallRecorder.statusOf(result));
    }

    @Test
    void withoutConversationContext_nothingIsDone() {
        assertEquals(ArtifactTool.CONTEXT_MISSING, tool.createDocument("t", "c", new ToolContext(Map.of())));
        assertEquals(ArtifactTool.CONTEXT_MISSING, tool.readDocument(null, null));
        assertEquals(ArtifactTool.CONTEXT_MISSING, tool.editDocument(null, null, "c", null, new ToolContext(Map.of())));
        verifyNoInteractions(service);
    }

    @Test
    void exhaustedBudget_isReported() {
        Map<String, Object> context = new HashMap<>(context().getContext());
        context.put(ToolContextKeys.CTX_TOOL_CALL_BUDGET, new AtomicInteger(0));

        assertEquals(ToolCallBudget.EXHAUSTED_MESSAGE, tool.readDocument(null, new ToolContext(context)));
        verifyNoInteractions(service);
    }

    @Test
    void readDocument_picksTheOnlyDocument_orListsThem() {
        when(service.list("user", "conv")).thenReturn(List.of());
        assertEquals(ArtifactTool.NO_DOCUMENT, tool.readDocument(null, context()));
        assertEquals(ToolCallRecord.STATUS_NO_RESULT, ToolCallRecorder.statusOf(ArtifactTool.NO_DOCUMENT));

        var presentation = new Artifact(UUID.randomUUID(), "user", "conv", Artifact.PRESENTATION, "Diapos", null,
                NOW, NOW);
        when(service.list("user", "conv")).thenReturn(List.of(presentation));
        assertEquals(ArtifactTool.NO_DOCUMENT, tool.readDocument(null, context()));

        when(service.list("user", "conv")).thenReturn(List.of(document(ID, "Courrier", null), presentation));
        when(service.get("user", "conv", ID)).thenReturn(document(ID, "Courrier", "# Texte"));
        var read = tool.readDocument(" ", context());
        assertTrue(read.contains("Courrier") && read.endsWith("# Texte"), read);

        var other = UUID.randomUUID();
        when(service.list("user", "conv")).thenReturn(List.of(document(ID, "Courrier", null),
                document(other, "Note", null)));
        var several = tool.readDocument(null, context());
        assertTrue(several.contains(ID + " — Courrier") && several.contains(other + " — Note"), several);
        assertEquals(ToolCallRecord.STATUS_INVALID_ARGUMENTS, ToolCallRecorder.statusOf(several));
    }

    @Test
    void readDocument_unknownOrInvalidId() {
        var presentation = UUID.randomUUID();
        when(service.list("user", "conv")).thenReturn(List.of(document(ID, "Courrier", null),
                new Artifact(presentation, "user", "conv", Artifact.PRESENTATION, "Diapos", null, NOW, NOW)));
        assertEquals(ArtifactTool.UNKNOWN_DOCUMENT.formatted("abc"), tool.readDocument("abc", context()));
        assertEquals(ArtifactTool.UNKNOWN_DOCUMENT.formatted(presentation),
                tool.readDocument(presentation.toString(), context()));
        when(service.get("user", "conv", ID)).thenThrow(ArtifactException.notFound());
        assertEquals(ArtifactTool.UNKNOWN_DOCUMENT.formatted(ID), tool.readDocument(ID.toString(), context()));
        verify(service, never()).get("user", "conv", presentation);
        assertEquals(ToolCallRecord.STATUS_NO_RESULT, ToolCallRecorder.statusOf(ArtifactTool.UNKNOWN_DOCUMENT));
    }

    @Test
    void editDocument_appliesTheEditsOrTheFullContent() {
        when(service.list("user", "conv")).thenReturn(List.of(document(ID, "Courrier", null)));
        var edits = List.of(new ArtifactService.Edit("acceptée", "refusée"));
        when(service.edit("user", "conv", ID, edits, null)).thenReturn(document(ID, "Courrier", "refusée"));
        when(service.update("user", "conv", ID, "Titre", "Nouveau")).thenReturn(document(ID, "Titre", "Nouveau"));

        assertTrue(tool.editDocument(ID.toString(), edits, null, null, context()).contains("modifié"));
        assertTrue(tool.editDocument(ID.toString(), null, "Nouveau", "Titre", context()).contains("« Titre »"));
        verify(service).edit("user", "conv", ID, edits, null);
        verify(service).update("user", "conv", ID, "Titre", "Nouveau");
    }

    @Test
    void editDocument_renamesTheOnlyDocument() {
        when(service.list("user", "conv")).thenReturn(List.of(document(ID, "Courrier", null)));
        when(service.edit("user", "conv", ID, List.of(), "Note")).thenReturn(document(ID, "Note", "x"));

        assertTrue(tool.editDocument(null, List.of(), null, "Note", context()).contains("« Note »"));
    }

    @Test
    void editDocument_refusals() {
        var edits = List.of(new ArtifactService.Edit("absent", "x"));
        assertEquals(ArtifactTool.NOTHING_TO_EDIT, tool.editDocument(ID.toString(), null, " ", null, context()));
        assertEquals(ArtifactTool.EDITS_AND_CONTENT, tool.editDocument(ID.toString(), edits, "c", null, context()));
        verifyNoInteractions(service);

        when(service.list("user", "conv")).thenReturn(List.of(document(ID, "Courrier", null)));
        when(service.edit("user", "conv", ID, edits, null))
                .thenThrow(ArtifactException.invalid("Remplacement n°1 : texte à remplacer introuvable."));
        assertEquals("<error>Modification impossible : Remplacement n°1 : texte à remplacer introuvable.</error>",
                tool.editDocument(ID.toString(), edits, null, null, context()));
    }
}
