package zas.admin.zec.backend.persistence;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import zas.admin.zec.backend.persistence.entity.MailLogEntity;
import zas.admin.zec.backend.persistence.repository.MailLogRepository;
import zas.admin.zec.backend.tools.document.AbstractDocumentLookupIT;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/** Journal des mails envoyés (V32, F25b) : l'entité correspond à la table. */
class MailLogRepositoryIT extends AbstractDocumentLookupIT {

    @Autowired
    private MailLogRepository mailLogs;

    @Test
    void savesAndReadsAnEntry() {
        var entry = new MailLogEntity();
        entry.setUserUuid("u-mail");
        entry.setConversationId("c-mail");
        entry.setRecipients("paul.martin@zas.admin.ch, eva.rossi@zas.admin.ch");
        entry.setSubject("Rapport mensuel");
        entry.setAttachments("rapport.pdf (3 o)");
        entry.setStatus(MailLogEntity.Status.FAILED);
        entry.setError("MailSendException");
        entry.setSentAt(Instant.parse("2026-12-28T10:00:00Z"));

        var id = mailLogs.saveAndFlush(entry).getId();

        var saved = mailLogs.findById(id).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(MailLogEntity.Status.FAILED);
        assertThat(saved.getRecipients()).isEqualTo("paul.martin@zas.admin.ch, eva.rossi@zas.admin.ch");
        assertThat(saved.getSentAt()).isEqualTo(Instant.parse("2026-12-28T10:00:00Z"));
    }
}
