package zas.admin.zec.backend.tools;

import zas.admin.zec.backend.persistence.entity.AttachmentEntity;

import java.util.List;
import java.util.stream.Collectors;

/**
 * Pièce jointe visée par un tool : la seule de la conversation si aucun nom n'est donné, sinon celle dont le nom contient
 * {@code filename} (insensible à la casse). À défaut, {@code message} explique au LLM comment préciser sa demande.
 */
record AttachmentSelection(AttachmentEntity attachment, String message) {

    static AttachmentSelection select(List<AttachmentEntity> attachments, String filename, String toolName) {
        if (attachments.isEmpty()) {
            return failure("Aucune pièce jointe n'est attachée à cette conversation.");
        }
        if (filename == null || filename.isBlank()) {
            if (attachments.size() == 1) {
                return new AttachmentSelection(attachments.getFirst(), null);
            }
            return failure("Plusieurs fichiers sont attachés à cette conversation : " + names(attachments)
                    + ". Utilisez list_conversation_attachments pour identifier le bon fichier, "
                    + "puis appelez à nouveau " + toolName + " avec le nom exact.");
        }
        var normalized = filename.strip().toLowerCase();
        var matches = attachments.stream()
                .filter(a -> a.getFilename() != null && a.getFilename().toLowerCase().contains(normalized))
                .toList();
        if (matches.size() == 1) {
            return new AttachmentSelection(matches.getFirst(), null);
        }
        if (matches.size() > 1) {
            return failure("Plusieurs fichiers correspondent à « %s » : %s. Précisez le nom exact et appelez à nouveau ce tool."
                    .formatted(filename, names(matches)));
        }
        return failure("Aucun fichier nommé « %s » n'est attaché à cette conversation.".formatted(filename));
    }

    private static AttachmentSelection failure(String message) {
        return new AttachmentSelection(null, message);
    }

    private static String names(List<AttachmentEntity> attachments) {
        return attachments.stream().map(AttachmentEntity::getFilename).collect(Collectors.joining(", "));
    }
}
