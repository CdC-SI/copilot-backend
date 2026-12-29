package zas.admin.zec.backend.actions.rate;

/** Le message n'existe pas pour cet utilisateur ou ne contient aucune traduction de zia-translation (réponse 404). */
public class TranslationNotFoundException extends RuntimeException {

    public TranslationNotFoundException(String conversationId, String messageId) {
        super("No translation in message " + messageId + " of conversation " + conversationId);
    }
}
