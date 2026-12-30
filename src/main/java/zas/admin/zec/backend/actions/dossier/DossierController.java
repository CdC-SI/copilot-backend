package zas.admin.zec.backend.actions.dossier;

import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import zas.admin.zec.backend.actions.authorize.UserService;
import zas.admin.zec.backend.config.security.RequireDossierAccess;
import zas.admin.zec.backend.config.security.UserToken;
import zas.admin.zec.backend.observability.CorrelationId;
import zas.admin.zec.backend.tools.mcp.McpToolProvider.RequestHeaders;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;

/**
 * Dossier d'un assuré épinglé à une conversation (F9c, panneau « Dossier »), propre à l'utilisateur :
 *
 * <ul>
 *   <li>{@code GET} : {@code {"navs": "756.XXXX.XXXX.XX"}}, 204 sans dossier ; {@code PUT} {@code {"navs": "…"}}
 *       (400 si invalide) ; {@code DELETE} : 204 ;</li>
 *   <li>{@code GET /person}, {@code GET /documents} : données servies par zia-mcp ;</li>
 *   <li>{@code GET /documents/{externalId}/file} : PDF en ligne ({@code nosniff}, {@code CSP: sandbox},
 *       {@code no-store}).</li>
 * </ul>
 * Sans dossier : 404 ; zia-mcp désactivé ou en échec : 503 (voir {@link DossierException}). Réservé aux utilisateurs
 * ayant un rôle Gaime (F9g, 403 sinon).
 */
@RestController
@RequireDossierAccess
@RequestMapping("/api/conversations/{conversationId}/dossier")
public class DossierController {

    private final UserService userService;
    private final DossierService dossierService;

    public DossierController(UserService userService, DossierService dossierService) {
        this.userService = userService;
        this.dossierService = dossierService;
    }

    /** NAVS du dossier épinglé (requête et réponse). */
    public record Dossier(String navs) {}

    @GetMapping
    public ResponseEntity<Dossier> getDossier(@PathVariable String conversationId, Authentication authentication) {
        var userId = userService.getUuid(authentication.getName());
        return dossierService.navs(userId, conversationId)
                .map(navs -> ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Dossier(navs)))
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @PutMapping
    public ResponseEntity<Dossier> pinDossier(@PathVariable String conversationId, @RequestBody Dossier dossier,
                                              Authentication authentication) {
        var userId = userService.getUuid(authentication.getName());
        return ResponseEntity.ok(new Dossier(dossierService.pin(userId, conversationId, dossier.navs())));
    }

    @DeleteMapping
    public ResponseEntity<Void> unpinDossier(@PathVariable String conversationId, Authentication authentication) {
        var userId = userService.getUuid(authentication.getName());
        dossierService.unpin(userId, conversationId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/person")
    public ResponseEntity<Map<String, Object>> getPerson(@PathVariable String conversationId,
                                                         Authentication authentication, Locale locale) {
        var userId = userService.getUuid(authentication.getName());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(dossierService.person(userId, conversationId, headers(authentication, locale)));
    }

    @GetMapping("/documents")
    public ResponseEntity<DossierService.DossierDocuments> getDocuments(@PathVariable String conversationId,
                                                                        Authentication authentication,
                                                                        Locale locale) {
        var userId = userService.getUuid(authentication.getName());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(dossierService.documents(userId, conversationId, headers(authentication, locale)));
    }

    @GetMapping("/documents/{externalId}/file")
    public ResponseEntity<byte[]> getDocumentFile(@PathVariable String conversationId, @PathVariable String externalId,
                                                  Authentication authentication, Locale locale) {
        var userId = userService.getUuid(authentication.getName());
        byte[] pdf = dossierService.file(userId, conversationId, externalId, headers(authentication, locale));
        var disposition = ContentDisposition.inline().filename(externalId + ".pdf", StandardCharsets.UTF_8).build();
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Security-Policy", "sandbox")
                .cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_PDF)
                .body(pdf);
    }

    private static RequestHeaders headers(Authentication authentication, Locale locale) {
        return new RequestHeaders(UserToken.bearer(authentication), locale.getLanguage(), CorrelationId.current());
    }
}
