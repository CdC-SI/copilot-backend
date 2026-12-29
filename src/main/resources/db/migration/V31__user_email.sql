-- F25a : adresse mail de l'utilisateur, renseignée seulement une fois validée par un code envoyé à cette adresse.
-- Elle sert d'expéditeur aux mails envoyés depuis ZIA.
ALTER TABLE users ADD COLUMN email VARCHAR(320);

-- Dernière demande de validation (une par utilisateur), code conservé sous forme d'empreinte SHA-256. email et code_hash
-- sont vidés une fois le code consommé (adresse validée, code expiré ou essais épuisés) : sent_at garde le délai de
-- renvoi. Les demandes terminées sont purgées chaque jour.
CREATE TABLE email_verification (
    user_uuid  VARCHAR(255) PRIMARY KEY,
    email      VARCHAR(320),
    code_hash  VARCHAR(64),
    sent_at    TIMESTAMP(6) NOT NULL,
    expires_at TIMESTAMP(6) NOT NULL,
    attempts   INT          NOT NULL DEFAULT 0
);
