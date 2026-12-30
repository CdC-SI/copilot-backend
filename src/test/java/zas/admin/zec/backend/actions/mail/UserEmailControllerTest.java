package zas.admin.zec.backend.actions.mail;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import zas.admin.zec.backend.actions.mail.UserEmailService.EmailStatus;
import zas.admin.zec.backend.config.ExceptionsHandler;
import zas.admin.zec.backend.tools.SecurityLogging;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class UserEmailControllerTest {

    private static final TestingAuthenticationToken JDOE = new TestingAuthenticationToken("jdoe", null);

    private final UserEmailService service = mock(UserEmailService.class);
    private final SecurityLogging securityLogging = mock(SecurityLogging.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new UserEmailController(service, securityLogging))
                .setControllerAdvice(new ExceptionsHandler())
                .build();
    }

    @Test
    void status_returnsTheAddressState() throws Exception {
        when(service.status("jdoe")).thenReturn(new EmailStatus("jean.dupont@zas.admin.ch", false, false));

        mvc.perform(get("/api/users/me/email").principal(JDOE))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("jean.dupont@zas.admin.ch"))
                .andExpect(jsonPath("$.verified").value(false))
                .andExpect(jsonPath("$.pending").value(false));
        verify(securityLogging).log(anyString(), any(), anyList());
    }

    @Test
    void requestCode_returns202() throws Exception {
        when(service.requestCode("jdoe", "jean.dupont@zas.admin.ch"))
                .thenReturn(new EmailStatus("jean.dupont@zas.admin.ch", false, true));

        mvc.perform(post("/api/users/me/email").principal(JDOE).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"jean.dupont@zas.admin.ch\"}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.pending").value(true));
    }

    /** Le service contrôle l'activation avant le corps : un corps vide, mail désactivé, donne 404 et non 400. */
    @Test
    void requestCode_disabled_isNotFoundEvenWithABlankAddress() throws Exception {
        when(service.requestCode("jdoe", " ")).thenThrow(new UserEmailException(HttpStatus.NOT_FOUND, "MAIL_DISABLED"));

        mvc.perform(post("/api/users/me/email").principal(JDOE).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\" \"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.MESSAGE").value("MAIL_DISABLED"));
    }

    @Test
    void verify_returnsTheVerifiedAddress() throws Exception {
        when(service.verify("jdoe", "123456")).thenReturn(new EmailStatus("jean.dupont@zas.admin.ch", true, false));

        mvc.perform(post("/api/users/me/email/verify").principal(JDOE).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"123456\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.verified").value(true));
        verify(securityLogging).log(anyString(), any(), anyList());
    }

    @Test
    void verify_wrongCode_keepsTheServiceStatus() throws Exception {
        when(service.verify("jdoe", "000000"))
                .thenThrow(new UserEmailException(HttpStatus.TOO_MANY_REQUESTS, "CODE_ATTEMPTS_EXCEEDED"));

        mvc.perform(post("/api/users/me/email/verify").principal(JDOE).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"000000\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.MESSAGE").value("CODE_ATTEMPTS_EXCEEDED"));
        verify(securityLogging, never()).log(anyString(), any(), anyList());
    }
}
