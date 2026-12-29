-- Un seul stockage pour les feedbacks de message : réponse du chat (ANSWER) ou traduction zia-translation
-- (TRANSLATION), sur le message entier (segment NULL) ou sur un passage surligné.
-- Les lignes existantes deviennent des feedbacks ANSWER sur la réponse entière : aucune donnée n'est réécrite
-- (défaut constant : pas de réécriture de la table ; VARCHAR(255) -> TEXT : conversion binaire compatible).
-- Pas d'index unique : « un feedback entier par utilisateur et message » reste une règle du code, comme avant.
-- Pour une ligne TRANSLATION, question = texte source envoyé à zia-translation, answer = traduction complète.
ALTER TABLE chat_feedback
    ALTER COLUMN comment TYPE TEXT,
    ADD COLUMN feedback_type VARCHAR(20) NOT NULL DEFAULT 'ANSWER'
        CHECK (feedback_type = ANY (ARRAY['ANSWER', 'TRANSLATION']::TEXT[])),
    ADD COLUMN translation_index INTEGER CHECK (translation_index IS NULL OR translation_index >= 0), -- rang dans chat_history.translation_meta
    ADD COLUMN segment           TEXT,     -- passage surligné (réponse ou traduction), NULL = message entier
    ADD COLUMN segment_offset    INTEGER,  -- position du passage dans "sentence"
    ADD COLUMN sentence          TEXT,     -- phrase(s) contenant le passage
    ADD COLUMN error_type        VARCHAR(30)
        CHECK (error_type IS NULL OR error_type = ANY (ARRAY['TERMINOLOGY', 'UNTRANSLATED', 'OMISSION', 'ADDITION',
                                                             'GRAMMAR', 'STYLE', 'NUMBERS_NAMES', 'OTHER']::TEXT[])),
    ADD COLUMN correction        TEXT,
    ADD COLUMN source_language   VARCHAR(40),   -- copiés de chat_history.translation_meta
    ADD COLUMN target_language   VARCHAR(40),
    ADD COLUMN model             VARCHAR(255),
    ADD COLUMN prompt_name       VARCHAR(50),
    ADD COLUMN prompt_version    VARCHAR(20),
    ADD CONSTRAINT chk_chat_feedback_translation_only
        CHECK (feedback_type = 'TRANSLATION' OR (error_type IS NULL AND correction IS NULL));

CREATE INDEX idx_chat_feedback_type ON chat_feedback (feedback_type);
