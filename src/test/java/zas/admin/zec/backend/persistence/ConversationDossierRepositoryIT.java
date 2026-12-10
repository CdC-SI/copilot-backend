package zas.admin.zec.backend.persistence;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import zas.admin.zec.backend.persistence.repository.ConversationDossierRepository;
import zas.admin.zec.backend.tools.document.AbstractDocumentLookupIT;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Dossier épinglé à une conversation (V27 : {@code conversation_dossier}, F9c). Hors transaction de test : chaque test
 * retire ses lignes.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class ConversationDossierRepositoryIT extends AbstractDocumentLookupIT {

    @Autowired
    private ConversationDossierRepository repository;

    @Test
    void dossierIsUniquePerUserAndConversation_replacedThenDeleted() {
        repository.save("user-it", "conv-dossier", "756.1234.5678.97", Instant.now());
        repository.save("user-it", "conv-dossier", "756.9217.0769.85", Instant.now());
        repository.save("other-user", "conv-dossier", "756.1234.5678.97", Instant.now());

        assertEquals(Optional.of("756.9217.0769.85"), repository.findNavs("user-it", "conv-dossier"));
        assertEquals(Optional.empty(), repository.findNavs("user-it", "other-conv"));
        assertEquals(Map.of("conv-dossier", "756.9217.0769.85"), repository.findNavsByConversation("user-it"));
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM conversation_dossier WHERE user_uuid = 'user-it' AND conversation_uuid = 'conv-dossier'",
                Integer.class));

        repository.delete("user-it", "conv-dossier");
        assertEquals(Optional.empty(), repository.findNavs("user-it", "conv-dossier"));
        assertEquals(Optional.of("756.1234.5678.97"), repository.findNavs("other-user", "conv-dossier"));
        repository.delete("other-user", "conv-dossier");
    }
}
