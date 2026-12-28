package zas.admin.zec.backend.persistence.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import zas.admin.zec.backend.persistence.entity.MailLogEntity;

public interface MailLogRepository extends JpaRepository<MailLogEntity, Long> {
}
