package zas.admin.zec.backend.actions.translate;

import ch.admin.zas.jweb.zia.auth.BlueToken;
import ch.admin.zas.jweb.zia.auth.ZiaTokenSupplier;
import ch.admin.zas.jweb.zia.exception.ZiaAuthenticationException;
import ch.admin.zas.jweb.zia.exception.ZiaException;
import ch.admin.zas.jweb.zia.exception.ZiaServiceException;
import ch.admin.zas.jweb.zia.model.ErrorResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import reactor.core.publisher.Mono;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;

/**
 * Traduction d'un texte par zia-translation ({@code POST /plain-text?verbose=true}), avec le modèle, le prompt et la
 * langue cible de la traduction ({@code metadata}). Appel direct : la réponse du jweb-zia-starter 2.5.0 n'a que
 * {@code translatedText}. Même jeton que le starter ({@link ZiaTokenSupplier}) et mêmes exceptions, pour que
 * {@link TranslationErrors} reste valable.
 * <p>shortcut: duplique l'appel du starter ; revenir à {@code TranslationClient} quand il aura une variante verbose.</p>
 */
public class PlainTextTranslator {

    /** @param metadata vide si zia-translation ne la renvoie pas (version antérieure à {@code verbose}) */
    public record Translation(String translatedText, Map<String, Object> metadata) {}

    record Request(String text, String targetLanguage) {}

    record Response(String translatedText, Map<String, Object> metadata) {}

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final WebClient webClient;
    private final ZiaTokenSupplier tokenSupplier;
    private final String tokenHeader;

    public PlainTextTranslator(WebClient webClient, ZiaTokenSupplier tokenSupplier, String tokenHeader) {
        this.webClient = webClient;
        this.tokenSupplier = tokenSupplier;
        this.tokenHeader = tokenHeader;
    }

    /** @return {@code null} si zia-translation répond sans texte */
    public Translation translate(String text, String targetLanguage, String userToken) {
        var token = tokenSupplier.resolve(userToken);
        var response = token.value()
                .flatMap(value -> call(text, targetLanguage, value)
                        // Comme le starter : un jeton technique refusé est renouvelé une fois.
                        .onErrorResume(e -> e instanceof ZiaAuthenticationException && token.isTechnical()
                                && token.invalidate(value), e -> retry(token, text, targetLanguage)))
                .onErrorMap(WebClientRequestException.class,
                        e -> new ZiaException("zia-translation injoignable : " + e.getMessage(), e))
                .block();
        if (response == null || response.translatedText() == null) {
            return null;
        }
        return new Translation(response.translatedText(), response.metadata() != null ? response.metadata() : Map.of());
    }

    private Mono<Response> retry(BlueToken token, String text, String targetLanguage) {
        return token.value().flatMap(value -> call(text, targetLanguage, value));
    }

    private Mono<Response> call(String text, String targetLanguage, String token) {
        return webClient.post()
                .uri(uri -> uri.path("/plain-text").queryParam("verbose", true).build())
                .header(tokenHeader, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .bodyValue(new Request(text, targetLanguage))
                .retrieve()
                .onStatus(HttpStatusCode::isError, PlainTextTranslator::toError)
                .bodyToMono(Response.class);
    }

    private static Mono<? extends Throwable> toError(ClientResponse response) {
        HttpStatusCode status = response.statusCode();
        return response.bodyToMono(String.class).defaultIfEmpty("").map(body -> status.value() == HttpStatus.UNAUTHORIZED.value()
                ? new ZiaAuthenticationException("Plain text translation : jeton refusé")
                : new ZiaServiceException("Plain text translation failed with status " + status.value(), status,
                        parseError(body), body));
    }

    private static ErrorResponse parseError(String body) {
        try {
            return body.isBlank() ? null : JSON.readValue(body, ErrorResponse.class);
        } catch (JacksonException e) {
            return null;
        }
    }
}
