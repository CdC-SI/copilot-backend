package zas.admin.zec.backend.config.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * Tâches longues en arrière-plan (F8).
 *
 * @param pollInterval intervalle du worker (réservation des tâches en attente, renouvellement des baux)
 * @param lease        bail d'une tâche en cours, renouvelé tant que son instance tourne ; échu, la tâche est
 *                     considérée interrompue (instance arrêtée) et passe en échec
 * @param concurrency  nombre de tâches exécutées en même temps par instance
 */
@ConfigurationProperties(prefix = "zia.tasks")
public record TaskProperties(
        @DefaultValue("2s") Duration pollInterval,
        @DefaultValue("2m") Duration lease,
        @DefaultValue("2") int concurrency
) {
}
