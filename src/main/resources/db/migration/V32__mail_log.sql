-- F25b : journal des mails envoyés depuis le chat (tool send_email), pour la traçabilité des envois.
-- nLPD : ni le corps ni le contenu des pièces jointes ne sont conservés, seulement les destinataires, l'objet, le nom et
-- la taille des pièces jointes. Le journal n'est pas supprimé avec la conversation (conversation_id sans clé étrangère).
CREATE TABLE mail_log (
    id              BIGSERIAL PRIMARY KEY,
    user_uuid       VARCHAR(255) NOT NULL,
    conversation_id VARCHAR(255),
    recipients      TEXT         NOT NULL,
    subject         TEXT,
    attachments     TEXT,
    status          VARCHAR(10)  NOT NULL,
    error           VARCHAR(255),
    sent_at         TIMESTAMP(6) NOT NULL
);
