package zas.admin.zec.backend.actions.translation;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import zas.admin.zec.backend.persistence.entity.SourceLanguageEntity;
import zas.admin.zec.backend.persistence.repository.SourceLanguageRepository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SourceLanguageServiceTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 1);

    private final SourceLanguageRepository repository = mock(SourceLanguageRepository.class);
    private final SourceLanguageService service = new SourceLanguageService(repository);

    @Test
    void getAll_returnsLanguagesSortedByTheRepository() {
        when(repository.findAllByOrderByCodeAsc()).thenReturn(List.of(entity("en", "Testée sur 20 courriers"), entity("es", null)));

        assertThat(service.getAll()).containsExactly(
                new SourceLanguage("en", DAY, "Testée sur 20 courriers"), new SourceLanguage("es", DAY, null));
    }

    @Test
    void create_normalizesTheCodeAndTheRemark() {
        when(repository.insertIfAbsent(any(), any(), any())).thenReturn(1);

        var created = service.create(new SourceLanguage(" ES ", DAY, "  Validée par le service linguistique  "));

        assertThat(created).isEqualTo(new SourceLanguage("es", DAY, "Validée par le service linguistique"));
        verify(repository).insertIfAbsent("es", DAY, "Validée par le service linguistique");
    }

    @Test
    void create_blankRemark_isStoredAsNull() {
        when(repository.insertIfAbsent(any(), any(), any())).thenReturn(1);

        assertThat(service.create(new SourceLanguage("pt", DAY, "  ")).remark()).isNull();
        verify(repository).insertIfAbsent("pt", DAY, null);
    }

    @Test
    void create_unknownIsoCode_isRejected() {
        assertThatThrownBy(() -> service.create(new SourceLanguage("xx", DAY, null)))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
        verify(repository, never()).insertIfAbsent(any(), any(), any());
    }

    @Test
    void create_existingCode_isAConflict() {
        when(repository.insertIfAbsent("es", DAY, null)).thenReturn(0);

        assertThatThrownBy(() -> service.create(new SourceLanguage("es", DAY, null)))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
    }

    @Test
    void update_changesDateAndRemark() {
        var entity = entity("es", "ancienne");
        when(repository.findById("es")).thenReturn(Optional.of(entity));
        when(repository.save(entity)).thenReturn(entity);

        var updated = service.update("ES", new SourceLanguageUpdate(DAY.plusDays(1), null));

        assertThat(updated).isEqualTo(new SourceLanguage("es", DAY.plusDays(1), null));
    }

    @Test
    void update_unknownCode_isNotFound() {
        assertThatThrownBy(() -> service.update("es", new SourceLanguageUpdate(DAY, null)))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void delete_removesAnExistingLanguage() {
        when(repository.existsById("es")).thenReturn(true);

        service.delete("ES");

        verify(repository).deleteById("es");
    }

    @Test
    void delete_unknownCode_isNotFound() {
        assertThatThrownBy(() -> service.delete("es"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        verify(repository, never()).deleteById(any());
    }

    private static SourceLanguageEntity entity(String code, String remark) {
        var entity = new SourceLanguageEntity();
        entity.setCode(code);
        entity.setValidatedOn(DAY);
        entity.setRemark(remark);
        return entity;
    }
}
