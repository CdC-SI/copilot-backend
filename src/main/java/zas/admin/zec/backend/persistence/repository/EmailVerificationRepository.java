package zas.admin.zec.backend.persistence.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import zas.admin.zec.backend.persistence.entity.EmailVerificationEntity;

import java.time.Instant;
import java.util.Optional;

public interface EmailVerificationRepository extends JpaRepository<EmailVerificationEntity, String> {

    /**
     * Demande verrouillée en écriture, pour la modifier : sérialise {@code requestCode} et {@code verify} avec la purge
     * ({@link #deleteFinished}), qui attend le verrou puis réévalue sa condition sur la ligne à jour.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select v from EmailVerificationEntity v where v.userUuid = :userUuid")
    Optional<EmailVerificationEntity> findByUserUuidForUpdate(@Param("userUuid") String userUuid);

    /** Supprime les demandes envoyées avant {@code sentBefore} dont le code est consommé ou expiré à {@code now}. */
    @Modifying
    @Query("delete from EmailVerificationEntity v where v.sentAt <= :sentBefore and (v.codeHash is null or v.expiresAt <= :now)")
    int deleteFinished(@Param("sentBefore") Instant sentBefore, @Param("now") Instant now);
}