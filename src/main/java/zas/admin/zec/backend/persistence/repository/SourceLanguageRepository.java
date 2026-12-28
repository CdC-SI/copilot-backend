package zas.admin.zec.backend.persistence.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;
import zas.admin.zec.backend.persistence.entity.SourceLanguageEntity;

import java.time.LocalDate;
import java.util.List;

public interface SourceLanguageRepository extends JpaRepository<SourceLanguageEntity, String> {
    List<SourceLanguageEntity> findAllByOrderByCodeAsc();

    /**
     * Crée la langue si elle est absente (atomique, sans écraser une langue existante).
     *
     * @return 1 si la ligne a été créée par cet appel, 0 si la langue existait déjà
     */
    @Modifying
    @Transactional
    @Query(value = """
            INSERT INTO translation_source_language (code, validated_on, remark)
            VALUES (:code, :validatedOn, :remark)
            ON CONFLICT (code) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(@Param("code") String code, @Param("validatedOn") LocalDate validatedOn,
                       @Param("remark") String remark);
}
