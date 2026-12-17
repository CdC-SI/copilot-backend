package zas.admin.zec.backend.actions.artifact;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import zas.admin.zec.backend.actions.authorize.UserService;
import zas.admin.zec.backend.config.ExceptionsHandler;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** F4a : contrat HTTP des artefacts d'une conversation. */
class ArtifactControllerTest {

    private static final UUID ID = UUID.randomUUID();
    private static final String PATH = "/api/conversations/conv-1/artifacts";

    private final UserService userService = mock(UserService.class);
    private final ArtifactService service = mock(ArtifactService.class);
    private final JwtAuthenticationToken principal = new JwtAuthenticationToken(Jwt.withTokenValue("tok")
            .header("alg", "none").subject("jdoe").build());
    private final Artifact document = new Artifact(ID, "user-a", "conv-1", Artifact.DOCUMENT, "Courrier", "# Texte",
            Instant.parse("2026-01-01T10:00:00Z"), Instant.parse("2026-01-01T10:05:00Z"));
    private final Artifact presentation = new Artifact(ID, "user-a", "conv-1", Artifact.PRESENTATION, "Rente AI",
            "{\"slides\":[{\"layout\":\"title\",\"title\":\"Rente AI\"},{\"title\":\"Points\",\"bullets\":[\"Un\"]}]}",
            document.createdAt(), document.updatedAt());
    private static final PresentationRenderer RENDERER = new PresentationRenderer();
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        when(userService.getUuid("jdoe")).thenReturn("user-a");
        mvc = MockMvcBuilders.standaloneSetup(new ArtifactController(userService, service, new ArtifactExporter(),
                        RENDERER))
                .setControllerAdvice(new ExceptionsHandler())
                .build();
    }

    @Test
    void list_returnsTheArtifactsWithoutContent() throws Exception {
        when(service.list("user-a", "conv-1")).thenReturn(List.of(new Artifact(ID, "user-a", "conv-1",
                Artifact.DOCUMENT, "Courrier", null, document.createdAt(), document.updatedAt())));

        mvc.perform(get(PATH).principal(principal))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$[0].id").value(ID.toString()))
                .andExpect(jsonPath("$[0].type").value("document"))
                .andExpect(jsonPath("$[0].title").value("Courrier"))
                .andExpect(jsonPath("$[0].updatedAt").exists())
                .andExpect(jsonPath("$[0].content").doesNotExist())
                .andExpect(jsonPath("$[0].userId").doesNotExist());
    }

    @Test
    void get_returnsTheContent_or404() throws Exception {
        when(service.get("user-a", "conv-1", ID)).thenReturn(document);
        var unknown = UUID.randomUUID();
        when(service.get("user-a", "conv-1", unknown)).thenThrow(ArtifactException.notFound());

        mvc.perform(get(PATH + "/{id}", ID).principal(principal))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.content").value("# Texte"));
        mvc.perform(get(PATH + "/{id}", unknown).principal(principal))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.MESSAGE").value("ARTIFACT_NOT_FOUND"));
    }

    @Test
    void update_savesTheUserEdit_or400() throws Exception {
        when(service.update("user-a", "conv-1", ID, "Courrier", "# Texte")).thenReturn(document);
        when(service.update("user-a", "conv-1", ID, " ", null)).thenThrow(ArtifactException.invalid("Titre vide."));

        mvc.perform(put(PATH + "/{id}", ID).principal(principal).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Courrier\",\"content\":\"# Texte\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("Courrier"));
        mvc.perform(put(PATH + "/{id}", ID).principal(principal).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\" \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.MESSAGE").value("ARTIFACT_INVALID"));
    }
    @Test
    void export_returnsTheFileNamedAfterTheTitle_or400() throws Exception {
        var exported = new Artifact(ID, "user-a", "conv-1", Artifact.DOCUMENT, "Décision: rente/AI", "# Texte",
                document.createdAt(), document.updatedAt());
        when(service.get("user-a", "conv-1", ID)).thenReturn(exported);

        mvc.perform(get(PATH + "/{id}/export", ID).param("format", "pdf").principal(principal))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "application/pdf"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Content-Disposition", containsString("D%C3%A9cision_%20rente_AI.pdf")))
                .andExpect(content().string(startsWith("%PDF")));
        mvc.perform(get(PATH + "/{id}/export", ID).param("format", "docx").principal(principal))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", ArtifactExporter.Format.DOCX.mediaType()));
        mvc.perform(get(PATH + "/{id}/export", ID).param("format", "odt").principal(principal)
                        .accept(MediaType.APPLICATION_PDF))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.MESSAGE").value("ARTIFACT_INVALID"));
    }

    @Test
    void export_ofAPresentation_isAPptx_only() throws Exception {
        when(service.get("user-a", "conv-1", ID)).thenReturn(presentation);

        mvc.perform(get(PATH + "/{id}/export", ID).param("format", "PPTX").principal(principal))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", containsString("presentationml.presentation")))
                .andExpect(header().string("Content-Disposition", containsString("Rente AI.pptx")))
                .andExpect(content().string(startsWith("PK")));
        mvc.perform(get(PATH + "/{id}/export", ID).param("format", "docx").principal(principal))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.MESSAGE").value("ARTIFACT_INVALID"));

        when(service.get("user-a", "conv-1", ID)).thenReturn(document);
        mvc.perform(get(PATH + "/{id}/export", ID).param("format", "pptx").principal(principal))
                .andExpect(status().isBadRequest());
    }

    @Test
    void slide_returnsAPngWithAnETag_then304() throws Exception {
        when(service.get("user-a", "conv-1", ID)).thenReturn(presentation);

        var etag = mvc.perform(get(PATH + "/{id}/slides/{number}", ID, 2).principal(principal))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "image/png"))
                .andExpect(header().string("Cache-Control", containsString("no-cache")))
                .andReturn().getResponse().getHeader("ETag");
        mvc.perform(get(PATH + "/{id}/slides/{number}", ID, 2).principal(principal).header("If-None-Match", etag))
                .andExpect(status().isNotModified());
        mvc.perform(get(PATH + "/{id}/slides/{number}", ID, 3).principal(principal))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.MESSAGE").value("ARTIFACT_INVALID"));
        mvc.perform(get(PATH + "/{id}/slides/{number}", ID, 3).principal(principal).header("If-None-Match", "*"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void slide_ofADocument_is400() throws Exception {
        when(service.get("user-a", "conv-1", ID)).thenReturn(document);

        mvc.perform(get(PATH + "/{id}/slides/{number}", ID, 1).principal(principal))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.MESSAGE").value("ARTIFACT_INVALID"));
    }

    @Test
    void filename_isSanitizedAndBounded() {
        assertEquals("a_b_c", ArtifactController.filename("a/b:c"));
        assertEquals("document", ArtifactController.filename("   "));
        assertEquals(100, ArtifactController.filename("x".repeat(150)).length());
    }
}