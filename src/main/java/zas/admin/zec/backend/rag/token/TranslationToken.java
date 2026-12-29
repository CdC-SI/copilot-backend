package zas.admin.zec.backend.rag.token;

import java.util.Map;

/**
 * Traduction faite par zia-translation pendant le tour ({@code translate_text}) : envoyée au frontend (événement
 * {@code translation}) et enregistrée avec la réponse ({@code chat_history.translation_meta}), pour que les pouces
 * notent la traduction.
 *
 * @param sourceText     texte passé tel quel à {@code translate_text}
 * @param translatedText traduction rendue par zia-translation
 * @param details        langues, modèle et prompt connus (clés {@code sourceLanguage}, {@code targetLanguage},
 *                       {@code model}, {@code promptName}, {@code promptVersion})
 */
public record TranslationToken(String sourceText, String translatedText, Map<String, Object> details)
        implements Token {

    /** Forme enregistrée dans {@code chat_history.translation_meta} et envoyée dans l'historique. */
    public Map<String, Object> toMap() {
        return Map.of("sourceText", sourceText, "translatedText", translatedText, "metadata", details);
    }

    @Override
    public String content() {
        return "";
    }

    @Override
    public Map<String, String> metadata() {
        return Map.of();
    }
}
