package zas.admin.zec.backend.tools.mcp;

import io.modelcontextprotocol.common.McpTransportContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.execution.ToolExecutionException;
import zas.admin.zec.backend.config.properties.McpProperties;
import zas.admin.zec.backend.observability.CorrelationId;
import zas.admin.zec.backend.tools.ToolCallBudget;
import zas.admin.zec.backend.tools.ToolContextKeys;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class McpToolProviderTest {

    private static final String TOKEN = "Bearer jwt-utilisateur";
    private static final String ARGS = "{\"navs\":\"756.1234.5678.97\"}";

    private final MutableClock clock = new MutableClock();
    private FakeMcpServer server;
    private McpToolProvider provider;

    @BeforeEach
    void setUp() {
        server = FakeMcpServer.start();
        provider = new McpToolProvider(properties(server.baseUrl(), List.of(FakeMcpServer.TOOL_NAME)), clock);
    }

    @AfterEach
    void tearDown() {
        provider.destroy();
        server.close();
        MDC.remove(CorrelationId.MDC_KEY);
    }

    private static McpProperties properties(String baseUrl, List<String> tools) {
        return new McpProperties(true, baseUrl, null, Duration.ofSeconds(2), Duration.ofSeconds(5),
                Duration.ofMinutes(5), Duration.ofSeconds(30), tools);
    }

    private static ToolContext context(Map<String, Object> extra) {
        Map<String, Object> values = new java.util.HashMap<>(Map.of(
                ToolContextKeys.CTX_USER_TOKEN, TOKEN, ToolContextKeys.CTX_LANGUAGE, "de"));
        values.putAll(extra);
        return new ToolContext(values);
    }

    private ToolCallback onlyTool() {
        List<ToolCallback> callbacks = provider.toolCallbacks(TOKEN, "fr");
        assertThat(callbacks).hasSize(1);
        return callbacks.getFirst();
    }

    @Test
    void disabledOrWithoutAllowlist_offersNoTool_withoutContactingTheServer() {
        var disabled = new McpToolProvider(new McpProperties(false, null, null, null, null, null, null, null));
        var noTools = new McpToolProvider(properties(server.baseUrl(), List.of()));

        assertThat(disabled.toolCallbacks(TOKEN, "fr")).isEmpty();
        assertThat(noTools.toolCallbacks(TOKEN, "fr")).isEmpty();
        assertThat(server.received()).isEmpty();
    }

    @Test
    void discovery_keepsTheAllowlistedTools_andSendsTheUserHeaders() {
        MDC.put(CorrelationId.MDC_KEY, "corr-42");
        server.tools(List.of(FakeMcpServer.tool("other_tool"), FakeMcpServer.tool(FakeMcpServer.TOOL_NAME)));

        ToolCallback callback = onlyTool();

        assertThat(callback.getToolDefinition().name()).isEqualTo(FakeMcpServer.TOOL_NAME);
        assertThat(callback.getToolDefinition().description()).isEqualTo("Outil list_insured_documents");
        assertThat(callback.getToolDefinition().inputSchema()).contains("\"navs\"", "\"required\"");
        assertThat(server.received()).extracting(FakeMcpServer.Received::method)
                .containsExactly("initialize", "notifications/initialized", "tools/list");
        assertThat(server.received()).allSatisfy(request -> {
            assertThat(request.blue()).isEqualTo(TOKEN);
            assertThat(request.language()).isEqualTo("fr");
            assertThat(request.correlation()).isEqualTo("corr-42");
        });
    }

    @Test
    void discovery_followsThePagination_andIgnoresMissingAllowlistedTools() {
        server.tools(List.of(FakeMcpServer.tool("a"), FakeMcpServer.tool("b"), FakeMcpServer.tool("c"))).pageSize(1);
        provider = new McpToolProvider(properties(server.baseUrl(), List.of("c", "absent", "a")), clock);

        assertThat(provider.toolCallbacks(TOKEN, "fr")).extracting(callback -> callback.getToolDefinition().name())
                .containsExactly("c", "a");
        assertThat(server.received("tools/list")).hasSize(3);
    }

    @Test
    void toolList_isCachedUntilItsTtlExpires() {
        onlyTool();
        clock.advance(Duration.ofMinutes(4));
        onlyTool();
        assertThat(server.received("tools/list")).hasSize(1);

        clock.advance(Duration.ofMinutes(2));
        onlyTool();
        assertThat(server.received("tools/list")).hasSize(2);
        assertThat(server.received("initialize")).hasSize(1);
    }

    @Test
    void unreachableServer_offersNoTool_andRetriesAfterTheDelay() {
        server.failWith(503);

        assertThat(provider.toolCallbacks(TOKEN, "fr")).isEmpty();
        int attempts = server.received().size();
        clock.advance(Duration.ofSeconds(20));
        assertThat(provider.toolCallbacks(TOKEN, "fr")).isEmpty();
        assertThat(server.received()).hasSize(attempts);

        server.failWith(0);
        clock.advance(Duration.ofSeconds(11));
        onlyTool();
    }

    @Test
    void retryDelay_startsWhenTheDiscoveryFails() {
        server.failWith(503).onRequest(() -> clock.advance(Duration.ofSeconds(40)));

        assertThat(provider.toolCallbacks(TOKEN, "fr")).isEmpty();
        int attempts = server.received().size();
        server.onRequest(() -> {});
        clock.advance(Duration.ofSeconds(20));
        assertThat(provider.toolCallbacks(TOKEN, "fr")).isEmpty();
        assertThat(server.received()).hasSize(attempts);
    }

    @Test
    void failingToolList_discardsTheInitializedClient() {
        onlyTool();
        clock.advance(Duration.ofMinutes(6));
        server.failWith(500);
        assertThat(provider.toolCallbacks(TOKEN, "fr")).isEmpty();

        server.failWith(0);
        clock.advance(Duration.ofSeconds(31));
        onlyTool();
        assertThat(server.received("initialize").size()).isGreaterThanOrEqualTo(2);
    }

    @Test
    void call_returnsTheResultText_withTheHeadersOfTheToolContext() {
        server.onCall(params -> FakeMcpServer.textResult("<insured_documents navs=\"756.1234.5678.97\"/>", false));
        ToolCallback callback = onlyTool();
        MDC.put(CorrelationId.MDC_KEY, "corr-call");

        String result = callback.call(ARGS, context(Map.of()));

        assertThat(result).isEqualTo("<insured_documents navs=\"756.1234.5678.97\"/>");
        FakeMcpServer.Received call = server.received("tools/call").getFirst();
        assertThat(call.params()).containsEntry("name", FakeMcpServer.TOOL_NAME)
                .containsEntry("arguments", Map.of("navs", "756.1234.5678.97"))
                .doesNotContainKey("_meta");
        assertThat(call.blue()).isEqualTo(TOKEN);
        assertThat(call.language()).isEqualTo("de");
        assertThat(call.correlation()).isEqualTo("corr-call");
    }

    @Test
    void call_joinsTheTextContents_andAcceptsMissingArguments() {
        server.onCall(params -> Map.of("content", List.of(
                Map.of("type", "text", "text", "ligne 1"),
                Map.of("type", "image", "data", "AAAA", "mimeType", "image/png"),
                Map.of("type", "text", "text", "ligne 2"))));
        ToolCallback callback = onlyTool();

        assertThat(callback.call(" ")).isEqualTo("ligne 1\nligne 2");
        assertThat(server.received("tools/call").getFirst().params()).containsEntry("arguments", Map.of());
        assertThat(server.received("tools/call").getFirst().blue()).isNull();
    }

    @Test
    void errorResult_isAToolExecutionException_withTheServerMessage() {
        server.onCall(params -> FakeMcpServer.textResult("L'utilisateur n'a pas les droits nécessaires.", true));
        ToolCallback callback = onlyTool();

        assertThatThrownBy(() -> callback.call(ARGS, context(Map.of())))
                .isInstanceOf(ToolExecutionException.class)
                .hasMessage("L'utilisateur n'a pas les droits nécessaires.");
    }

    @Test
    void errorResultWithoutText_isAGenericToolExecutionException() {
        server.onCall(params -> Map.of("isError", true));
        ToolCallback callback = onlyTool();

        assertThatThrownBy(() -> callback.call(ARGS, context(Map.of())))
                .isInstanceOf(ToolExecutionException.class)
                .hasMessage("L'outil list_insured_documents a échoué.");
    }

    @Test
    void outsideACall_theTransportContextIsEmpty() {
        assertThat(McpToolProvider.currentTransportContext()).isSameAs(McpTransportContext.EMPTY);
    }

    @Test
    void protocolError_isAToolExecutionException_andKeepsTheClient() {
        server.onCall(params -> null);
        ToolCallback callback = onlyTool();

        assertThatThrownBy(() -> callback.call(ARGS, context(Map.of())))
                .isInstanceOf(ToolExecutionException.class)
                .hasMessageStartingWith("L'outil list_insured_documents a rejeté la requête");
        assertThat(server.received("initialize")).hasSize(1);
    }

    @Test
    void unreachableServerDuringACall_isAToolExecutionException_andTheClientIsRecreated() {
        ToolCallback callback = onlyTool();
        server.failWith(502);

        assertThatThrownBy(() -> callback.call(ARGS, context(Map.of())))
                .isInstanceOf(ToolExecutionException.class)
                .hasMessageContaining("zia-mcp est momentanément indisponible");

        server.failWith(0);
        assertThat(callback.call(ARGS, context(Map.of()))).isEqualTo("<insured_documents/>");
        assertThat(server.received("initialize")).hasSize(2);
        // La liste des outils, liée au client écarté, est redécouverte au tour suivant.
        onlyTool();
        assertThat(server.received("tools/list")).hasSize(2);
    }

    @Test
    void exhaustedBudget_orInvalidArguments_doNotCallTheServer() {
        ToolCallback callback = onlyTool();

        assertThat(callback.call(ARGS, context(Map.of(ToolContextKeys.CTX_TOOL_CALL_BUDGET, new AtomicInteger(0)))))
                .isEqualTo(ToolCallBudget.EXHAUSTED_MESSAGE);
        assertThat(callback.call("pas du json", context(Map.of())))
                .isEqualTo("<error>Arguments invalides : un objet JSON est attendu.</error>");
        assertThat(server.received("tools/call")).isEmpty();
    }

    @Test
    void toolWithoutDescription_isDescribedByItsName() {
        server.tools(List.of(Map.of("name", FakeMcpServer.TOOL_NAME, "inputSchema", Map.of("type", "object"))));

        assertThat(onlyTool().getToolDefinition().description()).isEqualTo(FakeMcpServer.TOOL_NAME);
    }

    @Test
    void properties_requireABaseUrlWhenEnabled_andHaveDefaults() {
        assertThatThrownBy(() -> new McpProperties(true, " ", null, null, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);

        var defaults = new McpProperties(false, null, " ", null, null, null, null, List.of(" a ", " "));
        assertThat(defaults.endpoint()).isEqualTo("/zia-mcp/mcp");
        assertThat(defaults.connectTimeout()).isEqualTo(Duration.ofSeconds(2));
        assertThat(defaults.requestTimeout()).isEqualTo(Duration.ofSeconds(40));
        assertThat(defaults.toolsCacheTtl()).isEqualTo(Duration.ofMinutes(5));
        assertThat(defaults.retryDelay()).isEqualTo(Duration.ofSeconds(30));
        assertThat(defaults.tools()).containsExactly("a");
    }

    private static final class MutableClock extends Clock {

        private volatile Instant now = Instant.parse("2026-01-01T00:00:00Z");

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
