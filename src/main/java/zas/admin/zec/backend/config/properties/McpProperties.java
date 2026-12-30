package zas.admin.zec.backend.config.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.List;

/**
 * Client MCP vers le serveur d'outils zia-mcp (V1a).
 *
 * @param enabled        active le client ; désactivé, aucun outil MCP n'est proposé à l'agent
 * @param baseUrl        URL de base du serveur (ex. {@code http://localhost:8089}), obligatoire si {@code enabled}
 * @param endpoint       chemin de l'endpoint MCP Streamable HTTP
 * @param connectTimeout délai de connexion HTTP
 * @param requestTimeout délai maximal d'une requête MCP (initialisation, liste ou appel d'outil)
 * @param toolsCacheTtl  durée de validité de la liste des outils découverts
 * @param retryDelay     délai avant une nouvelle tentative lorsque zia-mcp est injoignable (outils absents du tour)
 * @param tools          outils MCP proposés à l'agent (liste blanche) ; les autres outils du serveur sont ignorés
 */
@ConfigurationProperties(prefix = "zia.mcp")
public record McpProperties(boolean enabled, String baseUrl, String endpoint, Duration connectTimeout,
                            Duration requestTimeout, Duration toolsCacheTtl, Duration retryDelay, List<String> tools) {

    public McpProperties {
        if (enabled && (baseUrl == null || baseUrl.isBlank())) {
            throw new IllegalArgumentException("zia.mcp.base-url est obligatoire lorsque zia.mcp.enabled=true");
        }
        endpoint = endpoint == null || endpoint.isBlank() ? "/zia-mcp/mcp" : endpoint.strip();
        connectTimeout = connectTimeout == null ? Duration.ofSeconds(2) : connectTimeout;
        requestTimeout = requestTimeout == null ? Duration.ofSeconds(40) : requestTimeout;
        toolsCacheTtl = toolsCacheTtl == null ? Duration.ofMinutes(5) : toolsCacheTtl;
        retryDelay = retryDelay == null ? Duration.ofSeconds(30) : retryDelay;
        tools = tools == null ? List.of()
                : tools.stream().map(String::strip).filter(name -> !name.isEmpty()).toList();
    }
}
