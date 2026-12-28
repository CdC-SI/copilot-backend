-- F25a : adresse mail de l'utilisateur, renseignée seulement une fois validée par un code envoyé à cette adresse.
-- Elle sert d'expéditeur aux mails envoyés depuis ZIA.
ALTER TABLE users ADD COLUMN email VARCHAR(320);

-- Dernier code de validation (un par utilisateur), conservé sous forme d'empreinte SHA-256. code_hash est vidé une fois
-- le code consommé (adresse validée, code expiré ou essais épuisés) : sent_at garde le délai de renvoi.
CREATE TABLE email_verification (
    user_uuid  VARCHAR(255) PRIMARY KEY,
    email      VARCHAR(320) NOT NULL,
    code_hash  VARCHAR(64),
    sent_at    TIMESTAMP(6) NOT NULL,
    expires_at TIMESTAMP(6) NOT NULL,
    attempts   INT          NOT NULL DEFAULT 0
);
