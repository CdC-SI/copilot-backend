package zas.admin.zec.backend.actions.converse;

import ch.admin.zas.jweb.securityevents.core.utils.OPDOOperation;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.Resource;
import org.springframework.http.*;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import reactor.core.publisher.Flux;
import reactor.util.context.Context;
import tools.jackson.databind.json.JsonMapper;
import zas.admin.zec.backend.actions.authorize.UserService;
import zas.admin.zec.backend.config.properties.ConversationStreamProperties;
import zas.admin.zec.backend.config.security.RequireUser;
import zas.admin.zec.backend.config.security.DossierAccess;
import zas.admin.zec.backend.config.security.UserToken;
import zas.admin.zec.backend.tools.OpdoPersonalData;
import zas.admin.zec.backend.tools.SecurityLogging;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

@Slf4j
@RequireUser
@RestController
@RequestMapping("/api/conversations")
public class ConversationController {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final UserService userService;
    private final ConversationService conversationService;
    private final SecurityLogging securityLogging;
    private final ConversationStreamProperties streamProperties;

    public ConversationController(UserService userService, ConversationService conversationService, SecurityLogging securityLogging,
                                  ConversationStreamProperties streamProperties) {
        this.userService = userService;
        this.conversationService = conversationService;
        this.securityLogging = securityLogging;
        this.streamProperties = streamProperties;
    }

    @GetMapping("/workspaces")
    public ResponseEntity<List<String>> getWorkspaces() {
        return ResponseEntity.ok(conversationService.getWorkspaces());
    }

    @GetMapping("/titles")
    public ResponseEntity<List<ConversationTitle>> getConversationTitles(Authentication authentication) {
        var userUuid = userService.getUuid(authentication.getName());
        var user = userService.getByUsername(authentication.getName());
        var titles = conversationService.getTitlesByUserId(userUuid);
        securityLogging.log("Accès aux conversations de l'utilisateur", OPDOOperation.READING,
                List.of(OpdoPersonalData.builder().field("firstName", user.firstName()).field("lastName", user.lastName()).build()));
        return ResponseEntity.ok(titles);
    }

    @PutMapping("/titles/{conversationId}")
    public ResponseEntity<Void> updateConversationTitle(@PathVariable String conversationId, @RequestBody ConversationTitleUpdate titleUpdate, Authentication authentication) {
        var userUuid = userService.getUuid(authentication.getName());
        conversationService.renameConversation(userUuid, conversationId, titleUpdate.newTitle());
        return ResponseEntity.ok().build();
    }

    @GetMapping("/{conversationId}")
    public ResponseEntity<Conversation> getConversation(@PathVariable String conversationId, Authentication authentication) {
        var userUuid = userService.getUuid(authentication.getName());
        var user = userService.getByUsername(authentication.getName());
        var conversation = conversationService.getByConversationIdAndUserId(conversationId, userUuid);
        securityLogging.log("Accès au contenu d'une conversation", OPDOOperation.READING,
                List.of(OpdoPersonalData.builder().field("firstName", user.firstName()).field("lastName", user.lastName()).build()));
        return ResponseEntity.ok(conversation);
    }

    @PostMapping("/init")
    public ResponseEntity<Void> initConversation(@RequestBody List<FAQMessage> messages, Authentication authentication) {
        var userUuid = userService.getUuid(authentication.getName());
        var conversationId = UUID.randomUUID().toString();
        conversationService.initConversation(userUuid, conversationId, messages);

        return ResponseEntity.status(HttpStatus.CREATED).build();
    }

    @PutMapping("/{conversationId}")
    public ResponseEntity<Void> updateConversation(@PathVariable String conversationId, @RequestBody List<FAQMessage> messages, Authentication authentication) {
        var userUuid = userService.getUuid(authentication.getName());
        conversationService.update(userUuid, conversationId, messages);

        return ResponseEntity.ok().build();
    }

