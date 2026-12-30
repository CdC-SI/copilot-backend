package zas.admin.zec.backend.persistence;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import zas.admin.zec.backend.actions.artifact.Artifact;
import zas.admin.zec.backend.persistence.repository.ArtifactRepository;
import zas.admin.zec.backend.tools.document.AbstractDocumentLookupIT;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Artefacts des conversations (V29 : {@code artifact}, F4a). Hors transaction de test : chaque test retire ses lignes. */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class ArtifactRepositoryIT extends AbstractDocumentLookupIT {

    @Autowired
    private ArtifactRepository repository;

    @Test
    void artifactsAreScopedToTheirOwnerAndConversation_updatedThenDeleted() {
        var created = Instant.parse("2026-01-01T10:00:00Z");
        var first = new Artifact(UUID.randomUUID(), "user-it", "conv-art", Artifact.DOCUMENT, "Courrier", "# Texte",
                created, created);
        var second = new Artifact(UUID.randomUUID(), "user-it", "conv-art", Artifact.DOCUMENT, "Note", "Note",
                created.plusSeconds(1), created.plusSeconds(1));
        var other = new Artifact(UUID.randomUUID(), "other-user", "conv-art", Artifact.DOCUMENT, "Autre", "Autre",
                created, created);
        repository.insert(second);
        repository.insert(first);
        repository.insert(other);

        var list = repository.findByConversation("user-it", "conv-art");
        assertEquals(2, list.size());
        assertEquals(first.id(), list.get(0).id());
        assertEquals("Note", list.get(1).title());
        assertNull(list.get(0).content(), "la liste ne charge pas le contenu");
        assertEquals(first, repository.find("user-it", "conv-art", first.id(), false).orElseThrow());
        assertTrue(repository.find("user-it", "other-conv", first.id(), false).isEmpty());
        assertTrue(repository.find("other-user", "conv-art", first.id(), true).isEmpty());

        var updatedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        repository.update(new Artifact(first.id(), "user-it", "conv-art", Artifact.DOCUMENT, "Courrier v2", "Nouveau",
                created, updatedAt));
        var updated = repository.find("user-it", "conv-art", first.id(), true).orElseThrow();
        assertEquals("Courrier v2", updated.title());
        assertEquals("Nouveau", updated.content());
        assertEquals(created, updated.createdAt());
        assertEquals(updatedAt, updated.updatedAt());

        repository.deleteByConversation("user-it", "conv-art");
        assertTrue(repository.findByConversation("user-it", "conv-art").isEmpty());
        assertEquals(1, repository.findByConversation("other-user", "conv-art").size());
        repository.deleteByConversation("other-user", "conv-art");
    }
}
