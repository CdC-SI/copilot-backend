package zas.admin.zec.backend.actions.translation;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;
import zas.admin.zec.backend.config.ExceptionsHandler;

import java.time.LocalDate;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SourceLanguageControllerTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 1);

    private final SourceLanguageService service = mock(SourceLanguageService.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new SourceLanguageController(service))
                .setControllerAdvice(new ExceptionsHandler())
                .build();
    }

    @Test
    void getAll_returnsTheLanguages() throws Exception {
        when(service.getAll()).thenReturn(List.of(new SourceLanguage("es", DAY, "Testée")));

        mvc.perform(get("/api/translation/source-languages"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].code").value("es"))
                .andExpect(jsonPath("$[0].validatedOn").value("2026-12-01"))
                .andExpect(jsonPath("$[0].remark").value("Testée"));
    }

    @Test
    void create_returns201() throws Exception {
        when(service.create(any())).thenReturn(new SourceLanguage("es", DAY, null));

        mvc.perform(post("/api/translation/source-languages").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"es\",\"validatedOn\":\"2026-12-01\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value("es"));
        verify(service).create(new SourceLanguage("es", DAY, null));
    }

    @Test
    void create_withoutValidationDate_isRejectedBeforeTheService() throws Exception {
        mvc.perform(post("/api/translation/source-languages").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"es\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.MESSAGE").value("La date de validation est obligatoire"));
        verify(service, never()).create(any());
    }

    @Test
    void create_existing_returns409() throws Exception {
        when(service.create(any())).thenThrow(new ResponseStatusException(HttpStatus.CONFLICT, "Langue déjà présente : es"));

        mvc.perform(post("/api/translation/source-languages").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"es\",\"validatedOn\":\"2026-12-01\"}"))
                .andExpect(status().isConflict());
    }

    @Test
    void update_returnsTheLanguage() throws Exception {
        when(service.update("es", new SourceLanguageUpdate(DAY, "Revue"))).thenReturn(new SourceLanguage("es", DAY, "Revue"));

        mvc.perform(put("/api/translation/source-languages/es").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"validatedOn\":\"2026-12-01\",\"remark\":\"Revue\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.remark").value("Revue"));
    }

    @Test
    void delete_returns204() throws Exception {
        mvc.perform(delete("/api/translation/source-languages/es"))
                .andExpect(status().isNoContent());
        verify(service).delete("es");
    }
}
