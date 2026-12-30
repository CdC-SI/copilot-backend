package zas.admin.zec.backend.config.properties;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Liaison de {@code zia.tools.approval} au démarrage : le record a deux constructeurs, le canonique est lié. */
class ToolApprovalPropertiesTest {

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(ToolApprovalProperties.class)
    static class Config {
    }

    @Test
    void bindsTheCanonicalConstructorAndStripsTheNames() {
        new ApplicationContextRunner()
                .withUserConfiguration(Config.class)
                .withPropertyValues(
                        "zia.tools.approval.required-tools= list_insured_documents , get_attachment_content",
                        "zia.tools.approval.timeout=2m",
                        "zia.tools.approval.conversation-grantable-tools=list_insured_documents",
                        "zia.tools.approval.editable-tools= send_email ")
                .run(context -> {
                    var properties = context.getBean(ToolApprovalProperties.class);
                    assertEquals(List.of("list_insured_documents", "get_attachment_content"), properties.requiredTools());
                    assertEquals(Duration.ofMinutes(2), properties.timeout());
                    assertEquals(List.of("list_insured_documents"), properties.conversationGrantableTools());
                    assertEquals(List.of("send_email"), properties.editableTools());
                    assertEquals(Duration.ofMinutes(2), properties.editableTimeout(), "délai général par défaut");
                });
    }

    @Test
    void shortConstructorGrantsNothingForTheConversation() {
        assertEquals(List.of(), new ToolApprovalProperties(List.of("tool"), Duration.ofSeconds(5))
                .conversationGrantableTools());
    }
}
