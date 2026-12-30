package zas.admin.zec.backend.persistence.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import zas.admin.zec.backend.persistence.entity.UserEntity;

import java.util.Optional;

public interface UserRepository extends JpaRepository<UserEntity, String> {
    Optional<UserEntity> findByUsername(String username);
    boolean existsByUuidAndInternalUser(String uuid, boolean internalUser);

    /** Utilisateur verrouillé jusqu'à la fin de la transaction (F25a : sérialise la validation de son adresse). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from UserEntity u where u.username = :username")
    Optional<UserEntity> findByUsernameForUpdate(@Param("username") String username);

    /** Met à jour la seule adresse mail, sans réécrire le reste du compte (statut, rôles). */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update UserEntity u set u.email = :email where u.uuid = :uuid")
    int updateEmail(@Param("uuid") String uuid, @Param("email") String email);
}