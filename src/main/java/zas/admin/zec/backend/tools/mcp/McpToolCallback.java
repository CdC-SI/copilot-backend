package zas.admin.zec.backend.tools.mcp;

import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.execution.ToolExecutionException;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import zas.admin.zec.backend.observability.CorrelationId;
import zas.admin.zec.backend.tools.ToolCallBudget;
import zas.admin.zec.backend.tools.ToolContextKeys;

import java.util.Map;
import java.util.stream.Collectors;

/**
 * Callback Spring AI d'un outil zia-mcp. Remplace {@code SyncMcpToolCallback} de Spring AI pour : ne transmettre
 * aucune donnée du {@link ToolContext} au serveur (le jeton passe en en-tête, jamais dans {@code _meta}), garder le
 * nom de l'outil tel quel, renvoyer au LLM le texte brut du résultat (balises {@code <error>},
 * {@code <no_document_found>} reconnues par le {@code ToolCallRecorder}) et décompter le budget d'appels du tour.
 *
 * <p>Un résultat MCP en erreur ({@code isError}) ou un serveur injoignable lève une {@link ToolExecutionException} :
 * l'appel est journalisé en erreur et le LLM reçoit le message (lisible, sans détail technique).</p>
 */
@Slf4j
final class McpToolCallback implements ToolCallback {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final TypeReference<Map<String, Object>> ARGUMENTS = new TypeReference<>() {};

    private final ToolDefinition definition;
    private final McpToolProvider provider;

    McpToolCallback(McpSchema.Tool tool, McpToolProvider provider) {
        this.definition = ToolDefinition.builder()
                .name(tool.name())
                .description(tool.description() == null ? tool.name() : tool.description())
                .inputSchema(JSON.writeValueAsString(tool.inputSchema()))
                .build();
        this.provider = provider;
    }

    @Override
    public ToolDefinition getToolDefinition() {
        return definition;
    }

    @Override
    public String call(String toolInput) {
        return call(toolInput, null);
    }

    @Override
    public String call(String toolInput, ToolContext toolContext) {
        Map<String, Object> context = toolContext == null ? Map.of() : toolContext.getContext();
        String name = definition.name();
        if (!ToolCallBudget.tryAcquire(context, name)) {
            return ToolCallBudget.EXHAUSTED_MESSAGE;
        }
        Map<String, Object> arguments;
        try {
            arguments = toolInput == null || toolInput.isBlank() ? Map.of() : JSON.readValue(toolInput, ARGUMENTS);
        } catch (JacksonException e) {
            return "<error>Arguments invalides : un objet JSON est attendu.</error>";
        }
        McpToolProvider.RequestHeaders headers = new McpToolProvider.RequestHeaders(
                asString(context.get(ToolContextKeys.CTX_USER_TOKEN)),
                asString(context.get(ToolContextKeys.CTX_LANGUAGE)),
                CorrelationId.current());

        McpSchema.CallToolResult result;
        try {
            result = provider.callTool(name, arguments, headers);
        } catch (McpError e) {
            log.warn("Outil MCP {} : requête rejetée par zia-mcp (erreur JSON-RPC)", name);
            log.debug("Outil MCP {} : erreur JSON-RPC", name, e);
            throw failure("L'outil " + name + " a rejeté la requête. Répondre sans son résultat.");
        } catch (RuntimeException e) {
            log.warn("Outil MCP {} : zia-mcp injoignable ({})", name, McpToolProvider.describe(e));
            log.debug("Outil MCP {} en échec", name, e);
            throw failure("Le service d'outils zia-mcp est momentanément indisponible : l'outil " + name
                    + " n'a pas pu être exécuté. Répondre sans son résultat et l'indiquer à l'utilisateur.");
        }

        String text = text(result);
        if (Boolean.TRUE.equals(result.isError())) {
            throw failure(text.isBlank() ? "L'outil " + name + " a échoué." : text);
        }
        return text;
    }

    private ToolExecutionException failure(String message) {
        return new ToolExecutionException(definition, new IllegalStateException(message));
    }

    private static String text(McpSchema.CallToolResult result) {
        if (result.content() == null) {
            return "";
        }
        return result.content().stream()
                .filter(McpSchema.TextContent.class::isInstance)
                .map(content -> ((McpSchema.TextContent) content).text())
                .collect(Collectors.joining("\n"));
    }

    private static String asString(Object value) {
        return value instanceof String text ? text : null;
    }
}
