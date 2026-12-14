package zas.admin.zec.backend.actions.artifact;

import org.springframework.http.HttpStatus;

/**
 * Requête refusée sur un artefact (F4a), rendue par {@code ExceptionsHandler} : statut et code court ({@code MESSAGE}).
 * {@link #detail()} explique le refus à l'agent quand il vient d'un outil.
 */
public class ArtifactException extends RuntimeException {

    private final HttpStatus status;
    private final String detail;

    ArtifactException(HttpStatus status, String code, String detail) {
        super(code);
        this.status = status;
        this.detail = detail;
    }

    public static ArtifactException notFound() {
        return new ArtifactException(HttpStatus.NOT_FOUND, "ARTIFACT_NOT_FOUND", "Document introuvable.");
    }

    public static ArtifactException invalid(String detail) {
        return new ArtifactException(HttpStatus.BAD_REQUEST, "ARTIFACT_INVALID", detail);
    }

    public HttpStatus getStatus() {
        return status;
    }

    public String detail() {
        return detail;
    }
}
