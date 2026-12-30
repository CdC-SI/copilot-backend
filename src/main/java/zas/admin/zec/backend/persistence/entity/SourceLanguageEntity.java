package zas.admin.zec.backend.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDate;

@Getter
@Setter
@Entity
@Table(name = "translation_source_language")
public class SourceLanguageEntity {

    @Id
    @Column(name = "code")
    private String code;

    @Column(name = "validated_on", nullable = false)
    private LocalDate validatedOn;

    @Column(name = "remark")
    private String remark;
}
