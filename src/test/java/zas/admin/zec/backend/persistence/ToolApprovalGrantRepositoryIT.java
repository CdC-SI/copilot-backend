package zas.admin.zec.backend.persistence;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import zas.admin.zec.backend.persistence.repository.ToolApprovalGrantRepository;
import zas.admin.zec.backend.tools.document.AbstractDocumentLookupIT;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

/** Autorisations de tools pour une conversation (V26 : {@code tool_approval_grant}, F9a). */
class ToolApprovalGrantRepositoryIT extends AbstractDocumentLookupIT {

    @Autowired
    private ToolApprovalGrantRepository repository;

    @Test
    void grantIsUniquePerUserConversationAndTool_andDeletedWithTheConversation() {
        repository.grant("user-it", "conv-grant", "list_insured_documents", Instant.now());
        repository.grant("user-it", "conv-grant", "list_insured_documents", Instant.now());
        repository.grant("other-user", "conv-grant", "list_insured_documents", Instant.now());

        assertTrue(repository.exists("user-it", "conv-grant", "list_insured_documents"));
        assertFalse(repository.exists("user-it", "conv-grant", "get_attachment_content"));
        assertFalse(repository.exists("user-it", "other-conv", "list_insured_documents"));
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM tool_approval_grant WHERE user_uuid = 'user-it'", Integer.class));

        repository.deleteAll("user-it", "conv-grant");
        assertFalse(repository.exists("user-it", "conv-grant", "list_insured_documents"));
        assertTrue(repository.exists("other-user", "conv-grant", "list_insured_documents"));
        repository.deleteAll("other-user", "conv-grant");
    }
}
