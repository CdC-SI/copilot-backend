package zas.admin.zec.backend.prompts;

import java.util.List;

/**
 * Prompts LLM externalisés dans {@code src/main/resources/prompts/<langue>/<clé>.txt} (fr, de, it), avec les
 * variables attendues par chacun.
 */
public enum PromptId {

    /** Prompt système de l'agent unique ({@code RAGChatService}). */
    AGENTIC_SYSTEM("agentic-system", "response_format"),
    /** Règles de l'outil zia-mcp {@code list_insured_documents}, ajoutées au prompt système quand il est offert (F9a). */
    INSURED_DOCUMENTS_RULES("insured-documents-rules"),
    /**
     * Règles de l'outil zia-mcp {@code read_insured_document}, ajoutées après {@link #INSURED_DOCUMENTS_RULES} quand
     * les deux outils sont offerts (F9e).
     */
    INSURED_DOCUMENT_READING_RULES("insured-document-reading-rules"),
    /** Règles des tools de traduction ({@code TranslationTool}), ajoutées au prompt système s'ils sont offerts (F7). */
    TRANSLATION_RULES("translation-rules"),
    /** Règles du tool d'envoi de mails ({@code MailTool}), ajoutées au prompt système s'il est offert (F25b). */
    MAIL_RULES("mail-rules"),
    /** Consigne de recherche obligatoire lorsque l'utilisateur a choisi le workspace. */
    FORCED_RETRIEVAL_DIRECTIVE("forced-retrieval-directive", "workspace"),
    /** Classification de la question parmi les workspaces ({@code RAGTool}). */
    WORKSPACE_INFERENCE("workspace-inference", "workspaces", "default_workspace"),
    /** Génération du titre d'une nouvelle conversation. */
    CONVERSATION_TITLE("conversation-title", "answer"),
    /** Résumé incrémental des tours anciens d'une conversation (mémoire conversationnelle). */
    CONVERSATION_SUMMARY("conversation-summary", "previous_summary", "turns");

    private final String key;
    private final List<String> variables;

    /** {@code variables} : variables {@code {{nom}}} du prompt, rendues par {@link Prompt#render}. */
    PromptId(String key, String... variables) {
        this.key = key;
        this.variables = List.of(variables);
    }

    /** Nom du fichier (sans extension) et clé de traçabilité. */
    public String key() {
        return key;
    }

    public List<String> variables() {
        return variables;
    }
}
