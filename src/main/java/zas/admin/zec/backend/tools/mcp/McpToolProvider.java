package zas.admin.zec.backend.tools.mcp;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import zas.admin.zec.backend.config.properties.McpProperties;
import zas.admin.zec.backend.observability.CorrelationId;

import java.net.http.HttpRequest;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Outils du serveur MCP zia-mcp (V1a), proposés à l'agent à côté des tools natifs.
 *
 * <p>Le client MCP (Streamable HTTP, serveur sans état) est créé et initialisé paresseusement au premier tour qui en a
 * besoin. La liste des outils, filtrée par la liste blanche {@link McpProperties#tools()}, est gardée en cache
 * ({@link McpProperties#toolsCacheTtl()}). Si zia-mcp est injoignable, les outils MCP sont simplement absents du tour
 * (avertissement journalisé) et la découverte n'est retentée qu'après {@link McpProperties#retryDelay()} : le chat
 * reste disponible.</p>
 *
 * <p>Chaque requête MCP (initialisation et liste comprises : zia-mcp exige un jeton sur toutes ses requêtes) porte les
 * en-têtes de l'utilisateur pour le compte duquel elle est faite : {@code Blue} (jeton), {@code Accept-Language} et
 * {@code X-Correlation-Id}. Ils transitent par le contexte de transport du SDK, renseigné à partir de
 * {@link RequestHeaders} sur le thread appelant.</p>
 */
@Slf4j
@Component
public class McpToolProvider implements DisposableBean {

    static final String TOKEN_HEADER = "Blue";
    static final String LANGUAGE_HEADER = "Accept-Language";
    private static final String TOKEN_KEY = "zia.token";
    private static final String LANGUAGE_KEY = "zia.language";
    private static final String CORRELATION_KEY = "zia.correlation";
    private static final ThreadLocal<RequestHeaders> CURRENT = new ThreadLocal<>();

    private final McpProperties properties;
    private final Clock clock;

    private McpSyncClient client;
    private List<McpSchema.Tool> tools;
    private Instant toolsExpireAt = Instant.MIN;
    private Instant retryAt = Instant.MIN;

    @Autowired
    public McpToolProvider(McpProperties properties) {
        this(properties, Clock.systemUTC());
    }

    McpToolProvider(McpProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
    }

    /** En-têtes d'une requête MCP faite pour le compte d'un utilisateur (valeurs absentes : en-tête omis). */
    public record RequestHeaders(String userToken, String language, String correlationId) {
    }

    /**
     * Outils MCP proposés pour un tour, dans l'ordre de la liste blanche. Appel potentiellement bloquant (découverte
     * des outils à l'expiration du cache).
     *
     * @return liste vide si le client est désactivé ou si zia-mcp est injoignable (jamais d'exception)
     */
    public List<ToolCallback> toolCallbacks(String userToken, String language) {
        if (!properties.enabled() || properties.tools().isEmpty()) {
            return List.of();
        }
        RequestHeaders headers = new RequestHeaders(userToken, language, CorrelationId.current());
        return availableTools(headers).stream()
                .<ToolCallback>map(tool -> new McpToolCallback(tool, this))
                .toList();
    }

    synchronized List<McpSchema.Tool> availableTools(RequestHeaders headers) {
        Instant now = clock.instant();
        if (tools != null && now.isBefore(toolsExpireAt)) {
            return tools;
        }
        if (now.isBefore(retryAt)) {
            return List.of();
        }
        try {
            List<McpSchema.Tool> served = withHeaders(headers, this::listServedTools);
            tools = allowlisted(served);
            toolsExpireAt = now.plus(properties.toolsCacheTtl());
            log.info("zia-mcp : {} outil(s) proposé(s) à l'agent {}", tools.size(),
                    tools.stream().map(McpSchema.Tool::name).toList());
            return tools;
        } catch (RuntimeException e) {
            log.warn("zia-mcp injoignable ({}) : outils MCP absents des tours, nouvel essai dans {}",
                    describe(e), properties.retryDelay());
            log.debug("Découverte des outils zia-mcp en échec", e);
            if (client != null) {
                discardClient(client);
            }
            // Délai compté depuis l'échec : une découverte qui expire après le timeout ne doit pas être relancée aussitôt.
            retryAt = clock.instant().plus(properties.retryDelay());
            return List.of();
        }
    }

    /**
     * Appelle un outil pour le compte de l'utilisateur. Une erreur de transport invalide le client (réinitialisé au
     * tour suivant) ; une erreur de protocole ({@link McpError}) le laisse intact. Utilisé par les callbacks de l'agent
     * et, hors liste blanche, par le panneau « Dossier » (F9c).
     */
    public McpSchema.CallToolResult callTool(String name, Map<String, Object> arguments, RequestHeaders headers) {
        return withHeaders(headers, () -> {
            McpSyncClient current = initializedClient();
            try {
                return current.callTool(new McpSchema.CallToolRequest(name, arguments));
            } catch (McpError e) {
                throw e;
            } catch (RuntimeException e) {
                discardClient(current);
                throw e;
            }
        });
    }

    private List<McpSchema.Tool> listServedTools() {
        // Le client SDK parcourt lui-même toutes les pages (nextCursor).
        return initializedClient().listTools().tools();
    }

    private List<McpSchema.Tool> allowlisted(List<McpSchema.Tool> served) {
        Map<String, McpSchema.Tool> byName = new HashMap<>();
        served.forEach(tool -> byName.put(tool.name(), tool));
        List<McpSchema.Tool> selected = new ArrayList<>();
        for (String name : properties.tools()) {
            McpSchema.Tool tool = byName.get(name);
            if (tool == null) {
                log.warn("zia-mcp : l'outil {} de la liste blanche n'est pas servi", name);
            } else {
                selected.add(tool);
            }
        }
        return List.copyOf(selected);
    }

    private synchronized McpSyncClient initializedClient() {
        if (client == null) {
            McpSyncClient created = McpClient.sync(transport())
                    .clientInfo(new McpSchema.Implementation("copilot-backend", "1.0.0"))
                    .requestTimeout(properties.requestTimeout())
                    .initializationTimeout(properties.requestTimeout())
                    .transportContextProvider(McpToolProvider::currentTransportContext)
                    .build();
            try {
                created.initialize();
            } catch (RuntimeException e) {
                closeQuietly(created);
                throw e;
            }
            client = created;
        }
        return client;
    }

    private HttpClientStreamableHttpTransport transport() {
        return HttpClientStreamableHttpTransport.builder(properties.baseUrl())
                .endpoint(properties.endpoint())
                .connectTimeout(properties.connectTimeout())
                .httpRequestCustomizer((builder, method, uri, body, context) -> applyHeaders(builder, context))
                .build();
    }

    static void applyHeaders(HttpRequest.Builder builder, McpTransportContext context) {
        setHeader(builder, TOKEN_HEADER, context.get(TOKEN_KEY));
        setHeader(builder, LANGUAGE_HEADER, context.get(LANGUAGE_KEY));
        setHeader(builder, CorrelationId.HEADER, context.get(CORRELATION_KEY));
    }

    private static void setHeader(HttpRequest.Builder builder, String name, Object value) {
        if (value instanceof String text && !text.isBlank()) {
            builder.setHeader(name, text);
        }
    }

    static McpTransportContext currentTransportContext() {
        RequestHeaders headers = CURRENT.get();
        if (headers == null) {
            return McpTransportContext.EMPTY;
        }
        Map<String, Object> values = new HashMap<>();
        putIfPresent(values, TOKEN_KEY, headers.userToken());
        putIfPresent(values, LANGUAGE_KEY, headers.language());
        putIfPresent(values, CORRELATION_KEY, headers.correlationId());
        return McpTransportContext.create(values);
    }

    private static void putIfPresent(Map<String, Object> values, String key, String value) {
        if (value != null) {
            values.put(key, value);
        }
    }

    private static <T> T withHeaders(RequestHeaders headers, Supplier<T> action) {
        CURRENT.set(headers);
        try {
            return action.get();
        } finally {
            CURRENT.remove();
        }
    }

    /** Oublie le client en échec (s'il est toujours le client courant) et la liste des outils, puis le ferme. */
    private synchronized void discardClient(McpSyncClient failed) {
        if (client != failed) {
            return;
        }
        client = null;
        tools = null;
        toolsExpireAt = Instant.MIN;
        closeQuietly(failed);
    }

    private static void closeQuietly(McpSyncClient mcpClient) {
        try {
            mcpClient.close();
        } catch (RuntimeException e) {
            log.debug("Fermeture du client zia-mcp en échec", e);
        }
    }

    static String describe(Throwable e) {
        return McpError.findRootCause(e).getClass().getSimpleName();
    }

    @Override
    public synchronized void destroy() {
        if (client != null) {
            discardClient(client);
        }
    }
}
