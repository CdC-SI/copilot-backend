package zas.admin.zec.backend.actions.authorize;

import java.util.List;

/** Profil ZIA ; {@code features} : fonctions offertes à l'utilisateur courant (ex. {@code DOSSIER}, F9g), vide ailleurs. */
public record UserProfile(String username, String firstName, String lastName, UserStatus status, List<String> roles,
                          boolean internalUser, List<String> features) {

    public UserProfile(String username, String firstName, String lastName, UserStatus status, List<String> roles,
                       boolean internalUser) {
        this(username, firstName, lastName, status, roles, internalUser, List.of());
    }

    public UserProfile withFeatures(List<String> features) {
        return new UserProfile(username, firstName, lastName, status, roles, internalUser, List.copyOf(features));
    }
}
