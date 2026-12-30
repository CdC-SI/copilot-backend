package zas.admin.zec.backend.actions.artifact;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import zas.admin.zec.backend.persistence.repository.ArtifactRepository;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** F4a : création, édition par remplacements ciblés et validation des documents. */
class ArtifactServiceTest {

    private static final UUID ID = UUID.randomUUID();
    private static final Instant CREATED = Instant.parse("2026-01-01T10:00:00Z");

    private final ArtifactRepository repository = mock(ArtifactRepository.class);
    private final ArtifactService service = new ArtifactService(repository);

    private void stored(String content) {
        when(repository.find("user", "conv", ID, true)).thenReturn(Optional.of(
                new Artifact(ID, "user", "conv", Artifact.DOCUMENT, "Courrier", content, CREATED, CREATED)));
    }

    private Artifact saved() {
        var captor = ArgumentCaptor.forClass(Artifact.class);
        verify(repository).update(captor.capture());
        return captor.getValue();
    }

    @Test
    void create_stripsTheTitleAndStoresTheDocument() {
        var artifact = service.create("user", "conv", Artifact.DOCUMENT, "  Courrier ", "# Texte");

        verify(repository).insert(artifact);
        assertEquals("Courrier", artifact.title());
        assertEquals("# Texte", artifact.content());
        assertEquals(artifact.createdAt(), artifact.updatedAt());
    }

    @Test
    void create_rejectsBlankOrTooLongTitleAndContent() {
        assertEquals("Titre vide.", assertThrows(ArtifactException.class,
                () -> service.create("user", "conv", Artifact.DOCUMENT, " ", "x")).detail());
        assertThrows(ArtifactException.class, () -> service.create("user", "conv", Artifact.DOCUMENT,
                "t".repeat(ArtifactService.MAX_TITLE_LENGTH + 1), "x"));
        assertEquals("Contenu vide.", assertThrows(ArtifactException.class,
                () -> service.create("user", "conv", Artifact.DOCUMENT, "t", null)).detail());
        var tooLong = assertThrows(ArtifactException.class, () -> service.create("user", "conv", Artifact.DOCUMENT,
                "t", "x".repeat(ArtifactService.MAX_CONTENT_LENGTH + 1)));
        assertEquals(HttpStatus.BAD_REQUEST, tooLong.getStatus());
        assertEquals("ARTIFACT_INVALID", tooLong.getMessage());
        verify(repository, never()).insert(any());
    }

    @Test
    void edit_appliesTheReplacementsInOrder() {
        stored("Madame,\nVotre demande est acceptée.\nSalutations");

        var edited = service.edit("user", "conv", ID, List.of(
                new ArtifactService.Edit("acceptée", "refusée"),
                new ArtifactService.Edit("demande est refusée", "demande du 3 mars est refusée"),
                new ArtifactService.Edit("Salutations", null)), null);

        assertEquals("Madame,\nVotre demande du 3 mars est refusée.\n", edited.content());
        assertEquals("Courrier", edited.title());
        assertEquals(CREATED, edited.createdAt());
        assertTrue(edited.updatedAt().isAfter(CREATED));
        assertEquals(edited, saved());
    }

    @Test
    void edit_isAllOrNothing_withTheFailingReplacementNumber() {
        stored("Le mot ici et le mot là.");

        var missing = assertThrows(ArtifactException.class, () -> service.edit("user", "conv", ID, List.of(
                new ArtifactService.Edit("ici", "ICI"), new ArtifactService.Edit("absent", "x")), null));
        assertTrue(missing.detail().startsWith("Remplacement n°2 : texte à remplacer introuvable"), missing.detail());
        var ambiguous = assertThrows(ArtifactException.class, () -> service.edit("user", "conv", ID,
                List.of(new ArtifactService.Edit("mot", "terme")), null));
        assertTrue(ambiguous.detail().contains("plusieurs fois"), ambiguous.detail());
        var empty = assertThrows(ArtifactException.class, () -> service.edit("user", "conv", ID,
                List.of(new ArtifactService.Edit("", "x")), null));
        assertTrue(empty.detail().contains("vide"), empty.detail());
        verify(repository, never()).update(any());
    }

    @Test
    void edit_canOnlyRenameTheDocument() {
        stored("Texte");

        var edited = service.edit("user", "conv", ID, List.of(), " Nouveau titre ");

        assertEquals("Nouveau titre", edited.title());
        assertEquals("Texte", edited.content());
    }

