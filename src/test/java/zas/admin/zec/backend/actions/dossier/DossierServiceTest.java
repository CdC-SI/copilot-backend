package zas.admin.zec.backend.actions.dossier;

import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import zas.admin.zec.backend.config.properties.McpProperties;
import zas.admin.zec.backend.persistence.repository.ConversationDossierRepository;
import zas.admin.zec.backend.tools.mcp.McpToolProvider;
import zas.admin.zec.backend.tools.mcp.McpToolProvider.RequestHeaders;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** F9c : dossier épinglé et appels directs aux outils zia-mcp. */
class DossierServiceTest {

    private static final String NAVS = "756.1234.5678.97";
    private static final RequestHeaders HEADERS = new RequestHeaders("Bearer tok", "fr", "corr-1");

    private final ConversationDossierRepository repository = mock(ConversationDossierRepository.class);
    private final McpToolProvider mcp = mock(McpToolProvider.class);
    private final DossierDocumentClient documentClient = mock(DossierDocumentClient.class);
    private final DossierService service = service(true);

    private DossierService service(boolean enabled) {
        return new DossierService(repository, mcp, documentClient,
                new McpProperties(enabled, "http://mcp", null, null, null, null, null, List.of()));
    }

    private static McpSchema.CallToolResult structured(Object content) {
        return McpSchema.CallToolResult.builder().structuredContent(content).build();
    }

    @Test
    void pin_formatsAndSavesTheNavs_orRejectsAnInvalidOne() {
        assertEquals(NAVS, service.pin("u", "c", "756 1234 5678 97"));
        verify(repository).save(eq("u"), eq("c"), eq(NAVS), any(Instant.class));

        var e = assertThrows(DossierException.class, () -> service.pin("u", "c", "756.1234.5678.98"));
        assertEquals(HttpStatus.BAD_REQUEST, e.getStatus());
        assertEquals("INVALID_NAVS", e.getMessage());
        verifyNoMoreInteractions(repository);
    }

    @Test
    void navsAndUnpin_delegateToTheRepository() {
        when(repository.findNavs("u", "c")).thenReturn(Optional.of(NAVS));

        assertEquals(Optional.of(NAVS), service.navs("u", "c"));
        service.unpin("u", "c");
        verify(repository).delete("u", "c");
    }

    @Test
    void person_passesTheStructuredContentThrough() {
        when(repository.findNavs("u", "c")).thenReturn(Optional.of(NAVS));
        Map<String, Object> person = Map.of("lastName", "Muster", "fictitious", true);
        when(mcp.callTool("get_person_info", Map.of("navs", NAVS), HEADERS))
                .thenReturn(structured(Map.of("person", person)));

        assertEquals(Map.of("person", person), service.person("u", "c", HEADERS));
    }

    @Test
    void person_unknownIsNull() {
        when(repository.findNavs("u", "c")).thenReturn(Optional.of(NAVS));
        var content = new HashMap<String, Object>();
        content.put("person", null);
        when(mcp.callTool(anyString(), anyMap(), any())).thenReturn(structured(content));

        var result = service.person("u", "c", HEADERS);
        assertTrue(result.containsKey("person"));
        assertNull(result.get("person"));
    }

    @Test
    void documents_areListedWithTheMaximumLimit() {
        when(repository.findNavs("u", "c")).thenReturn(Optional.of(NAVS));
        when(mcp.callTool("list_insured_documents", Map.of("navs", NAVS, "limit", 200), HEADERS))
                .thenReturn(structured(Map.of("navs", NAVS, "total", 250, "returned", 200, "truncated", true,
                        "documents", List.of(Map.of("externalId", "e1")))));

        assertEquals(new DossierService.DossierDocuments(250, true, List.of(Map.of("externalId", "e1"))),
                service.documents("u", "c", HEADERS));
    }

    @Test
    void documents_withoutTotalOrList_defaultToTheReturnedOnes() {
        when(repository.findNavs("u", "c")).thenReturn(Optional.of(NAVS));
        when(mcp.callTool(anyString(), anyMap(), any())).thenReturn(structured(Map.of()));

        assertEquals(new DossierService.DossierDocuments(0, false, List.of()), service.documents("u", "c", HEADERS));
    }

    @Test
    void withoutDossier_404AndNoCall() {
        when(repository.findNavs("u", "c")).thenReturn(Optional.empty());

        assertEquals(HttpStatus.NOT_FOUND,
                assertThrows(DossierException.class, () -> service.person("u", "c", HEADERS)).getStatus());
        assertEquals(HttpStatus.NOT_FOUND,
                assertThrows(DossierException.class, () -> service.file("u", "c", "e1", HEADERS)).getStatus());
        verifyNoInteractions(mcp, documentClient);
    }

    @Test
    void mcpDisabled_503() {
        when(repository.findNavs("u", "c")).thenReturn(Optional.of(NAVS));
        var disabled = service(false);

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE,
                assertThrows(DossierException.class, () -> disabled.documents("u", "c", HEADERS)).getStatus());
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE,
                assertThrows(DossierException.class, () -> disabled.file("u", "c", "e1", HEADERS)).getStatus());
        verifyNoInteractions(mcp, documentClient);
    }

    @Test
    void failedCalls_503_andMissingStructuredContent_502() {
        when(repository.findNavs("u", "c")).thenReturn(Optional.of(NAVS));
        when(mcp.callTool(eq("get_person_info"), anyMap(), any()))
                .thenThrow(new IllegalStateException("down"))
                .thenThrow(new McpError(new McpSchema.JSONRPCResponse.JSONRPCError(-32602, "invalid", null)))
                .thenReturn(McpSchema.CallToolResult.builder().addTextContent("Façade indisponible").isError(true).build())
                .thenReturn(McpSchema.CallToolResult.builder().addTextContent("<error>navs</error>").build());

        for (int i = 0; i < 3; i++) {
            assertEquals(HttpStatus.SERVICE_UNAVAILABLE,
                    assertThrows(DossierException.class, () -> service.person("u", "c", HEADERS)).getStatus());
        }
        assertEquals(HttpStatus.BAD_GATEWAY,
                assertThrows(DossierException.class, () -> service.person("u", "c", HEADERS)).getStatus());
    }

    @Test
    void file_isRelayed() {
        when(repository.findNavs("u", "c")).thenReturn(Optional.of(NAVS));
        when(documentClient.pdf("e1", HEADERS)).thenReturn(new byte[]{1});

        assertArrayEquals(new byte[]{1}, service.file("u", "c", "e1", HEADERS));
    }
}
