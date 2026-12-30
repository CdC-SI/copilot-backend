package zas.admin.zec.backend.actions.dossier;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import zas.admin.zec.backend.actions.authorize.UserService;
import zas.admin.zec.backend.config.ExceptionsHandler;
import zas.admin.zec.backend.observability.CorrelationId;
import zas.admin.zec.backend.tools.mcp.McpToolProvider.RequestHeaders;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** F9c : contrat HTTP du panneau « Dossier » d'une conversation. */
class DossierControllerTest {

    private static final String BASE = "/api/conversations/{conversationId}/dossier";
    private static final String NAVS = "756.1234.5678.97";
    private static final RequestHeaders HEADERS = new RequestHeaders("Bearer tok", "de", "corr-1");

    private final UserService userService = mock(UserService.class);
    private final DossierService service = mock(DossierService.class);
    private final JwtAuthenticationToken principal = new JwtAuthenticationToken(Jwt.withTokenValue("tok")
            .header("alg", "none").subject("jdoe").build());
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        when(userService.getUuid("jdoe")).thenReturn("user-a");
        MDC.put(CorrelationId.MDC_KEY, "corr-1");
        mvc = MockMvcBuilders.standaloneSetup(new DossierController(userService, service))
                .setControllerAdvice(new ExceptionsHandler())
                .build();
    }

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void getDossier_returnsTheNavs_or204() throws Exception {
        when(service.navs("user-a", "c1")).thenReturn(Optional.of(NAVS));
        when(service.navs("user-a", "c2")).thenReturn(Optional.empty());

        mvc.perform(get(BASE, "c1").principal(principal))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.navs").value(NAVS));
        mvc.perform(get(BASE, "c2").principal(principal))
                .andExpect(status().isNoContent());
    }

    @Test
    void putDossier_returnsTheFormattedNavs_or400() throws Exception {
        when(service.pin("user-a", "c1", "7561234567897")).thenReturn(NAVS);
        when(service.pin("user-a", "c1", "123"))
                .thenThrow(new DossierException(HttpStatus.BAD_REQUEST, "INVALID_NAVS"));

        mvc.perform(put(BASE, "c1").principal(principal).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"navs\":\"7561234567897\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.navs").value(NAVS));
        mvc.perform(put(BASE, "c1").principal(principal).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"navs\":\"123\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.MESSAGE").value("INVALID_NAVS"));
    }

    @Test
    void deleteDossier_returns204() throws Exception {
        mvc.perform(delete(BASE, "c1").principal(principal))
                .andExpect(status().isNoContent());

        verify(service).unpin("user-a", "c1");
    }

    @Test
    void getPerson_passesTheUserHeadersAndReturnsThePerson() throws Exception {
        when(service.person("user-a", "c1", HEADERS)).thenReturn(Map.of("person", Map.of("lastName", "Muster")));
        when(service.person("user-a", "c2", HEADERS)).thenReturn(Collections.singletonMap("person", null));

        mvc.perform(get(BASE + "/person", "c1").principal(principal).header("Accept-Language", "de-CH"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.person.lastName").value("Muster"));
        mvc.perform(get(BASE + "/person", "c2").principal(principal).header("Accept-Language", "de"))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"person\":null}"));
    }

    @Test
    void getDocuments_returnsTheList() throws Exception {
        when(service.documents("user-a", "c1", HEADERS)).thenReturn(new DossierService.DossierDocuments(3, true,
                List.of(Map.of("externalId", "e1"))));

        mvc.perform(get(BASE + "/documents", "c1").principal(principal).header("Accept-Language", "de"))
                .andExpect(status().isOk())
                .andExpect(content().json("""
                        {"total": 3, "truncated": true, "documents": [{"externalId": "e1"}]}""", true));
    }

    @Test
    void missingDossierOrUnavailableService_isReportedWithACode() throws Exception {
        when(service.documents("user-a", "c1", HEADERS)).thenThrow(DossierException.noDossier());
        when(service.person("user-a", "c1", HEADERS)).thenThrow(DossierException.unavailable());

        mvc.perform(get(BASE + "/documents", "c1").principal(principal).header("Accept-Language", "de"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.MESSAGE").value("NO_DOSSIER"));
        mvc.perform(get(BASE + "/person", "c1").principal(principal).header("Accept-Language", "de"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.MESSAGE").value("DOSSIER_SERVICE_UNAVAILABLE"));
    }

    @Test
    void getFile_servesThePdfInlineWithProtectiveHeaders() throws Exception {
        when(service.file("user-a", "c1", "e1", HEADERS)).thenReturn(new byte[]{1, 2, 3});

        mvc.perform(get(BASE + "/documents/{externalId}/file", "c1", "e1").principal(principal)
                        .header("Accept-Language", "de"))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_PDF))
                .andExpect(content().bytes(new byte[]{1, 2, 3}))
                .andExpect(header().string("Content-Disposition", containsString("inline")))
                .andExpect(header().string("Content-Disposition", containsString("e1.pdf")))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Content-Security-Policy", "sandbox"))
                .andExpect(header().string("Cache-Control", "no-store"));
    }

    @Test
    void getFile_relaysRetryAfterAsJsonError() throws Exception {
        when(service.file("user-a", "c1", "e1", HEADERS)).thenThrow(
                new DossierException(HttpStatus.SERVICE_UNAVAILABLE, "DOCUMENT_UNAVAILABLE", "5"));

        mvc.perform(get(BASE + "/documents/{externalId}/file", "c1", "e1").principal(principal)
                        .header("Accept-Language", "de").accept(MediaType.APPLICATION_PDF))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "5"))
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.MESSAGE").value("DOCUMENT_UNAVAILABLE"));
    }
}
