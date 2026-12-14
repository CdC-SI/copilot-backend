-- F4a : artefact produit par ZIA dans une conversation (document Markdown), modifiable par ZIA et par l'utilisateur.
-- Une seule version courante (pas d'historique pour l'instant) ; supprimé avec la conversation.
CREATE TABLE artifact (
    id                UUID         PRIMARY KEY,
    user_uuid         VARCHAR(255) NOT NULL,
    conversation_uuid VARCHAR(255) NOT NULL,
    type              VARCHAR(32)  NOT NULL,
    title             VARCHAR(255) NOT NULL,
    content           TEXT         NOT NULL,
    created_at        TIMESTAMP(6) NOT NULL,
    updated_at        TIMESTAMP(6) NOT NULL
);

CREATE INDEX idx_artifact_conversation ON artifact (user_uuid, conversation_uuid, created_at);
