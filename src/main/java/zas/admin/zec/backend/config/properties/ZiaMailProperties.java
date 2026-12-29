package zas.admin.zec.backend.config.properties;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;
import java.util.List;
import java.util.Locale;

/**
 * Envoi de mails depuis ZIA (F25). L'utilisateur valide d'abord son adresse (F25a) : un code lui est envoyé depuis
 * {@code from}. Il peut ensuite envoyer des mails depuis le chat (F25b, tool {@code send_email}).
 *
 * @param enabled            fonction offerte aux utilisateurs
 * @param from               expéditeur des codes de validation (adresse no-reply), et des mails de l'utilisateur si
 *                           {@code sendAsUser} est faux
 * @param allowedDomains     domaines acceptés pour l'adresse de l'utilisateur (le premier sert à la suggestion) et pour
 *                           les destinataires de ses mails
 * @param maxRecipients      destinataires (à et cc) au plus par mail
 * @param maxAttachmentsSize taille totale maximale des pièces jointes d'un mail
 * @param sendAsUser         mail envoyé avec l'adresse de l'utilisateur pour expéditeur ; sinon depuis {@code from},
 *                           avec l'adresse de l'utilisateur en Reply-To
 */
@Validated
@ConfigurationProperties(prefix = "zia.mail")
public record ZiaMailProperties(boolean enabled, @NotBlank String from, @NotEmpty List<String> allowedDomains,
                                @NotNull @Valid Verification verification,
                                @DefaultValue("20") @Positive int maxRecipients,
                                @DefaultValue("10MB") @NotNull DataSize maxAttachmentsSize,
                                @DefaultValue("true") boolean sendAsUser) {

    public ZiaMailProperties {
        allowedDomains = allowedDomains == null ? List.of() : allowedDomains.stream()
                .map(domain -> domain.strip().toLowerCase(Locale.ROOT)).filter(domain -> !domain.isEmpty()).toList();
    }

    /**
     * @param codeTtl     durée de validité d'un code
     * @param maxAttempts essais autorisés pour un code ; au-delà, il faut en demander un nouveau
     * @param resendDelay délai minimal entre deux envois de code
     */
    public record Verification(@NotNull Duration codeTtl, @Positive int maxAttempts, @NotNull Duration resendDelay) {
    }
}
