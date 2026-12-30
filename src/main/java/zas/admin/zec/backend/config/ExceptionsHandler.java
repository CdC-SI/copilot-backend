package zas.admin.zec.backend.config;

import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import zas.admin.zec.backend.actions.artifact.ArtifactException;
import zas.admin.zec.backend.actions.converse.ConversationConflictException;
import zas.admin.zec.backend.actions.dossier.DossierException;
import zas.admin.zec.backend.actions.mail.MailRequestException;
import zas.admin.zec.backend.actions.mail.UserEmailException;
import zas.admin.zec.backend.actions.task.TaskException;
import zas.admin.zec.backend.actions.upload.validation.UploadException;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

@Slf4j
@RestControllerAdvice
public class ExceptionsHandler {

    @ResponseStatus(HttpStatus.FORBIDDEN)
    @ExceptionHandler(AccessDeniedException.class)
    public Map<String, Object> handleAccessDeniedException(HttpServletRequest request, AccessDeniedException exc) {
        return body(HttpStatus.FORBIDDEN, "Access denied", request, null);
    }

    @ResponseStatus(HttpStatus.PAYLOAD_TOO_LARGE)
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public Map<String, Object> handleMaxSizeException(HttpServletRequest request, MaxUploadSizeExceededException exc) {
        log.warn("File too large", exc);
        return body(HttpStatus.PAYLOAD_TOO_LARGE, "File too large", request, null);
    }

    @ResponseStatus(HttpStatus.BAD_REQUEST)
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public Map<String, Object> handleValidationExceptions(HttpServletRequest request, MethodArgumentNotValidException e) {
        var errorMessage = joinMessages(e.getBindingResult().getAllErrors());
        log.warn(errorMessage, e);
        return body(HttpStatus.BAD_REQUEST, errorMessage, request, null);
    }

    /**
     * Validation des paramètres de méthode (ex. {@code @ValidMultipartFileList List<MultipartFile>}).
     */
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    @ExceptionHandler(HandlerMethodValidationException.class)
    public Map<String, Object> handleMethodValidationExceptions(HttpServletRequest request, HandlerMethodValidationException e) {
        var errorMessage = joinMessages(e.getAllErrors());
        log.warn(errorMessage, e);
        return body(HttpStatus.BAD_REQUEST, errorMessage, request, null);
    }

    @ExceptionHandler(UploadException.class)
    public ResponseEntity<Map<String, Object>> handleUploadException(HttpServletRequest request, UploadException e) {
        var status = e.getErrorCode().getHttpStatus();
        if (status.is5xxServerError()) {
            log.error("Upload failed for file {} ({})", e.getFileName(), e.getErrorCode(), e);
        } else {
            log.warn("Upload rejected for file {} ({}): {}", e.getFileName(), e.getErrorCode(), e.getMessage());
        }
        return ResponseEntity.status(status).body(body(status, e.getErrorCode().name(), request, e.getFileName()));
    }

    @ExceptionHandler(ConversationConflictException.class)
    public ResponseEntity<Map<String, Object>> handleConversationConflict(HttpServletRequest request, ConversationConflictException e) {
        log.warn("Génération refusée ({}) : {}", e.getCode(), request.getRequestURI());
        // Content-Type explicite : la requête de streaming accepte text/event-stream, pas le JSON de l'erreur.
        return ResponseEntity.status(HttpStatus.CONFLICT).contentType(MediaType.APPLICATION_JSON)
                .body(body(HttpStatus.CONFLICT, e.getCode(), request, null));
    }

    @ExceptionHandler(DossierException.class)
    public ResponseEntity<Map<String, Object>> handleDossierException(HttpServletRequest request, DossierException e) {
        log.debug("Dossier ({}) : {} {}", e.getStatus().value(), e.getMessage(), request.getRequestURI());
        var response = ResponseEntity.status(e.getStatus()).contentType(MediaType.APPLICATION_JSON);
        if (e.getRetryAfter() != null) {
            response.header(HttpHeaders.RETRY_AFTER, e.getRetryAfter());
        }
        // Content-Type explicite : la requête du PDF accepte application/pdf, pas le JSON de l'erreur.
        return response.body(body(e.getStatus(), e.getMessage(), request, null));
    }

    @ExceptionHandler(TaskException.class)
    public ResponseEntity<Map<String, Object>> handleTaskException(HttpServletRequest request, TaskException e) {
        log.debug("Tâche ({}) : {} {}", e.getStatus().value(), e.getMessage(), request.getRequestURI());
        return ResponseEntity.status(e.getStatus()).body(body(e.getStatus(), e.getMessage(), request, null));
    }

    @ExceptionHandler(ArtifactException.class)
    public ResponseEntity<Map<String, Object>> handleArtifactException(HttpServletRequest request, ArtifactException e) {
        log.debug("Artefact ({}) : {} {}", e.getStatus().value(), e.detail(), request.getRequestURI());
        // Content-Type explicite : la requête d'export accepte le fichier (DOCX, PDF), pas le JSON de l'erreur.
        return ResponseEntity.status(e.getStatus()).contentType(MediaType.APPLICATION_JSON)
                .body(body(e.getStatus(), e.getMessage(), request, null));
    }

    @ExceptionHandler(UserEmailException.class)
    public ResponseEntity<Map<String, Object>> handleUserEmailException(HttpServletRequest request, UserEmailException e) {
        log.debug("Adresse mail ({}) : {} {}", e.getStatus().value(), e.getMessage(), request.getRequestURI());
        // Content-Type explicite : le brouillon (F25d) accepte message/rfc822, pas le JSON de l'erreur.
        return ResponseEntity.status(e.getStatus()).contentType(MediaType.APPLICATION_JSON).body(body(e.getStatus(), e.getMessage(), request, null));
    }

    /** F25d : brouillon de mail refusé (pièce jointe) ; JSON explicite, la requête attend le fichier {@code .eml}. */
    @ExceptionHandler(MailRequestException.class)
    public ResponseEntity<Map<String, Object>> handleMailRequestException(HttpServletRequest request,
                                                                          MailRequestException e) {
        log.debug("Brouillon de mail refusé : {} {}", e.getMessage(), request.getRequestURI());
        return ResponseEntity.badRequest().contentType(MediaType.APPLICATION_JSON)
                .body(body(HttpStatus.BAD_REQUEST, e.getMessage(), request, null));
    }

    private static String joinMessages(Collection<? extends MessageSourceResolvable> errors) {
        return errors.stream()
                .map(MessageSourceResolvable::getDefaultMessage)
                .filter(Objects::nonNull)
                .distinct()
                .collect(Collectors.joining(", "));
    }

    private static Map<String, Object> body(HttpStatus status, String message, HttpServletRequest request, String fileName) {
        var body = new LinkedHashMap<String, Object>();
        body.put("STATUS", status.value());
        body.put("MESSAGE", message);
        body.put("PATH", request.getRequestURI());
        if (fileName != null) {
            body.put("FILENAME", fileName);
        }
        return body;
    }
}
