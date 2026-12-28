package zas.admin.zec.backend.persistence;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import zas.admin.zec.backend.actions.authorize.UserStatus;
import zas.admin.zec.backend.persistence.entity.UserEntity;
import zas.admin.zec.backend.persistence.repository.UserRepository;
import zas.admin.zec.backend.tools.document.AbstractDocumentLookupIT;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Adresse mail de l'utilisateur (V31, F25a) : lecture verrouillée et mise à jour de la seule adresse. */
class UserRepositoryIT extends AbstractDocumentLookupIT {

    @Autowired
    private UserRepository repository;

    @Test
    void updateEmail_changesOnlyTheAddress_ofTheLockedUser() {
        var user = new UserEntity();
        user.setUuid("u-mail");
        user.setUsername("jmail");
        user.setStatus(UserStatus.ACTIVE);
        user.setRoles(List.of("USER"));
        user.setOrganizations(List.of("ZAS"));
        repository.saveAndFlush(user);

        var locked = repository.findByUsernameForUpdate("jmail").orElseThrow();
        assertThat(repository.updateEmail(locked.getUuid(), "j.mail@zas.admin.ch")).isEqualTo(1);

        assertThat(repository.findById("u-mail")).hasValueSatisfying(saved -> {
            assertThat(saved.getEmail()).isEqualTo("j.mail@zas.admin.ch");
            assertThat(saved.getStatus()).isEqualTo(UserStatus.ACTIVE);
            assertThat(saved.getRoles()).containsExactly("USER");
            assertThat(saved.getOrganizations()).containsExactly("ZAS");
        });
        assertThat(repository.findByUsernameForUpdate("nobody")).isEmpty();
    }
}
