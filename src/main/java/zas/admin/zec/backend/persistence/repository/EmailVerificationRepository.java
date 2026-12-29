package zas.admin.zec.backend.persistence.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import zas.admin.zec.backend.persistence.entity.EmailVerificationEntity;

import java.time.Instant;

public interface EmailVerificationRepository extends JpaRepository<EmailVerificationEntity, String> {

    /** Supprime les demandes envoyées avant {@code sentBefore} dont le code est consommé ou expiré à {@code now}. */
    @Modifying
    @Query("delete from EmailVerificationEntity v where v.sentAt <= :sentBefore and (v.codeHash is null or v.expiresAt <= :now)")
    int deleteFinished(@Param("sentBefore") Instant sentBefore, @Param("now") Instant now);
}