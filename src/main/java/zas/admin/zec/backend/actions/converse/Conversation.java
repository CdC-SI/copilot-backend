package zas.admin.zec.backend.actions.converse;

import jakarta.annotation.Nullable;

import java.util.List;

/** @param generation réponse encore produite (T6), absente des messages ; {@code null} sinon */
public record Conversation(String conversationId, String userId, List<Message> messages, List<Attachment> attachments,
                           @Nullable ActiveGeneration generation) {
}
