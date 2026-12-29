package zas.admin.zec.backend;

import com.github.gavlyukovskiy.boot.jdbc.decorator.DecoratedDataSource;
import io.micrometer.tracing.Tracer;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.observation.ChatModelMeterObservationHandler;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;
import zas.admin.zec.backend.actions.upload.model.EmbeddingStatus;
import zas.admin.zec.backend.observability.CorrelationId;
import zas.admin.zec.backend.persistence.entity.DocumentEntity;
import zas.admin.zec.backend.persistence.entity.FeedbackCategory;
import zas.admin.zec.backend.persistence.entity.FeedbackStatus;
import zas.admin.zec.backend.persistence.entity.FeedbackType;
import zas.admin.zec.backend.persistence.entity.MessageFeedbackEntity;
import zas.admin.zec.backend.persistence.entity.TempSourceDocumentEntity;
import zas.admin.zec.backend.persistence.repository.DocumentRepository;
import zas.admin.zec.backend.persistence.repository.MessageFeedbackRepository;
import zas.admin.zec.backend.persistence.repository.TempSourceDocumentRepository;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.flyway.url=",
        "spring.flyway.user=",
        "spring.flyway.password=",
        "spring.datasource.username=test",
        "spring.datasource.password=test",
        "spring.ai.chat.internal.api-key=test-key",
        "spring.ai.chat.internal.chat-model=test-chat",
        "spring.ai.chat.internal.chat-base-url=http://127.0.0.1:1",
        "spring.ai.chat.internal.vision-model=test-vision",
        "spring.ai.chat.internal.vision-base-url=http://127.0.0.1:1",
        "spring.ai.chat.internal.embedding-model=test-embedding",
        "spring.ai.chat.internal.embedding-base-url=http://127.0.0.1:1",
        "rag.zia-rag.base-url=http://127.0.0.1:1",
        "embedding-service.base-url=http://127.0.0.1:1",
        "spring.activemq.broker-url=tcp://127.0.0.1:1",
        "spring.activemq.user=test",
        "spring.activemq.password=test",
        "management.health.jms.enabled=false",
        "management.health.mail.enabled=false",
        "proxy.enabled=false",
        "nuxeo.url=http://127.0.0.1:1",
        "nuxeo.username=test",
        "nuxeo.password=test",
        "logging.level.org.springframework=INFO"
})
@Import(LocalConfig.class)
class MigrationStartupIT {

    @Autowired
    private Environment environment;

    @Autowired
    private ApplicationContext applicationContext;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private JsonMapper mapper;

    @Autowired
    private DocumentRepository documents;

    @Autowired
    private VectorStore vectorStore;

    @Autowired
    private TempSourceDocumentRepository tempDocuments;

    @MockitoBean(name = "internalEmbeddingModel")
    private OpenAiEmbeddingModel embeddingModel;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws NoSuchAlgorithmException {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        String key = Base64.getEncoder().encodeToString(generator.generateKeyPair().getPublic().getEncoded());
        registry.add("zas.security.blue-token.public-key", () -> key);
    }

