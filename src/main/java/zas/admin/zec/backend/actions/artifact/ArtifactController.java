package zas.admin.zec.backend.actions.artifact;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import zas.admin.zec.backend.actions.authorize.UserService;
import zas.admin.zec.backend.config.security.RequireUser;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Artefacts d'une conversation (F4a, panneau « Artefacts »), propres à l'utilisateur :
 *
 * <ul>
 *   <li>{@code GET} : liste sans contenu, du plus ancien au plus récent ;</li>
 *   <li>{@code GET /{id}} : détail avec le contenu Markdown ;</li>
 *   <li>{@code PUT /{id}} {@code {"title": "…", "content": "…"}} (champs facultatifs) : édition par l'utilisateur,
 *       400 ({@code ARTIFACT_INVALID}) si un champ fourni est vide ou trop long ;</li>
 *   <li>{@code GET /{id}/export?format=docx|pdf} : fichier à télécharger (F4a2), nommé d'après le titre ; 400 si le format
 *       est inconnu.</li>
 * </ul>
 * Un artefact inconnu, d'une autre conversation ou d'un autre utilisateur donne 404. Les artefacts sont créés par les
 * outils de l'agent.
 */
@RestController
@RequireUser
@RequestMapping("/api/conversations/{conversationId}/artifacts")
public class ArtifactController {

    private final UserService userService;
    private final ArtifactService artifactService;
    private final ArtifactExporter exporter;

    public ArtifactController(UserService userService, ArtifactService artifactService, ArtifactExporter exporter) {
        this.userService = userService;
        this.artifactService = artifactService;
        this.exporter = exporter;
    }

    /** Artefact vu par l'utilisateur ; {@code content} omis dans la liste. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ArtifactView(UUID id, String type, String title, String content, Instant createdAt,
                               Instant updatedAt) {

        static ArtifactView of(Artifact artifact) {
            return new ArtifactView(artifact.id(), artifact.type(), artifact.title(), artifact.content(),
                    artifact.createdAt(), artifact.updatedAt());
        }
    }

    /** Édition par l'utilisateur : champs facultatifs. */
    public record ArtifactUpdate(String title, String content) {}

    @GetMapping
    public ResponseEntity<List<ArtifactView>> list(@PathVariable String conversationId, Authentication authentication) {
        var artifacts = artifactService.list(userId(authentication), conversationId).stream()
                .map(ArtifactView::of)
                .toList();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(artifacts);
    }

    @GetMapping("/{id}")
    public ResponseEntity<ArtifactView> get(@PathVariable String conversationId, @PathVariable UUID id,
                                            Authentication authentication) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ArtifactView.of(artifactService.get(userId(authentication), conversationId, id)));
    }

    @PutMapping("/{id}")
    public ArtifactView update(@PathVariable String conversationId, @PathVariable UUID id,
                               @RequestBody ArtifactUpdate update, Authentication authentication) {
        return ArtifactView.of(artifactService.update(userId(authentication), conversationId, id, update.title(),
                update.content()));
    }

    @GetMapping("/{id}/export")
    public ResponseEntity<byte[]> export(@PathVariable String conversationId, @PathVariable UUID id,
                                         @RequestParam String format, Authentication authentication) {
        var exportFormat = ArtifactExporter.Format.of(format);
        var artifact = artifactService.get(userId(authentication), conversationId, id);
        var filename = filename(artifact.title()) + "." + exportFormat.extension();
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(exportFormat.mediaType()))
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(filename, StandardCharsets.UTF_8).build().toString())
                .cacheControl(CacheControl.noStore())
                .body(exporter.export(artifact, exportFormat));
    }

    /** Nom de fichier tiré du titre : caractères interdits sous Windows remplacés, 100 caractères au plus. */
    static String filename(String title) {
        var name = title.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").strip();
        name = name.length() > 100 ? name.substring(0, 100).strip() : name;
        return name.isEmpty() ? "document" : name;
    }

    private String userId(Authentication authentication) {
        return userService.getUuid(authentication.getName());
    }
}
