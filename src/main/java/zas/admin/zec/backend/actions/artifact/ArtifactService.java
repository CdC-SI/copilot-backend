package zas.admin.zec.backend.actions.artifact;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import zas.admin.zec.backend.persistence.repository.ArtifactRepository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Artefacts d'une conversation (F4a) : création et modification par les outils de l'agent, lecture et édition par
 * l'utilisateur. Une seule version courante : chaque modification remplace la précédente.
 */
@Service
public class ArtifactService {

    /** Taille maximale du contenu (caractères). */
    static final int MAX_CONTENT_LENGTH = 200_000;
    static final int MAX_TITLE_LENGTH = 255;

    private final ArtifactRepository repository;

    public ArtifactService(ArtifactRepository repository) {
        this.repository = repository;
    }

    /** Remplacement ciblé : {@code find} doit apparaître exactement une fois dans le contenu. */
    public record Edit(String find, String replace) {}

    /** Artefacts de la conversation, sans contenu, du plus ancien au plus récent. */
    public List<Artifact> list(String userId, String conversationId) {
        return repository.findByConversation(userId, conversationId);
    }

    public Artifact get(String userId, String conversationId, UUID id) {
        return repository.find(userId, conversationId, id, false).orElseThrow(ArtifactException::notFound);
    }

    public Artifact create(String userId, String conversationId, String type, String title, String content) {
        var now = Instant.now();
        var artifact = new Artifact(UUID.randomUUID(), userId, conversationId, type, title(title),
                content(type, content), now, now);
        repository.insert(artifact);
        return artifact;
    }

    /** Remplace le titre (s'il est fourni) et le contenu (s'il est fourni). */
    @Transactional
    public Artifact update(String userId, String conversationId, UUID id, String title, String content) {
        var current = repository.find(userId, conversationId, id, true).orElseThrow(ArtifactException::notFound);
        return save(current, title, content == null ? current.content() : content(current.type(), content));
    }

    /**
     * Remplace des diapositives d'une présentation, désignées par leur numéro (à partir de 1) ; le titre est remplacé
     * s'il est fourni.
     *
     * @throws ArtifactException pas une présentation, numéro inexistant ou diapositive invalide
     */
    @Transactional
    public Artifact replaceSlides(String userId, String conversationId, UUID id, Map<Integer, Presentation.Slide> slides,
                                  String title) {
        var current = repository.find(userId, conversationId, id, true).orElseThrow(ArtifactException::notFound);
        if (!Artifact.PRESENTATION.equals(current.type())) {
            throw ArtifactException.invalid("Cet artefact n'est pas une présentation.");
        }
        var updated = new ArrayList<>(Presentation.parse(current.content()).slides());
        slides.forEach((number, slide) -> {
            if (number == null || number < 1 || number > updated.size()) {
                throw ArtifactException.invalid("Diapositive n°%s inexistante (1 à %d).".formatted(number,
                        updated.size()));
            }
            updated.set(number - 1, slide);
        });
        return save(current, title, content(current.type(), new Presentation(updated).toJson()));
    }

    /**
     * Applique les remplacements dans l'ordre, tous ou aucun ; le titre est remplacé s'il est fourni.
     *
     * @throws ArtifactException un texte à remplacer absent ou présent plusieurs fois (avec le numéro du remplacement)
     */
    @Transactional
    public Artifact edit(String userId, String conversationId, UUID id, List<Edit> edits, String title) {
        var current = repository.find(userId, conversationId, id, true).orElseThrow(ArtifactException::notFound);
        if (!Artifact.DOCUMENT.equals(current.type())) {
            throw ArtifactException.invalid("Les remplacements ciblés ne s'appliquent qu'aux documents.");
        }
        var content = current.content();
        for (int i = 0; i < edits.size(); i++) {
            content = apply(content, edits.get(i), i + 1);
        }
        return save(current, title, content(current.type(), content));
    }

    public void deleteByConversation(String userId, String conversationId) {
        repository.deleteByConversation(userId, conversationId);
    }

    private Artifact save(Artifact current, String title, String content) {
        var updated = new Artifact(current.id(), current.userId(), current.conversationId(), current.type(),
                title == null ? current.title() : title(title), content, current.createdAt(), Instant.now());
        repository.update(updated);
        return updated;
    }

    private static String apply(String content, Edit edit, int number) {
        var find = edit.find();
        if (find == null || find.isEmpty()) {
            throw ArtifactException.invalid("Remplacement n°%d : texte à remplacer vide.".formatted(number));
        }
        int first = content.indexOf(find);
        if (first < 0) {
            throw ArtifactException.invalid(("Remplacement n°%d : texte à remplacer introuvable dans le document "
                    + "(il doit être recopié exactement, espaces et ponctuation compris).").formatted(number));
        }
        if (content.indexOf(find, first + 1) >= 0) {
            throw ArtifactException.invalid(("Remplacement n°%d : texte à remplacer présent plusieurs fois ; "
                    + "ajoutez du contexte pour qu'il soit unique.").formatted(number));
        }
        var replace = edit.replace() == null ? "" : edit.replace();
        return content.substring(0, first) + replace + content.substring(first + find.length());
    }

    private static String title(String title) {
        var stripped = title == null ? "" : title.strip();
        if (stripped.isEmpty()) {
            throw ArtifactException.invalid("Titre vide.");
        }
        if (stripped.length() > MAX_TITLE_LENGTH) {
            throw ArtifactException.invalid("Titre trop long (%d caractères au plus).".formatted(MAX_TITLE_LENGTH));
        }
        return stripped;
    }

    /** Contenu validé ; celui d'une présentation est le plan JSON normalisé. */
    private static String content(String type, String content) {
        if (content == null || content.isBlank()) {
            throw ArtifactException.invalid("Contenu vide.");
        }
        if (Artifact.PRESENTATION.equals(type)) {
            content = Presentation.parse(content).toJson();
        }
        if (content.length() > MAX_CONTENT_LENGTH) {
            throw ArtifactException.invalid(
                    "Contenu trop long (%d caractères au plus).".formatted(MAX_CONTENT_LENGTH));
        }
        return content;
    }
}