    @DeleteMapping("/{conversationId}")
    public ResponseEntity<Void> deleteConversation(@PathVariable String conversationId, Authentication authentication) {
        var userUuid = userService.getUuid(authentication.getName());
        var user = userService.getByUsername(authentication.getName());
        conversationService.delete(userUuid, conversationId);
        securityLogging.log("Suppression d'une conversation", OPDOOperation.DELETION,
                List.of(OpdoPersonalData.builder().field("firstName", user.firstName()).field("lastName", user.lastName()).build()));
        return ResponseEntity.ok().build();
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE, produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<String>> askQuestion(@ModelAttribute Question question, Authentication authentication) {
        var userUuid = userService.getUuid(authentication.getName());
        var context = UserToken.with(Context.empty(), UserToken.bearer(authentication))
                .put(DossierAccess.CONTEXT_KEY, DossierAccess.granted(authentication));
        return toServerSentEvents(conversationService.streamAnswer(question.withDefaults(), userUuid, context));
    }

    /**
     * T6 : reprise du flux d'une génération après une déconnexion. Les événements d'identifiant supérieur à
     * {@code Last-Event-ID} (tous sans cet en-tête) sont renvoyés, puis le flux suit la génération jusqu'à sa fin.
     *
     * @return 404 si la génération est inconnue, d'un autre utilisateur ou terminée (réponse enregistrée : la relire
     * avec la conversation)
     */
    @GetMapping(path = "/{conversationId}/generations/{messageId}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<Flux<ServerSentEvent<String>>> resumeGeneration(
            @PathVariable String conversationId, @PathVariable String messageId,
            @RequestHeader(name = "Last-Event-ID", required = false) Long lastEventId, Authentication authentication) {
        var userUuid = userService.getUuid(authentication.getName());
        return conversationService.resumeAnswer(userUuid, conversationId, messageId, lastEventId == null ? -1 : lastEventId)
                .map(events -> ResponseEntity.ok(toServerSentEvents(events)))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    private Flux<ServerSentEvent<String>> toServerSentEvents(Flux<GenerationRegistry.Event> events) {
        // La gateway coupe une connexion inactive (30 s) : le flux peut se taire plus longtemps (approbation, LLM).
        return SseHeartbeat.withHeartbeat(events.map(ConversationController::toServerSentEvent),
                streamProperties.heartbeatInterval());
    }

    /**
     * F3b : arrête une génération en cours. Le flux de la réponse se poursuit jusqu'à l'enregistrement de la réponse
     * partielle et se termine par {@code done {interrupted: true}}.
     *
     * @return 202 si l'arrêt est demandé, 404 si la génération est inconnue, déjà terminée ou d'un autre utilisateur
     */
    @PostMapping("/{conversationId}/generations/{messageId}/stop")
    public ResponseEntity<Void> stopGeneration(@PathVariable String conversationId, @PathVariable String messageId,
                                               Authentication authentication) {
        var userUuid = userService.getUuid(authentication.getName());
        return conversationService.stopGeneration(userUuid, conversationId, messageId)
                ? ResponseEntity.accepted().build()
                : ResponseEntity.notFound().build();
    }

    /**
     * T1 : décision de l'utilisateur sur un appel de tool annoncé par l'événement {@code approval_required}, avec les
     * arguments modifiés par l'utilisateur pour un tool modifiable (F25b).
     *
     * @return 204 si la décision est prise en compte, 400 si la décision est absente, si le tool ne peut pas être
     * autorisé pour la conversation ou si des arguments sont fournis pour un tool non modifiable ou sans approuver,
     * 404 si la demande est inconnue, déjà tranchée (expirée, annulée) ou d'un autre utilisateur
     */
    @PostMapping("/{conversationId}/approvals/{approvalId}")
    public ResponseEntity<Void> decideToolApproval(@PathVariable String conversationId, @PathVariable String approvalId,
                                                   @RequestBody ToolApprovalDecision decision,
                                                   Authentication authentication) {
        if (decision == null || decision.decision() == null) {
            return ResponseEntity.badRequest().build();
        }
        var userUuid = userService.getUuid(authentication.getName());
        return switch (conversationService.decideToolApproval(userUuid, conversationId, approvalId,
                decision.decision().verdict(), decision.arguments())) {
            case RECORDED -> ResponseEntity.noContent().build();
            case NOT_GRANTABLE, NOT_EDITABLE -> ResponseEntity.badRequest().build();
            case UNKNOWN -> ResponseEntity.notFound().build();
        };
    }

    /** T1 : {@code event: <type>} et {@code data: <json>} ; T6 : {@code id: <rang de l'événement>}. */
    static ServerSentEvent<String> toServerSentEvent(GenerationRegistry.Event event) {
        return ServerSentEvent.builder(JSON.writeValueAsString(event.event().data()))
                .id(Long.toString(event.id()))
                .event(event.event().type())
                .build();
    }

    @GetMapping("/{conversationId}/attachments/{attachmentId}")
    public ResponseEntity<Resource> getAttachment(@PathVariable String conversationId, @PathVariable Long attachmentId, Authentication authentication) {
        var userUuid = userService.getUuid(authentication.getName());
        var attachment = conversationService.getAttachment(conversationId, attachmentId, userUuid);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(attachment.filename(), StandardCharsets.UTF_8).build().toString())
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .body(attachment.content());
    }

    @PostMapping(path = "/attachments", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<AttachmentUploadResponse> uploadAttachment(@RequestParam(required = false) String conversationId, List<MultipartFile> files, Authentication authentication) {
        var userUuid = userService.getUuid(authentication.getName());
        // Les erreurs (UploadException) sont renvoyées avec un code explicite par ExceptionsHandler.
        var conversationAttachments = conversationService.attachFilesToConversation(conversationId, userUuid, files);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(AttachmentUploadResponse.pending(conversationAttachments));
    }

    /**
     * Endpoint de polling : retourne le statut agrégé (PENDING / PROCESSED / FAILED) des pièces jointes
     * d'une conversation. À appeler après le POST /attachments (202) jusqu'à obtenir PROCESSED ou FAILED.
     */
    @GetMapping("/{conversationId}/attachments")
    public ResponseEntity<AttachmentUploadResponse> getAttachmentsStatus(@PathVariable String conversationId, Authentication authentication) {
        var userUuid = userService.getUuid(authentication.getName());
        return ResponseEntity.ok(conversationService.getAttachmentsStatus(conversationId, userUuid));
    }

    @DeleteMapping("/attachments/{attachmentId}")
    public ResponseEntity<Void> deleteAttachment(@PathVariable Long attachmentId, Authentication authentication) {
        var userUuid = userService.getUuid(authentication.getName());
        conversationService.deleteAttachment(attachmentId, userUuid);
        return ResponseEntity.ok().build();
    }
}
