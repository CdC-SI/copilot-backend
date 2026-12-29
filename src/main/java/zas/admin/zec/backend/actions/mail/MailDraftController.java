package zas.admin.zec.backend.actions.mail;

import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import zas.admin.zec.backend.actions.artifact.ArtifactController;
import zas.admin.zec.backend.actions.authorize.UserService;
import zas.admin.zec.backend.config.security.RequireUser;

import java.nio.charset.StandardCharsets;

/**
 * {@code POST /api/conversations/{conversationId}/mail/draft} (F25d) : brouillon relu dans la carte de {@code send_email}
 * ({@link MailDraftService.Draft}), rendu en {@code .eml} à ouvrir dans Outlook, nommé d'après l'objet. 400 si une
 * adresse est mal formée ({@code EMAIL_INVALID}) ou si une pièce jointe est refusée ; 404 si les mails sont désactivés.
 */
@RestController
@RequireUser
public class MailDraftController {

    static final MediaType EML = MediaType.parseMediaType("message/rfc822");

    private final UserService userService;
    private final MailDraftService mailDraftService;

    public MailDraftController(UserService userService, MailDraftService mailDraftService) {
        this.userService = userService;
        this.mailDraftService = mailDraftService;
    }

    @PostMapping("/api/conversations/{conversationId}/mail/draft")
    public ResponseEntity<byte[]> draft(@PathVariable String conversationId, @RequestBody MailDraftService.Draft draft,
                                        Authentication authentication) {
        var eml = mailDraftService.eml(userService.getUuid(authentication.getName()), conversationId, draft);
        var filename = ArtifactController.filename(draft.subject() == null ? "" : draft.subject()) + ".eml";
        return ResponseEntity.ok()
                .contentType(EML)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(filename, StandardCharsets.UTF_8).build().toString())
                .cacheControl(CacheControl.noStore())
                .body(eml);
    }
}
