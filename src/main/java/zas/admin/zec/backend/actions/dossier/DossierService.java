package zas.admin.zec.backend.actions.dossier;

import io.modelcontextprotocol.spec.McpSchema;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import zas.admin.zec.backend.actions.converse.NavsDetector;
import zas.admin.zec.backend.config.properties.McpProperties;
import zas.admin.zec.backend.persistence.repository.ConversationDossierRepository;
import zas.admin.zec.backend.tools.mcp.McpToolProvider;
import zas.admin.zec.backend.tools.mcp.McpToolProvider.RequestHeaders;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Dossier d'un assuré épinglé à une conversation (F9c) et données du panneau « Dossier ». Les outils zia-mcp sont
 * appelés directement, sans LLM ni approbation (le clic de l'utilisateur vaut consentement). Le NAVS n'est jamais
 * journalisé.
 */
@Slf4j
@Service
public class DossierService {

    static final String DOCUMENTS_TOOL = "list_insured_documents";
    static final String PERSON_TOOL = "get_person_info";
    /** Maximum accepté par {@code list_insured_documents}. */
    static final int DOCUMENTS_LIMIT = 200;

    private final ConversationDossierRepository repository;
    private final McpToolProvider mcpToolProvider;
    private final DossierDocumentClient documentClient;
    private final McpProperties properties;

    public DossierService(ConversationDossierRepository repository, McpToolProvider mcpToolProvider,
                          DossierDocumentClient documentClient, McpProperties properties) {
        this.repository = repository;
        this.mcpToolProvider = mcpToolProvider;
        this.documentClient = documentClient;
        this.properties = properties;
    }

    /** Documents du dossier GED de l'assuré ({@code documents} : éléments tels que servis par zia-mcp). */
    public record DossierDocuments(int total, boolean truncated, List<Object> documents) {}

    public Optional<String> navs(String userId, String conversationId) {
        return repository.findNavs(userId, conversationId);
    }

    /** Épingle le dossier de l'assuré {@code navs} (séparateurs quelconques) et renvoie son NAVS formaté. */
    public String pin(String userId, String conversationId, String navs) {
        String formatted = NavsDetector.parse(navs)
                .orElseThrow(() -> new DossierException(HttpStatus.BAD_REQUEST, "INVALID_NAVS"));
        repository.save(userId, conversationId, formatted, Instant.now());
        return formatted;
    }

    public void unpin(String userId, String conversationId) {
        repository.delete(userId, conversationId);
    }

    /** Identité de l'assuré : {@code {"person": {...} | null}}, contenu structuré de {@code get_person_info}. */
    public Map<String, Object> person(String userId, String conversationId, RequestHeaders headers) {
        Map<?, ?> content = callTool(PERSON_TOOL, Map.of("navs", requireNavs(userId, conversationId)), headers);
        return Collections.singletonMap("person", content.get("person"));
    }

    public DossierDocuments documents(String userId, String conversationId, RequestHeaders headers) {
        Map<?, ?> content = callTool(DOCUMENTS_TOOL,
                Map.of("navs", requireNavs(userId, conversationId), "limit", DOCUMENTS_LIMIT), headers);
        List<Object> documents = content.get("documents") instanceof List<?> list ? new ArrayList<>(list) : List.of();
        int total = content.get("total") instanceof Number number ? number.intValue() : documents.size();
        return new DossierDocuments(total, Boolean.TRUE.equals(content.get("truncated")), documents);
    }

    /** PDF d'un document ; zia-mcp vérifie l'accès de l'utilisateur au document. */
    public byte[] file(String userId, String conversationId, String externalId, RequestHeaders headers) {
        requireNavs(userId, conversationId);
        requireEnabled();
        return documentClient.pdf(externalId, headers);
    }

    private String requireNavs(String userId, String conversationId) {
        return navs(userId, conversationId).orElseThrow(DossierException::noDossier);
    }

    private void requireEnabled() {
        if (!properties.enabled()) {
            throw DossierException.unavailable();
        }
    }

    private Map<?, ?> callTool(String tool, Map<String, Object> arguments, RequestHeaders headers) {
        requireEnabled();
        McpSchema.CallToolResult result;
        try {
            result = mcpToolProvider.callTool(tool, arguments, headers);
        } catch (RuntimeException e) {
            log.warn("Dossier : appel de {} à zia-mcp en échec ({})", tool, e.getClass().getSimpleName());
            log.debug("Dossier : appel de {} en échec", tool, e);
            throw DossierException.unavailable();
        }
        if (Boolean.TRUE.equals(result.isError())) {
            log.warn("Dossier : {} en erreur côté zia-mcp", tool);
            log.debug("Dossier : résultat de {} en erreur : {}", tool, result.content());
            throw DossierException.unavailable();
        }
        if (!(result.structuredContent() instanceof Map<?, ?> content)) {
            log.warn("Dossier : {} sans contenu structuré", tool);
            throw DossierException.badGateway();
        }
        return content;
    }
}
