package zas.admin.zec.backend.actions.translate;

import ch.admin.zas.jweb.zia.exception.TranslationJobFailedException;
import ch.admin.zas.jweb.zia.exception.TranslationResultExpiredException;
import ch.admin.zas.jweb.zia.exception.TranslationTimeoutException;
import ch.admin.zas.jweb.zia.exception.ZiaAuthenticationException;
import ch.admin.zas.jweb.zia.exception.ZiaException;
import ch.admin.zas.jweb.zia.exception.ZiaServiceException;

/** Message destiné à l'utilisateur pour un échec de zia-translation (F7). */
public final class TranslationErrors {

    static final String SESSION_EXPIRED = "Votre session a expiré : relancez la traduction.";
    static final String FORBIDDEN = "Vous n'avez pas accès au service de traduction.";
    static final String REJECTED = "Le service de traduction a refusé le document";
    static final String JOB_FAILED = "La traduction a échoué.";
    static final String TIMEOUT = "La traduction n'a pas abouti dans le délai imparti.";
    static final String EXPIRED = "Le fichier traduit a expiré : relancez la traduction.";
    static final String UNAVAILABLE = "Le service de traduction est indisponible, réessayez plus tard.";

    private TranslationErrors() {
    }

    public static String message(ZiaException e) {
        return switch (e) {
            case ZiaAuthenticationException ignored -> SESSION_EXPIRED;
            case TranslationJobFailedException ignored -> JOB_FAILED;
            case TranslationTimeoutException ignored -> TIMEOUT;
            case TranslationResultExpiredException ignored -> EXPIRED;
            case ZiaServiceException service -> serviceMessage(service);
            default -> UNAVAILABLE;
        };
    }

    private static String serviceMessage(ZiaServiceException e) {
        int status = e.getStatusCode().value();
        if (status == 401) {
            return SESSION_EXPIRED;
        }
        if (status == 403) {
            return FORBIDDEN;
        }
        if (e.getStatusCode().is4xxClientError()) {
            var error = e.getErrorResponse();
            return error != null && error.message() != null ? REJECTED + " : " + error.message() : REJECTED + ".";
        }
        return UNAVAILABLE;
    }
}
