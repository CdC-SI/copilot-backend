package zas.admin.zec.backend.actions.dossier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import zas.admin.zec.backend.config.properties.McpProperties;
import zas.admin.zec.backend.tools.mcp.McpToolProvider.RequestHeaders;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/** F9c : relais du PDF d'un document du dossier depuis zia-mcp. */
class DossierDocumentClientTest {

    private static final String URL = "http://mcp/zia-mcp/api/documents/e%201/pdf";
    private static final RequestHeaders HEADERS = new RequestHeaders("Bearer tok", "it", "corr-1");

    private MockRestServiceServer server;
    private DossierDocumentClient client;

    @BeforeEach
    void setUp() {
        var properties = new McpProperties(true, "http://mcp", null, null, null, null, null, List.of());
        RestClient.Builder builder = DossierDocumentClient.configure(RestClient.builder(), properties);
        server = MockRestServiceServer.bindTo(builder).build();
        client = new DossierDocumentClient(builder.build());
    }

    @Test
    void relaysThePdfWithTheUserHeaders() {
        server.expect(requestTo(URL))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("Blue", "Bearer tok"))
                .andExpect(header(HttpHeaders.ACCEPT_LANGUAGE, "it"))
                .andExpect(header("X-Correlation-Id", "corr-1"))
                .andRespond(withSuccess(new byte[]{1, 2}, MediaType.APPLICATION_PDF));

        assertArrayEquals(new byte[]{1, 2}, client.pdf("e 1", HEADERS));
        server.verify();
    }

    @Test
    void omitsUnknownHeaders() {
        server.expect(requestTo(URL))
                .andExpect(headerDoesNotExist("Blue"))
                .andExpect(headerDoesNotExist(HttpHeaders.ACCEPT_LANGUAGE))
                .andRespond(withSuccess());

        assertArrayEquals(new byte[0], client.pdf("e 1", new RequestHeaders(null, " ", null)));
    }

    @Test
    void relaysNotFoundTooLargeAndUnavailableWithRetryAfter() {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.NOT_FOUND));
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.PAYLOAD_TOO_LARGE));
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, "10"));

        var notFound = assertThrows(DossierException.class, () -> client.pdf("e 1", HEADERS));
        assertEquals(HttpStatus.NOT_FOUND, notFound.getStatus());
        assertEquals("DOCUMENT_NOT_FOUND", notFound.getMessage());
        assertEquals(HttpStatus.PAYLOAD_TOO_LARGE,
                assertThrows(DossierException.class, () -> client.pdf("e 1", HEADERS)).getStatus());
        var unavailable = assertThrows(DossierException.class, () -> client.pdf("e 1", HEADERS));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, unavailable.getStatus());
        assertEquals("10", unavailable.getRetryAfter());
    }

    @Test
    void otherStatus_502_andUnreachable_503() {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.FORBIDDEN));
        server.expect(requestTo(URL)).andRespond(withException(new IOException("refused")));

        assertEquals(HttpStatus.BAD_GATEWAY,
                assertThrows(DossierException.class, () -> client.pdf("e 1", HEADERS)).getStatus());
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE,
                assertThrows(DossierException.class, () -> client.pdf("e 1", HEADERS)).getStatus());
    }

    @Test
    void withoutBaseUrlTheClientCanStillBeBuilt() {
        assertNotNull(new DossierDocumentClient(new McpProperties(false, null, null, null, null, null, null, null)));
    }
}
