package zas.admin.zec.backend.actions.translate;

import ch.admin.zas.jweb.zia.exception.TranslationJobFailedException;
import ch.admin.zas.jweb.zia.exception.TranslationResultExpiredException;
import ch.admin.zas.jweb.zia.exception.TranslationTimeoutException;
import ch.admin.zas.jweb.zia.exception.ZiaAuthenticationException;
import ch.admin.zas.jweb.zia.exception.ZiaException;
import ch.admin.zas.jweb.zia.exception.ZiaServiceException;
import ch.admin.zas.jweb.zia.model.ErrorResponse;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.time.Duration;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Messages utilisateur des échecs de zia-translation (F7). */
class TranslationErrorsTest {

    private static ZiaServiceException service(HttpStatus status, ErrorResponse error) {
        return new ZiaServiceException("échec", status, error, null);
    }

    @Test
    void eachFailureHasItsMessage() {
        var job = UUID.randomUUID();
        assertEquals(TranslationErrors.SESSION_EXPIRED, TranslationErrors.message(new ZiaAuthenticationException("x")));
        assertEquals(TranslationErrors.JOB_FAILED, TranslationErrors.message(new TranslationJobFailedException(job)));
        assertEquals(TranslationErrors.TIMEOUT,
                TranslationErrors.message(new TranslationTimeoutException(job, Duration.ofMinutes(1))));
        assertEquals(TranslationErrors.EXPIRED, TranslationErrors.message(new TranslationResultExpiredException(job)));
        assertEquals(TranslationErrors.UNAVAILABLE, TranslationErrors.message(new ZiaException("réseau")));
    }

    @Test
    void serviceErrorsDependOnTheHttpStatus() {
        assertEquals(TranslationErrors.SESSION_EXPIRED, TranslationErrors.message(service(HttpStatus.UNAUTHORIZED, null)));
        assertEquals(TranslationErrors.FORBIDDEN, TranslationErrors.message(service(HttpStatus.FORBIDDEN, null)));
        assertEquals(TranslationErrors.REJECTED + " : PDF chiffré", TranslationErrors.message(
                service(HttpStatus.BAD_REQUEST, new ErrorResponse(400, "PDF chiffré", null))));
        assertEquals(TranslationErrors.REJECTED + ".", TranslationErrors.message(
                service(HttpStatus.PAYLOAD_TOO_LARGE, new ErrorResponse(413, null, null))));
        assertEquals(TranslationErrors.REJECTED + ".", TranslationErrors.message(service(HttpStatus.BAD_REQUEST, null)));
        assertEquals(TranslationErrors.UNAVAILABLE, TranslationErrors.message(service(HttpStatus.BAD_GATEWAY, null)));
    }
}
