package zas.admin.zec.backend.persistence.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import zas.admin.zec.backend.persistence.entity.SourceLanguageEntity;

import java.util.List;

public interface SourceLanguageRepository extends JpaRepository<SourceLanguageEntity, String> {
    List<SourceLanguageEntity> findAllByOrderByCodeAsc();
}
