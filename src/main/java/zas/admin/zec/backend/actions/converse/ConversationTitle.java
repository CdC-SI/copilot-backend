package zas.admin.zec.backend.actions.converse;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.LocalDateTime;

/** Titre d'une conversation ; {@code navs} : NAVS du dossier épinglé (F9c), omis sans dossier. */
public record ConversationTitle(
        @JsonAlias("chat_title") String title,
        @JsonAlias("user_uuid") String userId,
        @JsonAlias("conversation_uuid") String conversationId,
        ConversationType type,
        LocalDateTime timestamp,
        @JsonInclude(JsonInclude.Include.NON_NULL) String navs) {}