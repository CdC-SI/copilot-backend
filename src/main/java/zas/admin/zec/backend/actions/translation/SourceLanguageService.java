package zas.admin.zec.backend.actions.translation;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import zas.admin.zec.backend.persistence.entity.SourceLanguageEntity;
import zas.admin.zec.backend.persistence.repository.SourceLanguageRepository;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Langues sources validées pour la traduction (F29) : information des utilisateurs, sans effet sur les outils.
 */
@Service
public class SourceLanguageService {

    private static final Set<String> ISO_CODES = Set.of(Locale.getISOLanguages());

    private final SourceLanguageRepository repository;

    public SourceLanguageService(SourceLanguageRepository repository) {
        this.repository = repository;
    }

    public List<SourceLanguage> getAll() {
        return repository.findAllByOrderByCodeAsc().stream().map(SourceLanguageService::toDto).toList();
    }

    public SourceLanguage create(SourceLanguage language) {
        var code = normalize(language.code());
        if (!ISO_CODES.contains(code)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Code ISO 639-1 inconnu : " + code);
        }
        var created = new SourceLanguage(code, language.validatedOn(), remark(language.remark()));
        if (repository.insertIfAbsent(created.code(), created.validatedOn(), created.remark()) == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Langue déjà présente : " + code);
        }
        return created;
    }

    @Transactional
    public SourceLanguage update(String code, SourceLanguageUpdate update) {
        var entity = repository.findById(normalize(code)).orElseThrow(() -> notFound(code));
        apply(entity, update.validatedOn(), update.remark());
        return toDto(repository.save(entity));
    }

    @Transactional
    public void delete(String code) {
        var normalized = normalize(code);
        if (!repository.existsById(normalized)) {
            throw notFound(code);
        }
        repository.deleteById(normalized);
    }

    private static void apply(SourceLanguageEntity entity, LocalDate validatedOn, String remark) {
        entity.setValidatedOn(validatedOn);
        entity.setRemark(remark(remark));
    }

    private static String remark(String remark) {
        return remark == null || remark.isBlank() ? null : remark.strip();
    }

    private static String normalize(String code) {
        return code.strip().toLowerCase(Locale.ROOT);
    }

    private static ResponseStatusException notFound(String code) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Langue introuvable : " + code);
    }

    private static SourceLanguage toDto(SourceLanguageEntity entity) {
        return new SourceLanguage(entity.getCode(), entity.getValidatedOn(), entity.getRemark());
    }
}