    @Test
    void applicationStartsWithMigratedDatabaseAndPublicHttpContracts() throws Exception {
        assertInstanceOf(DecoratedDataSource.class, jdbcTemplate.getDataSource());
        assertTrue(jdbcTemplate.queryForObject(
                "select count(*) > 0 from flyway_schema_history where success", Boolean.class));
        assertNotNull(jdbcTemplate.queryForObject("select count(*) from vector_store", Long.class));

        try (var client = HttpClient.newHttpClient()) {
            var health = client.send(request("/actuator/health").GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, health.statusCode(), health.body());
            assertEquals("UP", mapper.readTree(health.body()).path("status").asText());

            // L'espace /api/public/v1/** reste protégé par clé d'API, même sans endpoint (API publique à reconstruire en V5) :
            // clé absente ou inconnue → 401 JSON.
            var api = client.send(request("/api/public/v1/anything")
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{}")).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(401, api.statusCode());
            assertEquals("unauthorized", mapper.readTree(api.body()).path("error").path("code").asText(), api.body());

            var unknownKey = client.send(request("/api/public/v1/anything")
                            .header("X-API-Key", "ak_inconnue.secret")
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(401, unknownKey.statusCode(), unknownKey.body());
            assertEquals("unauthorized", mapper.readTree(unknownKey.body()).path("error").path("code").asText());

            var docs = client.send(request("/api/public/v3/api-docs").GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, docs.statusCode(), docs.body());
            assertTrue(mapper.readTree(docs.body()).has("openapi"));
        }
    }

    @Test
    void observabilityIsWiredWithOtlpExportDisabledByDefault() throws Exception {
        assertNotNull(applicationContext.getBean(Tracer.class));
        assertEquals(0, applicationContext.getBeanNamesForType(SpanExporter.class).length, "export OTLP désactivé");
        assertNotNull(applicationContext.getBean(ChatModelMeterObservationHandler.class));

        try (var client = HttpClient.newHttpClient()) {
            var health = client.send(request("/actuator/health").header(CorrelationId.HEADER, "it-correlation").GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals("it-correlation", health.headers().firstValue(CorrelationId.HEADER).orElse(null));

            var generated = client.send(request("/actuator/health").GET().build(), HttpResponse.BodyHandlers.ofString());
            assertTrue(generated.headers().firstValue(CorrelationId.HEADER).filter(id -> !id.isBlank()).isPresent());
        }
    }

    @Test
    @Transactional
    void hibernateAndPgvectorShareTheExistingMetadataAndVectorSchema() {
        float[] embedding = new float[1024];
        embedding[0] = 1.0f;
        when(embeddingModel.embed("document")).thenReturn(embedding);
        var document = new DocumentEntity();
        document.setContent("test document");
        document.setMetadata(Map.of("source", "migration-test", "language", "fr"));
        document.setEmbedding(embedding);
        documents.saveAndFlush(document);

        var results = vectorStore.similaritySearch(SearchRequest.builder()
                .query("document").filterExpression("source == 'migration-test'").topK(1).build());

        assertEquals(1, results.size());
        assertEquals(document.getId().toString(), results.getFirst().getId());
        assertEquals("fr", results.getFirst().getMetadata().get("language"));
        assertEquals("test document", results.getFirst().getText());
    }

    @Test
    @Transactional
    void pendingPersonalDocumentsCanBeClaimedForEmbeddingPolling() {
        var now = LocalDateTime.now();
        var doc = new TempSourceDocumentEntity();
        doc.setFileName("migration-it-" + UUID.randomUUID() + ".pdf");
        doc.setUserUuid("migration-it-user");
        doc.setContent(new byte[]{1});
        doc.setStatus(EmbeddingStatus.PENDING);
        doc.setNextPollAt(now.minusSeconds(1));
        tempDocuments.saveAndFlush(doc);

        assertTrue(tempDocuments.lockDueForEmbedding(now, 100).contains(doc.getId()));
        assertEquals(Optional.of(doc.getId()), tempDocuments.lockIfDueForEmbedding(doc.getId(), now));
        assertEquals(1, tempDocuments.leaseUntil(List.of(doc.getId()), now.plusMinutes(5)));
        assertFalse(tempDocuments.lockDueForEmbedding(now, 100).contains(doc.getId()));
        assertTrue(tempDocuments.lockIfDueForEmbedding(doc.getId(), now).isEmpty());
        assertTrue(tempDocuments.findByIdForUpdate(doc.getId()).isPresent());
    }

    @Test
    @Transactional
    void chatFeedbackRowsWrittenWithoutTheNewColumnsReadAsWholeAnswerFeedback() {
        // Insert as before V31 (no feedback_type): what the migration gives the existing rows.
        jdbcTemplate.update("insert into chat_feedback (user_uuid, conversation_uuid, message_uuid, score, comment, timestamp)"
                + " values (?, ?, ?, ?, ?, ?)", "migration-it-user", "c1", "m1", 1, "x".repeat(300), LocalDateTime.now());

        var row = jdbcTemplate.queryForMap("select feedback_type, status, segment, translation_index, error_type, model, length(comment) as len"
                + " from chat_feedback where user_uuid = 'migration-it-user'");
        assertEquals("ANSWER", row.get("feedback_type"));
        assertEquals("NEW", row.get("status"));
        assertNull(row.get("segment"));
        assertNull(row.get("translation_index"));
        assertNull(row.get("error_type"));
        assertNull(row.get("model"));
        assertEquals(300, ((Number) row.get("len")).intValue());

        // Last: the failed insert aborts the transaction.
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class, () -> jdbcTemplate.update(
                "insert into chat_feedback (user_uuid, conversation_uuid, message_uuid, score, feedback_type, error_type)"
                        + " values ('migration-it-user', 'c1', 'm1', -1, 'ANSWER', 'OMISSION')"));
    }

    @Autowired
    private MessageFeedbackRepository messageFeedbackRepository;

    @Test
    @Transactional
    void messageFeedbackSearchFiltersTypeStatusAndCategoryInTheDatabaseNewestFirst() {
        var t0 = LocalDateTime.of(2026, 1, 10, 12, 0);
        var older = feedback(FeedbackType.ANSWER, FeedbackStatus.NEW, FeedbackCategory.WRONG_ANSWER, t0);
        var newer = feedback(FeedbackType.ANSWER, FeedbackStatus.NEW, FeedbackCategory.WRONG_SOURCE, t0.plusHours(1));
        feedback(FeedbackType.ANSWER, FeedbackStatus.TREATED, FeedbackCategory.WRONG_ANSWER, t0);
        var translation = feedback(FeedbackType.TRANSLATION, FeedbackStatus.NEW, null, t0);
        var from = t0.minusDays(1);
        var to = t0.plusDays(1);

        assertEquals(List.of(newer.getId(), older.getId()), ids(messageFeedbackRepository.search(
                FeedbackType.ANSWER, from, to, FeedbackStatus.NEW, null)));
        assertEquals(List.of(older.getId()), ids(messageFeedbackRepository.search(
                FeedbackType.ANSWER, from, to, FeedbackStatus.NEW, FeedbackCategory.WRONG_ANSWER)));
        assertEquals(3, messageFeedbackRepository.search(FeedbackType.ANSWER, from, to, null, null).size());
        assertEquals(List.of(translation.getId()), ids(messageFeedbackRepository.search(
                FeedbackType.TRANSLATION, from, to, null, null)));
    }

    private MessageFeedbackEntity feedback(FeedbackType type, FeedbackStatus status, FeedbackCategory category,
                                           LocalDateTime timestamp) {
        var entity = new MessageFeedbackEntity();
        entity.setUserUuid("search-it-user");
        entity.setConversationUuid("c1");
        entity.setMessageUuid("m1");
        entity.setScore(-1);
        entity.setFeedbackType(type);
        entity.setStatus(status);
        entity.setCategory(category);
        entity.setTimestamp(timestamp);
        return messageFeedbackRepository.saveAndFlush(entity);
    }

    private static List<Long> ids(List<MessageFeedbackEntity> entities) {
        return entities.stream().map(MessageFeedbackEntity::getId).toList();
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:"
                        + environment.getRequiredProperty("local.server.port") + "/zia" + path))
                // Première génération de springdoc lente sous charge (build complet).
                .timeout(Duration.ofSeconds(60));
    }
}
