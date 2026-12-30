package zas.admin.zec.backend.actions.mail;

import org.springframework.http.HttpStatus;

/**
 * Requête refusée sur l'adresse mail de l'utilisateur (F25a), rendue par {@code ExceptionsHandler} : statut et code
 * court ({@code MESSAGE}) que le frontend traduit.
 */
public class UserEmailException extends RuntimeException {

    private final HttpStatus status;

    UserEmailException(HttpStatus status, String code) {
        super(code);
        this.status = status;
    }

    public HttpStatus getStatus() {
        return status;
    }
}
