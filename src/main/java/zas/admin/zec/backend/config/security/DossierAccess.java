package zas.admin.zec.backend.config.security;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;

/**
 * Accès aux dossiers des assurés (F9g) : le jeton Blue porte au moins un rôle de l'application Gaime, comme l'exige la
 * façade Gaime ({@code hasApplicationAccess}). La façade peut encore refuser un dossier selon ses domaines (403).
 */
public final class DossierAccess {

    /** Fonction du profil utilisateur ({@code features}) annonçant l'accès aux dossiers. */
    public static final String FEATURE = "DOSSIER";
    /** Clé du contexte Reactor du flux de réponse : accès aux dossiers de l'utilisateur ({@link Boolean}). */
    public static final Class<DossierAccess> CONTEXT_KEY = DossierAccess.class;

    private static final String GAIME_ROLE = ",ou=ZAS_840_Gaime,ou=ZAS_800_Applications";

    private DossierAccess() {
    }

    public static boolean granted(Authentication authentication) {
        return authentication != null && authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .anyMatch(authority -> authority != null && authority.contains(GAIME_ROLE));
    }
}
