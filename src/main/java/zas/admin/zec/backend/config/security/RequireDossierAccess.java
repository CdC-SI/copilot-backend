package zas.admin.zec.backend.config.security;

import org.springframework.security.access.prepost.PreAuthorize;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Utilisateur ZIA actif ayant accès aux dossiers des assurés ({@link DossierAccess}). */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
@PreAuthorize("@authz.isUser(authentication) and @authz.hasDossierAccess(authentication)")
public @interface RequireDossierAccess {
}
