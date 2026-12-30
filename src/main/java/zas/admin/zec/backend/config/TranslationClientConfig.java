package zas.admin.zec.backend.config;

import ch.admin.zas.jweb.zia.ZiaProperties;
import ch.admin.zas.jweb.zia.auth.ZiaTokenSupplier;
import ch.admin.zas.jweb.zia.client.DefaultTranslationClient;
import ch.admin.zas.jweb.zia.client.TranslationClient;
import io.micrometer.observation.ObservationRegistry;
import io.netty.channel.ChannelOption;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.netty.http.client.HttpClient;
import zas.admin.zec.backend.actions.translate.PlainTextTranslator;
import zas.admin.zec.backend.observability.CorrelationId;

/**
 * Client de zia-translation (F7), déclaré ici plutôt que par le jweb-zia-starter : celui-ci configurerait le
 * {@code WebClient.Builder} principal de l'application (singleton du proxy, partagé) au lieu d'un builder dédié, sans
 * observation ni en-tête de corrélation. Mêmes réglages que le starter ({@code jweb.zia.*}) ; créé seulement si
 * {@code jweb.zia.translation.url} est renseignée.
 */
@Configuration
@ConditionalOnExpression("'${jweb.zia.translation.url:}' != ''")
public class TranslationClientConfig {

    @Bean
    public TranslationClient translationClient(ZiaProperties properties, ZiaTokenSupplier tokenSupplier,
                                               ObjectProvider<ObservationRegistry> observationRegistry) {
        var polling = properties.translation().polling();
        return new DefaultTranslationClient(webClient(properties, observationRegistry), tokenSupplier,
                properties.tokenHeader(), polling.interval(), polling.timeout());
    }

    /** {@code /plain-text?verbose=true} (texte et métadonnées), que le starter ne sait pas encore appeler. */
    @Bean
    public PlainTextTranslator plainTextTranslator(ZiaProperties properties, ZiaTokenSupplier tokenSupplier,
                                                   ObjectProvider<ObservationRegistry> observationRegistry) {
        return new PlainTextTranslator(webClient(properties, observationRegistry), tokenSupplier, properties.tokenHeader());
    }

    private static WebClient webClient(ZiaProperties properties, ObjectProvider<ObservationRegistry> observationRegistry) {
        var httpClient = HttpClient.create()
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, Math.toIntExact(properties.connectTimeout().toMillis()))
                .responseTimeout(properties.readTimeout());
        return WebClient.builder()
                .baseUrl(properties.translationApiUrl())
                .clientConnector(new ReactorClientHttpConnector(httpClient))
                .codecs(codecs -> codecs.defaultCodecs()
                        .maxInMemorySize(Math.toIntExact(properties.maxInMemorySize().toBytes())))
                .observationRegistry(observationRegistry.getIfUnique(() -> ObservationRegistry.NOOP))
                .filter(CorrelationId.webClientFilter())
                .build();
    }
}
