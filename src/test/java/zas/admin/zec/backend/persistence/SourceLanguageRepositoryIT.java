package zas.admin.zec.backend.persistence;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import zas.admin.zec.backend.persistence.repository.SourceLanguageRepository;
import zas.admin.zec.backend.tools.document.AbstractDocumentLookupIT;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/** Langues sources validées (V30, F29) : la création ne remplace jamais une langue existante. */
class SourceLanguageRepositoryIT extends AbstractDocumentLookupIT {

    @Autowired
    private SourceLanguageRepository repository;

    @Test
    void insertIfAbsent_keepsTheExistingLanguage() {
        var day = LocalDate.of(2026, 12, 1);

        assertThat(repository.insertIfAbsent("es", day, "Première validation")).isEqualTo(1);
        assertThat(repository.insertIfAbsent("es", day.plusDays(1), null)).isZero();

        assertThat(repository.findById("es")).hasValueSatisfying(language -> {
            assertThat(language.getValidatedOn()).isEqualTo(day);
            assertThat(language.getRemark()).isEqualTo("Première validation");
        });
    }
}
