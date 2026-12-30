package zas.admin.zec.backend.tools;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionSystemException;
import zas.admin.zec.backend.config.properties.ToolApprovalProperties;
import zas.admin.zec.backend.persistence.repository.ToolApprovalGrantRepository;
import zas.admin.zec.backend.tools.ToolApprovalService.Approval;
import zas.admin.zec.backend.tools.ToolApprovalService.Decision;
import zas.admin.zec.backend.tools.ToolApprovalService.DecisionOutcome;
import zas.admin.zec.backend.tools.ToolApprovalService.Verdict;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/** Cycle de vie d'une demande d'approbation (T1) : décision, expiration, annulation, interruption. */
class ToolApprovalServiceTest {

    private static ToolApprovalService service(Duration timeout, String... tools) {
        return new ToolApprovalService(new ToolApprovalProperties(List.of(tools), timeout));
    }

    @Test
    void onlyConfiguredToolsRequireApproval() {
        var approvals = service(Duration.ofSeconds(5), " get_attachment_content ", " ");

        assertTrue(approvals.requiresApproval("get_attachment_content"));
        assertFalse(approvals.requiresApproval("search_social_insurance_documentation"));
        assertFalse(service(Duration.ofSeconds(5)).requiresApproval("get_attachment_content"));
    }

    @Test
    void unknownRequestIsCancelledAndCannotBeDecided() {
        var approvals = service(Duration.ofSeconds(5));

        assertEquals(Decision.CANCELLED, approvals.await("inconnue"));
        assertFalse(approvals.decide("u1", "c1", "inconnue", true));
    }

    @Test
    void decisionTakenBeforeTheWaitIsReturnedAndTheRequestRemoved() {
        var approvals = service(Duration.ofSeconds(5));
        var request = approvals.open("u1", "c1");

        assertTrue(approvals.decide("u1", "c1", request.approvalId(), false));
        assertFalse(approvals.decide("u1", "c1", request.approvalId(), true), "premier verdict conservé");

        assertEquals(Decision.REJECTED, approvals.await(request.approvalId()));
        assertFalse(approvals.decide("u1", "c1", request.approvalId(), true), "demande retirée");
    }

    @Test
    void requestAlreadyExpiredWhenAwaitedIsExpired() {
        var approvals = service(Duration.ZERO);
        var request = approvals.open("u1", "c1");

        assertEquals(Decision.EXPIRED, approvals.await(request.approvalId()));
    }

    @Test
    void lateDecisionExpiresTheRequest() throws InterruptedException {
        var approvals = service(Duration.ofMillis(1));
        var request = approvals.open("u1", "c1");
        Thread.sleep(20);

        assertFalse(approvals.decide("u1", "c1", request.approvalId(), true));
        assertEquals(Decision.EXPIRED, approvals.await(request.approvalId()));
    }

    @Test
    void waitWithoutDecisionTimesOut() {
        var approvals = service(Duration.ofMillis(50));
        var request = approvals.open("u1", "c1");

        assertEquals(Decision.EXPIRED, approvals.await(request.approvalId()));
    }

