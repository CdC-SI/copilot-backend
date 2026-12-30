package zas.admin.zec.backend.persistence.entity;

/** Type d'erreur signalé sur un passage d'une traduction de zia-translation. */
public enum TranslationErrorType {
    TERMINOLOGY,
    UNTRANSLATED,
    OMISSION,
    ADDITION,
    GRAMMAR,
    STYLE,
    NUMBERS_NAMES,
    OTHER
}
