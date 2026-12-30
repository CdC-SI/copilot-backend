package zas.admin.zec.backend.tools.mcp;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

/**
 * Serveur MCP Streamable HTTP minimal et sans état (JSON-RPC sur {@code POST}, réponses JSON) pour les tests du client
 * zia-mcp : {@code initialize}, {@code tools/list} (paginé), {@code tools/call}. Journalise les requêtes reçues avec
 * leurs en-têtes.
 */
public final class FakeMcpServer implements AutoCloseable {

    public static final String ENDPOINT = "/zia-mcp/mcp";
    public static final String TOOL_NAME = "list_insured_documents";

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};

    /** Requête JSON-RPC reçue. */
    public record Received(String method, Map<String, Object> params, String blue, String language, String correlation) {
    }

    private final HttpServer server;
    private final List<Received> received = new CopyOnWriteArrayList<>();
    private volatile List<Map<String, Object>> tools = List.of(tool(TOOL_NAME), tool("other_tool"));
    private volatile int pageSize = Integer.MAX_VALUE;
    private volatile int failureStatus;
    private volatile Runnable onRequest = () -> {};
    private volatile Function<Map<String, Object>, Map<String, Object>> callHandler =
            params -> textResult("<insured_documents/>", false);

    private FakeMcpServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext(ENDPOINT, this::handle);
        server.start();
    }

    public static FakeMcpServer start() {
        try {
            return new FakeMcpServer();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    public String baseUrl() {
        return "http://localhost:" + server.getAddress().getPort();
    }

    public static Map<String, Object> tool(String name) {
        Map<String, Object> navs = Map.of("type", "string", "description", "NAVS de l'assuré");
        return Map.of("name", name, "description", "Outil " + name,
                "inputSchema", Map.of("type", "object", "properties", Map.of("navs", navs), "required", List.of("navs")));
    }

    public static Map<String, Object> textResult(String text, boolean isError) {
        return Map.of("content", List.of(Map.of("type", "text", "text", text)), "isError", isError);
    }

    public FakeMcpServer tools(List<Map<String, Object>> served) {
        this.tools = served;
        return this;
    }

    public FakeMcpServer pageSize(int size) {
        this.pageSize = size;
        return this;
    }

    /** Statut HTTP renvoyé à toute requête ({@code 0} : fonctionnement normal). */
    public FakeMcpServer failWith(int status) {
        this.failureStatus = status;
        return this;
    }

    /** Action exécutée à la réception de chaque requête (ex. simuler sa durée en avançant une horloge). */
    public FakeMcpServer onRequest(Runnable action) {
        this.onRequest = action;
        return this;
    }

    /** Résultat de {@code tools/call} (reçoit les paramètres ; {@code null} : erreur JSON-RPC). */
    public FakeMcpServer onCall(Function<Map<String, Object>, Map<String, Object>> handler) {
        this.callHandler = handler;
        return this;
    }

    public List<Received> received() {
        return List.copyOf(received);
    }

    public List<Received> received(String method) {
        return received.stream().filter(request -> method.equals(request.method())).toList();
    }

    @Override
    public void close() {
        server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            if (!"POST".equals(exchange.getRequestMethod())) {
                exchange.sendResponseHeaders(405, -1);
                return;
            }
            Map<String, Object> request = JSON.readValue(exchange.getRequestBody().readAllBytes(), MAP);
            String method = (String) request.get("method");
            @SuppressWarnings("unchecked")
            Map<String, Object> params = request.get("params") instanceof Map<?, ?> map
                    ? (Map<String, Object>) map : Map.of();
            var headers = exchange.getRequestHeaders();
            received.add(new Received(method, params, headers.getFirst("Blue"), headers.getFirst("Accept-Language"),
                    headers.getFirst("X-Correlation-Id")));
            onRequest.run();
            if (failureStatus > 0) {
                exchange.sendResponseHeaders(failureStatus, -1);
                return;
            }
            Object id = request.get("id");
            if (id == null) {
                exchange.sendResponseHeaders(202, -1);
                return;
            }
            Map<String, Object> response = new LinkedHashMap<>();
            response.put("jsonrpc", "2.0");
            response.put("id", id);
            Map<String, Object> result = switch (method) {
                case "initialize" -> Map.of(
                        "protocolVersion", params.getOrDefault("protocolVersion", "2025-06-18"),
                        "capabilities", Map.of("tools", Map.of()),
                        "serverInfo", Map.of("name", "fake-zia-mcp", "version", "test"));
                case "tools/list" -> toolsPage((String) params.get("cursor"));
                case "tools/call" -> callHandler.apply(params);
                default -> null;
            };
            if (result == null) {
                response.put("error", Map.of("code", -32602, "message", "Requête refusée"));
            } else {
                response.put("result", result);
            }
            byte[] body = JSON.writeValueAsBytes(response);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        }
    }

    private Map<String, Object> toolsPage(String cursor) {
        List<Map<String, Object>> all = tools;
        int start = cursor == null ? 0 : Integer.parseInt(cursor);
        int end = (int) Math.min((long) start + pageSize, all.size());
        Map<String, Object> page = new LinkedHashMap<>();
        page.put("tools", new ArrayList<>(all.subList(start, end)));
        if (end < all.size()) {
            page.put("nextCursor", String.valueOf(end));
        }
        return page;
    }
}
