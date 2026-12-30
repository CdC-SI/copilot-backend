package zas.admin.zec.backend.actions.translation;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import zas.admin.zec.backend.config.security.RequireAdmin;
import zas.admin.zec.backend.config.security.RequireUser;

import java.util.List;

/**
 * Langues sources validées pour la traduction (F29) : lecture par tous (aide), gestion par les administrateurs.
 */
@RestController
@RequestMapping("/api/translation/source-languages")
public class SourceLanguageController {

    private final SourceLanguageService service;

    public SourceLanguageController(SourceLanguageService service) {
        this.service = service;
    }

    @RequireUser
    @GetMapping
    public List<SourceLanguage> getAll() {
        return service.getAll();
    }

    @RequireAdmin
    @PostMapping
    public ResponseEntity<SourceLanguage> create(@RequestBody @Valid SourceLanguage language) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.create(language));
    }

    @RequireAdmin
    @PutMapping("/{code}")
    public SourceLanguage update(@PathVariable String code, @RequestBody @Valid SourceLanguageUpdate update) {
        return service.update(code, update);
    }

    @RequireAdmin
    @DeleteMapping("/{code}")
    public ResponseEntity<Void> delete(@PathVariable String code) {
        service.delete(code);
        return ResponseEntity.noContent().build();
    }
}
