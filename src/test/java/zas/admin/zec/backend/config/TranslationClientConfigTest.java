package zas.admin.zec.backend.config;

import ch.admin.zas.jweb.zia.ZiaAutoConfiguration;
import ch.admin.zas.jweb.zia.client.DefaultTranslationClient;
import ch.admin.zas.jweb.zia.client.TranslationClient;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.web.reactive.function.client.WebClient;

import static org.assertj.core.api.Assertions.assertThat;

/** Client de zia-translation (F7) : celui du backend, à la place de celui du starter, seulement si l'URL est renseignée. */
class TranslationClientConfigTest {

    private final WebClient.Builder shared = WebClient.builder();
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ZiaAutoConfiguration.class))
            .withUserConfiguration(TranslationClientConfig.class)
            .withBean(WebClient.Builder.class, () -> shared);

    @Test
    void theBackendClientReplacesTheStarterOneWhenTheUrlIsSet() {
        runner.withPropertyValues("jweb.zia.translation.url=http://translation")
                .run(context -> {
                    assertThat(context).hasSingleBean(TranslationClient.class);
                    assertThat(context.getBean(TranslationClient.class)).isInstanceOf(DefaultTranslationClient.class);
                    var factory = context.getBeanFactory().getBeanDefinition("translationClient").getFactoryBeanName();
                    assertThat(context.getBean(factory)).isInstanceOf(TranslationClientConfig.class);
                });
    }

    @Test
    void noClientWithoutUrl() {
        runner.run(context -> assertThat(context).doesNotHaveBean(TranslationClient.class));
    }
}