    @Test
    void interruptedWaitIsCancelledAndKeepsTheInterruptFlag() {
        var approvals = service(Duration.ofSeconds(30));
        var request = approvals.open("u1", "c1");

        Thread.currentThread().interrupt();
        try {
            assertEquals(Decision.CANCELLED, approvals.await(request.approvalId()));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void cancelAllOnlyCancelsTheRequestsOfTheConversation() {
        var approvals = service(Duration.ofSeconds(30));
        var mine = approvals.open("u1", "c1");
        var otherConversation = approvals.open("u1", "c2");
        var otherUser = approvals.open("u2", "c1");

        approvals.cancelAll("u1", "c1");

        assertEquals(Decision.CANCELLED, approvals.await(mine.approvalId()));
        assertTrue(approvals.decide("u1", "c2", otherConversation.approvalId(), true));
        assertTrue(approvals.decide("u2", "c1", otherUser.approvalId(), true));
        assertEquals(Decision.APPROVED, approvals.await(otherConversation.approvalId()));
    }

    private static final String INSURED = "list_insured_documents";
    private static final String ATTACHMENT = "get_attachment_content";

    private final ToolApprovalGrantRepository grants = mock(ToolApprovalGrantRepository.class);

    private ToolApprovalService grantingService(Duration timeout) {
        return new ToolApprovalService(new ToolApprovalProperties(List.of(INSURED, ATTACHMENT), timeout,
                List.of(" " + INSURED + " ", "other_tool")), grants);
    }

    @Test
    void onlyGrantableToolsRequiringApprovalCanBeGrantedForTheConversation() {
        var approvals = grantingService(Duration.ofSeconds(5));

        assertTrue(approvals.canBeGrantedForConversation(INSURED));
        assertFalse(approvals.canBeGrantedForConversation(ATTACHMENT));
        assertFalse(approvals.canBeGrantedForConversation("other_tool"), "non soumis à approbation");
        assertFalse(approvals.canBeGrantedForConversation(null));
        assertFalse(new ToolApprovalService(new ToolApprovalProperties(List.of(INSURED), Duration.ofSeconds(5),
                List.of(INSURED))).canBeGrantedForConversation(INSURED), "sans persistance");
        assertTrue(approvals.open("u1", "c1", INSURED).conversationGrantAllowed());
        assertFalse(approvals.open("u1", "c1", ATTACHMENT).conversationGrantAllowed());
        assertFalse(approvals.open("u1", "c1").conversationGrantAllowed());
    }

    @Test
    void approvalForTheConversationIsPersistedBeforeTheCallIsReleased() throws Exception {
        var approvals = grantingService(Duration.ofSeconds(5));
        var request = approvals.open("u1", "c1", INSURED);
        var waiting = CompletableFuture.supplyAsync(() -> approvals.await(request.approvalId()));
        var releasedBeforeTheGrant = new AtomicBoolean(true);
        doAnswer(invocation -> {
            releasedBeforeTheGrant.set(waiting.isDone());
            return null;
        }).when(grants).grant(anyString(), anyString(), anyString(), any());

        assertEquals(DecisionOutcome.RECORDED,
                approvals.decide("u1", "c1", request.approvalId(), Verdict.APPROVE_FOR_CONVERSATION));

        verify(grants).grant(eq("u1"), eq("c1"), eq(INSURED), any());
        assertFalse(releasedBeforeTheGrant.get());
        assertEquals(Decision.APPROVED, waiting.get(5, TimeUnit.SECONDS));
    }

    @Test
    void grantedToolNoLongerRequiresApprovalInThisConversation() {
        var approvals = grantingService(Duration.ofSeconds(5));
        when(grants.exists("u1", "c1", INSURED)).thenReturn(true);

        assertFalse(approvals.requiresApproval(INSURED, "u1", "c1"));
        assertTrue(approvals.requiresApproval(INSURED, "u1", "c2"));
        assertTrue(approvals.requiresApproval(INSURED, null, "c1"));
        assertTrue(approvals.requiresApproval(ATTACHMENT, "u1", "c1"), "tool non autorisable : grant ignoré");
        assertFalse(approvals.requiresApproval("search", "u1", "c1"));
        verify(grants, never()).exists(anyString(), anyString(), eq(ATTACHMENT));
    }

    @Test
    void unreadableGrantFallsBackToAskingForApproval() {
        var approvals = grantingService(Duration.ofSeconds(5));
        when(grants.exists("u1", "c1", INSURED)).thenThrow(new DataAccessResourceFailureException("db down"));

        assertTrue(approvals.requiresApproval(INSURED, "u1", "c1"));
    }

    @ParameterizedTest
    @ValueSource(classes = {DataAccessResourceFailureException.class, CannotCreateTransactionException.class,
            TransactionSystemException.class})
    void unsavedGrantStillApprovesTheCall(Class<? extends RuntimeException> failure) throws Exception {
        var approvals = grantingService(Duration.ofSeconds(5));
        var request = approvals.open("u1", "c1", INSURED);
        doThrow(failure.getConstructor(String.class).newInstance("db down")).when(grants).grant(anyString(),
                anyString(), anyString(), any());

        assertEquals(DecisionOutcome.RECORDED,
                approvals.decide("u1", "c1", request.approvalId(), Verdict.APPROVE_FOR_CONVERSATION));
        assertEquals(Decision.APPROVED, approvals.await(request.approvalId()));
    }

    @Test
    void toolThatCannotBeGrantedIsRejectedWithoutDecidingTheRequest() {
        var approvals = grantingService(Duration.ofSeconds(5));
        var request = approvals.open("u1", "c1", ATTACHMENT);

        assertEquals(DecisionOutcome.NOT_GRANTABLE,
                approvals.decide("u1", "c1", request.approvalId(), Verdict.APPROVE_FOR_CONVERSATION));
        assertEquals(DecisionOutcome.UNKNOWN,
                approvals.decide("u2", "c1", request.approvalId(), Verdict.APPROVE_FOR_CONVERSATION));
        assertEquals(DecisionOutcome.RECORDED, approvals.decide("u1", "c1", request.approvalId(), Verdict.REJECT));
        verifyNoInteractions(grants);
    }

    @Test
    void grantIsNotPersistedForAnExpiredOrAlreadyDecidedRequest() throws InterruptedException {
        var approvals = grantingService(Duration.ofMillis(1));
        var expired = approvals.open("u1", "c1", INSURED);
        Thread.sleep(20);
        assertEquals(DecisionOutcome.UNKNOWN,
                approvals.decide("u1", "c1", expired.approvalId(), Verdict.APPROVE_FOR_CONVERSATION));

        var cancelled = grantingService(Duration.ofSeconds(5));
        var request = cancelled.open("u1", "c1", INSURED);
        cancelled.cancelAll("u1", "c1");
        assertEquals(DecisionOutcome.UNKNOWN,
                cancelled.decide("u1", "c1", request.approvalId(), Verdict.APPROVE_FOR_CONVERSATION));

        verify(grants, never()).grant(anyString(), anyString(), anyString(), any());
    }

    @Test
    void conversationGrantNeedsAKnownUserAndConversation() {
        var approvals = grantingService(Duration.ofSeconds(5));
        var withoutUser = approvals.open(null, "c1", INSURED);
        var withoutConversation = approvals.open("u1", null, INSURED);

        assertTrue(approvals.requiresApproval(INSURED, "u1", null));
        assertFalse(withoutUser.conversationGrantAllowed());
        assertFalse(withoutConversation.conversationGrantAllowed());
        assertEquals(DecisionOutcome.NOT_GRANTABLE,
                approvals.decide(null, "c1", withoutUser.approvalId(), Verdict.APPROVE_FOR_CONVERSATION));
        assertEquals(DecisionOutcome.NOT_GRANTABLE,
                approvals.decide("u1", null, withoutConversation.approvalId(), Verdict.APPROVE_FOR_CONVERSATION));
        verifyNoInteractions(grants);
    }

    @Test
    void revokeAllDeletesTheGrantsOfTheConversation() {
        grantingService(Duration.ofSeconds(5)).revokeAll("u1", "c1");
        service(Duration.ofSeconds(5)).revokeAll("u1", "c1");

        verify(grants).deleteAll("u1", "c1");
    }

    @Test
    void deletingTheConversationCancelsItsRequestsSoThatALaterVerdictGrantsNothing() {
        var approvals = grantingService(Duration.ofSeconds(5));
        var request = approvals.open("u1", "c1", INSURED);
        var otherConversation = approvals.open("u1", "c2", INSURED);

        approvals.revokeAll("u1", "c1");

        assertEquals(DecisionOutcome.UNKNOWN,
                approvals.decide("u1", "c1", request.approvalId(), Verdict.APPROVE_FOR_CONVERSATION));
        assertEquals(Decision.CANCELLED, approvals.await(request.approvalId()));
        assertEquals(DecisionOutcome.RECORDED, approvals.decide("u1", "c2", otherConversation.approvalId(), Verdict.APPROVE));
        verify(grants, never()).grant(anyString(), anyString(), anyString(), any());
        verify(grants).deleteAll("u1", "c1");
    }

    @Test
    void deletingTheConversationWaitsForTheVerdictBeingRecordedThenDeletesItsGrant() throws Exception {
        var approvals = grantingService(Duration.ofSeconds(5));
        var request = approvals.open("u1", "c1", INSURED);
        var deletion = new AtomicReference<CompletableFuture<Void>>();
        var deletedDuringTheGrant = new AtomicBoolean(true);
        doAnswer(invocation -> {
            deletion.set(CompletableFuture.runAsync(() -> approvals.revokeAll("u1", "c1")));
            Thread.sleep(100);
            deletedDuringTheGrant.set(deletion.get().isDone());
            return null;
        }).when(grants).grant(anyString(), anyString(), anyString(), any());

        assertEquals(DecisionOutcome.RECORDED,
                approvals.decide("u1", "c1", request.approvalId(), Verdict.APPROVE_FOR_CONVERSATION));
        deletion.get().get(5, TimeUnit.SECONDS);

        assertFalse(deletedDuringTheGrant.get());
        var order = inOrder(grants);
        order.verify(grants).grant(eq("u1"), eq("c1"), eq(INSURED), any());
        order.verify(grants).deleteAll("u1", "c1");
        assertEquals(Decision.APPROVED, approvals.await(request.approvalId()));
    }

    @Test
    void expirationDuringTheGrantKeepsTheRecordedVerdict() throws Exception {
        var approvals = grantingService(Duration.ofMillis(300));
        var request = approvals.open("u1", "c1", INSURED);
        var waiting = CompletableFuture.supplyAsync(() -> approvals.await(request.approvalId()));
        doAnswer(invocation -> {
            Thread.sleep(600);
            return null;
        }).when(grants).grant(anyString(), anyString(), anyString(), any());

        assertEquals(DecisionOutcome.RECORDED,
                approvals.decide("u1", "c1", request.approvalId(), Verdict.APPROVE_FOR_CONVERSATION));

        assertEquals(Decision.APPROVED, waiting.get(5, TimeUnit.SECONDS));
    }

    private static final String MAIL = "send_email";

    private ToolApprovalService editingService() {
        return new ToolApprovalService(new ToolApprovalProperties(List.of(ATTACHMENT), Duration.ofSeconds(5),
                List.of(MAIL), List.of(" " + MAIL + " "), Duration.ofMinutes(5)), grants);
    }

    @Test
    void editableToolAlwaysRequiresApprovalWithItsOwnTimeoutAndCannotBeGranted() {
        var approvals = editingService();
        var before = Instant.now();

        assertTrue(approvals.requiresApproval(MAIL));
        assertTrue(approvals.isEditable(MAIL));
        assertFalse(approvals.isEditable(ATTACHMENT));
        assertFalse(approvals.canBeGrantedForConversation(MAIL), "jamais autorisable pour la conversation");
        var mail = approvals.open("u1", "c1", MAIL);
        assertTrue(mail.editable());
        assertFalse(mail.conversationGrantAllowed());
        assertTrue(mail.expiresAt().isAfter(before.plus(Duration.ofMinutes(4))), mail.expiresAt().toString());
        var attachment = approvals.open("u1", "c1", ATTACHMENT);
        assertFalse(attachment.editable());
        assertTrue(attachment.expiresAt().isBefore(before.plus(Duration.ofMinutes(1))));
    }

    @Test
    void editedArgumentsAreReturnedWithTheApproval() {
        var approvals = editingService();
        var request = approvals.open("u1", "c1", MAIL);

        assertEquals(DecisionOutcome.RECORDED, approvals.decide("u1", "c1", request.approvalId(), Verdict.APPROVE,
                Map.of("subject", "Objet corrigé")));

        assertEquals(new Approval(Decision.APPROVED, "{\"subject\":\"Objet corrigé\"}"),
                approvals.awaitApproval(request.approvalId()));
    }

    /** F25d : « Ouvrir dans Outlook » tranche la demande sans exécuter, réservé aux outils modifiables. */
    @Test
    void draftVerdictIsReservedToEditableTools() {
        var approvals = editingService();
        var mail = approvals.open("u1", "c1", MAIL);
        var attachment = approvals.open("u1", "c1", ATTACHMENT);

        assertEquals(DecisionOutcome.NOT_EDITABLE, approvals.decide("u1", "c1", attachment.approvalId(),
                Verdict.DRAFT, null));
        assertEquals(DecisionOutcome.RECORDED, approvals.decide("u1", "c1", mail.approvalId(), Verdict.DRAFT,
                Map.of("subject", "Objet corrigé")));

        assertEquals(new Approval(Decision.DRAFTED, "{\"subject\":\"Objet corrigé\"}"),
                approvals.awaitApproval(mail.approvalId()));

        var otherEditable = new ToolApprovalService(new ToolApprovalProperties(List.of(), Duration.ofSeconds(5),
                List.of(), List.of(MAIL, "post_note"), Duration.ofMinutes(5)), grants);
        var note = otherEditable.open("u1", "c1", "post_note");
        assertEquals(DecisionOutcome.NOT_EDITABLE, otherEditable.decide("u1", "c1", note.approvalId(),
                Verdict.DRAFT, null), "brouillon Outlook réservé à send_email");
    }

    @Test
    void editedArgumentsAreRefusedWithoutApprovingOrForANonEditableTool() {
        var approvals = editingService();
        var mail = approvals.open("u1", "c1", MAIL);
        var attachment = approvals.open("u1", "c1", ATTACHMENT);

        assertEquals(DecisionOutcome.NOT_EDITABLE, approvals.decide("u1", "c1", mail.approvalId(), Verdict.REJECT,
                Map.of("subject", "x")));
        assertEquals(DecisionOutcome.NOT_EDITABLE, approvals.decide("u1", "c1", attachment.approvalId(),
                Verdict.APPROVE, Map.of("attachmentId", 3)));
        assertEquals(DecisionOutcome.UNKNOWN, approvals.decide("u2", "c1", mail.approvalId(), Verdict.APPROVE,
                Map.of("subject", "x")), "demande d'un autre utilisateur");

        assertEquals(DecisionOutcome.RECORDED, approvals.decide("u1", "c1", mail.approvalId(), Verdict.APPROVE));
        assertEquals(new Approval(Decision.APPROVED, null), approvals.awaitApproval(mail.approvalId()),
                "arguments du LLM inchangés");
    }
}
