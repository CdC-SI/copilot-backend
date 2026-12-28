package zas.admin.zec.backend.actions.mail;

import ch.admin.zas.jweb.securityevents.core.utils.OPDOOperation;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import zas.admin.zec.backend.actions.mail.UserEmailService.EmailStatus;
import zas.admin.zec.backend.config.security.RequireUser;
import zas.admin.zec.backend.tools.OpdoPersonalData;
import zas.admin.zec.backend.tools.SecurityLogging;

import java.util.List;

/** Adresse mail de l'utilisateur courant (F25a) ; 404 si l'envoi de mails est désactivé. */
@RestController
@RequestMapping("/api/users/me/email")
@RequireUser
public class UserEmailController {

    public record EmailRequest(@NotBlank(message = "L'adresse mail est obligatoire") String email) {}

    public record CodeRequest(@NotBlank(message = "Le code est obligatoire") String code) {}

    private final UserEmailService service;
    private final SecurityLogging securityLogging;

    public UserEmailController(UserEmailService service, SecurityLogging securityLogging) {
        this.service = service;
        this.securityLogging = securityLogging;
    }

    @GetMapping
    public EmailStatus status(Authentication authentication) {
        var status = service.status(authentication.getName());
        log("Lecture de l'adresse mail de l'utilisateur", OPDOOperation.READING, status);
        return status;
    }

    /** Envoie un code de validation à l'adresse. */
    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    public EmailStatus requestCode(@RequestBody @Valid EmailRequest request, Authentication authentication) {
        return service.requestCode(authentication.getName(), request.email());
    }

    @PostMapping("/verify")
    public EmailStatus verify(@RequestBody @Valid CodeRequest request, Authentication authentication) {
        var status = service.verify(authentication.getName(), request.code());
        log("Validation de l'adresse mail de l'utilisateur", OPDOOperation.REGISTRATION, status);
        return status;
    }

    private void log(String message, OPDOOperation operation, EmailStatus status) {
        securityLogging.log(message, operation, List.of(OpdoPersonalData.builder().field("email", status.email()).build()));
    }
}
