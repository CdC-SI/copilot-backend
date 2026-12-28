package zas.admin.zec.backend.actions.translation;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;

/**
 * Langue source dont la traduction a été testée et validée par des humains (F29) : code ISO 639-1.
 */
public record SourceLanguage(
        @NotBlank(message = "Le code de la langue est obligatoire")
        String code,

        @NotNull(message = "La date de validation est obligatoire")
        LocalDate validatedOn,

        @Size(max = 500, message = "La remarque ne peut pas dépasser 500 caractères")
        String remark
) {}
