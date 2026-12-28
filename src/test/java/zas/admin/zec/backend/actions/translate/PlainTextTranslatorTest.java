package zas.admin.zec.backend.actions.translate;

import ch.admin.zas.jweb.zia.auth.BlueToken;
import ch.admin.zas.jweb.zia.auth.ZiaTokenSupplier;
import ch.admin.zas.jweb.zia.exception.ZiaException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** {@code /plain-text?verbose=true} appelé directement : texte, métadonnées et erreurs comme le starter. */
class PlainTextTranslatorTest {

    private final List<ClientRequest> requests = new ArrayList<>();
    private final ZiaTokenSupplier tokenSupplier = mock(ZiaTokenSupplier.class);

    PlainTextTranslatorTest() {
        var token = mock(BlueToken.class);
        when(token.value()).thenReturn(Mono.just("abc"));
        when(tokenSupplier.resolve("Bearer abc")).thenReturn(token);
    }

    private PlainTextTranslator translator(HttpStatus status, String body) {
        var webClient = WebClient.builder()
                .baseUrl("http://zia/zia-trad/api/translation")
                .exchangeFunction(request -> {
                    requests.add(request);
                    return Mono.just(ClientResponse.create(status)
                            .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE).body(body).build());
                })
                .build();
        return new PlainTextTranslator(webClient, tokenSupplier, "Authorization");
    }

    @Test
    void returnsTheTranslationAndItsMetadata() {
        var translation = translator(HttpStatus.OK, """
                {"translatedText": "Bonjour", "metadata": {"model": "Qwen3", "promptName": "TRANSLATE_PLAIN",
                 "promptVersion": "a1b2c3d4", "targetLanguage": "fr"}}""").translate("Hallo", "fr", "Bearer abc");

        assertEquals("Bonjour", translation.translatedText());
        assertEquals(Map.of("model", "Qwen3", "promptName", "TRANSLATE_PLAIN", "promptVersion", "a1b2c3d4",
                "targetLanguage", "fr"), translation.metadata());
        var request = requests.getFirst();
        assertEquals("http://zia/zia-trad/api/translation/plain-text?verbose=true", request.url().toString());
        assertEquals("Bearer abc", request.headers().getFirst("Authorization"));
    }

    @Test
    void anOlderServiceWithoutMetadataGivesAnEmptyMap() {
        var translation = translator(HttpStatus.OK, "{\"translatedText\": \"Bonjour\"}").translate("Hallo", "fr", "Bearer abc");

        assertEquals(new PlainTextTranslator.Translation("Bonjour", Map.of()), translation);
    }

    @Test
    void errorsGiveTheStarterExceptionsAndSoTheSameMessages() {
        var rejected = assertThrows(ZiaException.class, () -> translator(HttpStatus.BAD_REQUEST,
                "{\"status\": 400, \"message\": \"Text too long\"}").translate("Hallo", "fr", "Bearer abc"));
        assertEquals(TranslationErrors.REJECTED + " : Text too long", TranslationErrors.message(rejected));

        var expired = assertThrows(ZiaException.class,
                () -> translator(HttpStatus.UNAUTHORIZED, "").translate("Hallo", "fr", "Bearer abc"));
        assertEquals(TranslationErrors.SESSION_EXPIRED, TranslationErrors.message(expired));

        var down = assertThrows(ZiaException.class,
                () -> translator(HttpStatus.BAD_GATEWAY, "<html>").translate("Hallo", "fr", "Bearer abc"));
        assertEquals(TranslationErrors.UNAVAILABLE, TranslationErrors.message(down));
    }
}
