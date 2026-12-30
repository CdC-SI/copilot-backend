package zas.admin.zec.backend.actions.dossier;

import org.springframework.http.HttpStatus;

/**
 * Échec d'une requête du panneau « Dossier » (F9c), rendu par {@code ExceptionsHandler} : statut, code court
 * ({@code MESSAGE}) et, pour un 503 transmis par zia-mcp, l'en-tête {@code Retry-After}.
 */
public class DossierException extends RuntimeException {

    private final HttpStatus status;
    private final String retryAfter;

    DossierException(HttpStatus status, String code, String retryAfter) {
        super(code);
        this.status = status;
        this.retryAfter = retryAfter;
    }

    DossierException(HttpStatus status, String code) {
        this(status, code, null);
    }

    static DossierException noDossier() {
        return new DossierException(HttpStatus.NOT_FOUND, "NO_DOSSIER");
    }

    static DossierException unavailable() {
        return new DossierException(HttpStatus.SERVICE_UNAVAILABLE, "DOSSIER_SERVICE_UNAVAILABLE");
    }

    static DossierException badGateway() {
        return new DossierException(HttpStatus.BAD_GATEWAY, "DOSSIER_SERVICE_ERROR");
    }

    public HttpStatus getStatus() {
        return status;
    }

    /** Valeur de {@code Retry-After} à renvoyer, ou {@code null}. */
    public String getRetryAfter() {
        return retryAfter;
    }
}
