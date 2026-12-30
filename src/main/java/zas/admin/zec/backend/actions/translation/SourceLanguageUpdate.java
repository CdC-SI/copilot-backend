package zas.admin.zec.backend.actions.translation;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;

/**
 * Modification d'une langue source validée (le code, identifiant, ne change pas).
 */
public record SourceLanguageUpdate(
        @NotNull(message = "La date de validation est obligatoire")
        LocalDate validatedOn,

        @Size(max = 500, message = "La remarque ne peut pas dépasser 500 caractères")
        String remark
) {}
