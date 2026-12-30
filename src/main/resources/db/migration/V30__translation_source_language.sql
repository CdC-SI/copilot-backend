-- F29 : langues sources dont la traduction a été testée et validée par des humains, affichées dans l'aide.
CREATE TABLE translation_source_language (
    code         VARCHAR(2)   PRIMARY KEY,
    validated_on DATE         NOT NULL,
    remark       VARCHAR(500)
);
