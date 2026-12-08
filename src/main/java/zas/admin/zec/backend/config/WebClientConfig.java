package zas.admin.zec.backend.config;

import io.micrometer.observation.ObservationRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.core.task.TaskExecutor;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;
import org.springframework.http.client.ReactorClientHttpRequestFactory;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.netty.http.client.HttpClient;
import reactor.netty.transport.ProxyProvider;
import zas.admin.zec.backend.config.properties.*;
import zas.admin.zec.backend.observability.CorrelationId;

@Configuration
@EnableJpaAuditing
@EnableConfigurationProperties({ApplicationProperties.class, FAQSearchProperties.class,
        DeepLProperties.class, ProxyProperties.class,
        EmbeddingServiceProperties.class, AttachmentOcrProperties.class, ZiaRagProperties.class})
public class WebClientConfig {
    private final ProxyProperties proxyProperties;

    public WebClientConfig(ProxyProperties proxyProperties) {
        this.proxyProperties = proxyProperties;
    }

    @Bean
    @Primary
    @ConditionalOnProperty(name = "proxy.enabled", havingValue = "true")
    public RestClient.Builder proxyRestClientBuilder(final HttpClient httpClient) {
        return RestClient.builder()
                .requestFactory(new ReactorClientHttpRequestFactory(httpClient));
    }

    @Bean
    @Primary
    @ConditionalOnProperty(name = "proxy.enabled", havingValue = "true")
    public WebClient.Builder proxyWebClientBuilder(final HttpClient httpClient) {
        return WebClient.builder()
                .clientConnector(new ReactorClientHttpConnector(httpClient));
    }

    /**
     * Builder des appels internes (service d'embedding) : observé (spans client, {@code traceparent}) et
     * porteur de l'en-tête {@code X-Correlation-Id}.
     */
    @Bean(name = "clientBuilderForInternalCalls")
    public WebClient.Builder noProxyWebClientBuilder(InternalChatModelProperties internalChatModelProperties,
                                                     ObjectProvider<ObservationRegistry> observationRegistry) {
        return WebClient.builder()
                .observationRegistry(observationRegistry.getIfUnique(() -> ObservationRegistry.NOOP))
                .filter(CorrelationId.webClientFilter())
                .defaultHeaders(headers -> headers.setBearerAuth(internalChatModelProperties.apiKey()));
    }

    @Bean
    @ConditionalOnProperty(name = "proxy.enabled", havingValue = "true")
    public HttpClient proxyHttpClient() {
        return HttpClient.create()
                .proxy(proxy -> proxy
                        .type(ProxyProvider.Proxy.HTTP)
                        .host(proxyProperties.host())
                        .port(proxyProperties.port())
                        .nonProxyHosts(proxyProperties.nonProxyHosts())
                );
    }

    @Bean(name = "asyncExecutor")
    public TaskExecutor asyncExecutor() {
        var executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(4);
        executor.setMaxPoolSize(10);
        executor.setQueueCapacity(50);
        executor.setThreadNamePrefix("AsyncExecutor-");
        executor.initialize();
        return executor;
    }

    @Bean(name = "embeddingJobExecutor")
    public TaskExecutor embeddingJobExecutor() {
        var executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(4);
        executor.setMaxPoolSize(10);
        executor.setQueueCapacity(50);
        executor.setThreadNamePrefix("EmbeddingJobExecutor-");
        executor.initialize();
        return executor;
    }
}
