-- F9c : dossier d'un assuré (NAVS) épinglé à une conversation par l'utilisateur (panneau « Dossier »).
-- Supprimé avec la conversation.
CREATE TABLE conversation_dossier (
    user_uuid         VARCHAR(255) NOT NULL,
    conversation_uuid VARCHAR(255) NOT NULL,
    navs              VARCHAR(16)  NOT NULL,
    updated_at        TIMESTAMP(6) NOT NULL,
    CONSTRAINT pk_conversation_dossier PRIMARY KEY (user_uuid, conversation_uuid)
);
