package zas.admin.zec.backend.config.properties;

import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;
import java.util.List;

/**
 * Approbation humaine des appels de tools (T1).
 *
 * @param requiredTools              noms des tools dont chaque appel doit être approuvé par l'utilisateur
 * @param timeout                    délai d'attente de la décision ; au-delà, l'appel est refusé d'office. Doit rester
 *                                   nettement inférieur à {@code spring.mvc.async.request-timeout}, qui borne toute la
 *                                   réponse en streaming ; la connexion reste ouverte pendant l'attente grâce au
 *                                   heartbeat ({@link ConversationStreamProperties#heartbeatInterval()}).
 * @param conversationGrantableTools tools soumis à approbation que l'utilisateur peut autoriser pour toute une
 *                                   conversation (F9a) ; jamais un tool qui agit (écriture, envoi)
 * @param editableTools              tools dont chaque appel est soumis à approbation, l'utilisateur pouvant modifier
 *                                   les arguments avant d'approuver (F25b, brouillon de mail) ; jamais autorisables
 *                                   pour la conversation
 * @param editableTimeout            délai d'attente de la décision pour ces tools ({@code timeout} si absent)
 */
@Validated
@ConfigurationProperties(prefix = "zia.tools.approval")
public record ToolApprovalProperties(List<String> requiredTools, @NotNull Duration timeout,
                                     List<String> conversationGrantableTools, List<String> editableTools,
                                     Duration editableTimeout) {

    @ConstructorBinding
    public ToolApprovalProperties {
        requiredTools = names(requiredTools);
        conversationGrantableTools = names(conversationGrantableTools);
        editableTools = names(editableTools);
        editableTimeout = editableTimeout == null ? timeout : editableTimeout;
    }

    public ToolApprovalProperties(List<String> requiredTools, Duration timeout) {
        this(requiredTools, timeout, List.of());
    }

    public ToolApprovalProperties(List<String> requiredTools, Duration timeout, List<String> conversationGrantableTools) {
        this(requiredTools, timeout, conversationGrantableTools, List.of(), null);
    }

    private static List<String> names(List<String> names) {
        return names == null ? List.of()
                : names.stream().map(String::strip).filter(name -> !name.isEmpty()).toList();
    }
}