    @Test
    void update_replacesTheProvidedFieldsOnly() {
        stored("Ancien");

        var updated = service.update("user", "conv", ID, null, "Nouveau");

        assertEquals("Courrier", updated.title());
        assertEquals("Nouveau", updated.content());
        assertEquals(updated, saved());
    }

    @Test
    void unknownArtifact_isNotFound() {
        when(repository.find(any(), any(), any(), any(Boolean.class))).thenReturn(Optional.empty());

        var notFound = assertThrows(ArtifactException.class, () -> service.get("user", "conv", ID));
        assertEquals(HttpStatus.NOT_FOUND, notFound.getStatus());
        assertThrows(ArtifactException.class, () -> service.update("user", "conv", ID, "t", "c"));
        assertThrows(ArtifactException.class, () -> service.edit("user", "conv", ID, List.of(), "t"));
    }

    private static final String PLAN = "{\"slides\":[{\"layout\":\"title\",\"title\":\"Rente AI\"},"
            + "{\"title\":\"Points\",\"bullets\":[\"Un\"]}]}";

    private void storedPresentation() {
        when(repository.find("user", "conv", ID, true)).thenReturn(Optional.of(
                new Artifact(ID, "user", "conv", Artifact.PRESENTATION, "Rente AI", PLAN, CREATED, CREATED)));
    }

    @Test
    void presentation_isStoredAsTheNormalizedPlan() {
        var artifact = service.create("user", "conv", Artifact.PRESENTATION, "Rente AI",
                "{\"slides\":[{\"title\":\" Points \",\"bullets\":[\"- Un\",\"   • Deux\",\" \"]}]}");

        assertEquals("{\"slides\":[{\"layout\":\"content\",\"title\":\"Points\",\"bullets\":[\"Un\",\"  Deux\"]}]}",
                artifact.content());
        assertThrows(ArtifactException.class,
                () -> service.create("user", "conv", Artifact.PRESENTATION, "t", "# Markdown"));
        assertEquals("Contenu trop long (%d caractères au plus).".formatted(ArtifactService.MAX_CONTENT_LENGTH),
                assertThrows(ArtifactException.class, () -> service.create("user", "conv", Artifact.PRESENTATION,
                        "t", "{\"slides\":[]}" + " ".repeat(ArtifactService.MAX_CONTENT_LENGTH))).detail());
        storedPresentation();
        assertThrows(ArtifactException.class, () -> service.update("user", "conv", ID, null, "{\"slides\":[]}"));
        verify(repository, never()).update(any());
    }

    @Test
    void replaceSlides_replacesByNumber() {
        storedPresentation();

        var updated = service.replaceSlides("user", "conv", ID,
                Map.of(2, new Presentation.Slide(null, "Autres points", null, List.of("Deux"), null, null)), "Rente");

        var slides = Presentation.parse(updated.content()).slides();
        assertEquals(List.of("Rente AI", "Autres points"), slides.stream().map(Presentation.Slide::title).toList());
        assertEquals("Rente", updated.title());
        assertEquals(updated, saved());
    }

    @Test
    void replaceSlides_refusesAnUnknownNumberOrADocument() {
        storedPresentation();
        var slide = new Presentation.Slide(null, "T", null, null, null, null);

        var unknown = assertThrows(ArtifactException.class,
                () -> service.replaceSlides("user", "conv", ID, Map.of(3, slide), null));
        assertEquals("Diapositive n°3 inexistante (1 à 2).", unknown.detail());
        stored("Texte");
        assertThrows(ArtifactException.class, () -> service.replaceSlides("user", "conv", ID, Map.of(1, slide), null));
        verify(repository, never()).update(any());
    }

    @Test
    void edit_refusesAPresentation() {
        storedPresentation();

        var refused = assertThrows(ArtifactException.class, () -> service.edit("user", "conv", ID, List.of(), "t"));
        assertEquals("Les remplacements ciblés ne s'appliquent qu'aux documents.", refused.detail());
    }

    @Test
    void listAndDelete_delegateToTheRepository() {
        var artifact = new Artifact(ID, "user", "conv", Artifact.DOCUMENT, "Courrier", null, CREATED, CREATED);
        when(repository.findByConversation("user", "conv")).thenReturn(List.of(artifact));

        assertEquals(List.of(artifact), service.list("user", "conv"));
        service.deleteByConversation("user", "conv");
        verify(repository).deleteByConversation("user", "conv");
    }
}
