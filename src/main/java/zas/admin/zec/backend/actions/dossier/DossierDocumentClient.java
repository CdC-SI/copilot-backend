package zas.admin.zec.backend.actions.dossier;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.HttpClientSettings;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import zas.admin.zec.backend.config.properties.McpProperties;
import zas.admin.zec.backend.observability.CorrelationId;
import zas.admin.zec.backend.tools.mcp.McpToolProvider.RequestHeaders;

/**
 * Relais du PDF d'un document du dossier GED (F9c) : {@code GET /zia-mcp/api/documents/{externalId}/pdf} sur zia-mcp,
 * avec les en-têtes de l'utilisateur ({@code Blue}, {@code Accept-Language}, {@code X-Correlation-Id}) comme les
 * requêtes MCP. 404, 413 et 503 (avec {@code Retry-After}) sont transmis ; zia-mcp injoignable donne 503, toute autre
 * réponse 502.
 */
@Slf4j
@Component
public class DossierDocumentClient {

    static final String PDF_PATH = "/zia-mcp/api/documents/{externalId}/pdf";
    static final String TOKEN_HEADER = "Blue";

    private final RestClient restClient;

    @Autowired
    public DossierDocumentClient(McpProperties properties) {
        this(configure(RestClient.builder(), properties).build());
    }

    DossierDocumentClient(RestClient restClient) {
        this.restClient = restClient;
    }

    static RestClient.Builder configure(RestClient.Builder builder, McpProperties properties) {
        var settings = HttpClientSettings.defaults()
                .withTimeouts(properties.connectTimeout(), properties.requestTimeout());
        if (properties.baseUrl() != null && !properties.baseUrl().isBlank()) {
            builder.baseUrl(properties.baseUrl());
        }
        return builder.requestFactory(ClientHttpRequestFactoryBuilder.detect().build(settings));
    }

    /** Contenu du PDF du document {@code externalId}, pour le compte de l'utilisateur. */
    byte[] pdf(String externalId, RequestHeaders headers) {
        try {
            return restClient.get()
                    .uri(PDF_PATH, externalId)
                    .accept(MediaType.APPLICATION_PDF)
                    .headers(http -> {
                        setHeader(http, TOKEN_HEADER, headers.userToken());
                        setHeader(http, HttpHeaders.ACCEPT_LANGUAGE, headers.language());
                        setHeader(http, CorrelationId.HEADER, headers.correlationId());
                    })
                    .exchange((request, response) -> {
                        int status = response.getStatusCode().value();
                        if (status == HttpStatus.OK.value()) {
                            byte[] body = response.bodyTo(byte[].class);
                            return body == null ? new byte[0] : body;
                        }
                        throw switch (status) {
                            case 404 -> new DossierException(HttpStatus.NOT_FOUND, "DOCUMENT_NOT_FOUND");
                            case 413 -> new DossierException(HttpStatus.PAYLOAD_TOO_LARGE, "DOCUMENT_TOO_LARGE");
                            case 503 -> new DossierException(HttpStatus.SERVICE_UNAVAILABLE, "DOCUMENT_UNAVAILABLE",
                                    response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER));
                            default -> {
                                log.warn("Dossier : PDF refusé par zia-mcp (HTTP {})", status);
                                yield DossierException.badGateway();
                            }
                        };
                    });
        } catch (RestClientException e) {
            log.warn("Dossier : zia-mcp injoignable pour le PDF ({})", e.getClass().getSimpleName());
            log.debug("Dossier : PDF en échec", e);
            throw DossierException.unavailable();
        }
    }

    private static void setHeader(HttpHeaders http, String name, String value) {
        if (value != null && !value.isBlank()) {
            http.set(name, value);
        }
    }
}
