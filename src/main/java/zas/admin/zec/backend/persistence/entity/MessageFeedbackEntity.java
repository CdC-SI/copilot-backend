package zas.admin.zec.backend.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@Entity
@Table(name = "chat_feedback")
public class MessageFeedbackEntity extends AbstractFeedbackEntity {

    @Column(name = "score")
    private Integer score;

    @Enumerated(EnumType.STRING)
    @Column(name = "feedback_type", nullable = false)
    private FeedbackType feedbackType = FeedbackType.ANSWER;

    /** Passage surligné ; {@code null} : feedback sur le message entier. */
    @Column(name = "segment", columnDefinition = "text")
    private String segment;

    @Column(name = "translation_index")
    private Integer translationIndex;

    @Column(name = "segment_offset")
    private Integer segmentOffset;

    @Column(name = "sentence", columnDefinition = "text")
    private String sentence;

    @Enumerated(EnumType.STRING)
    @Column(name = "error_type")
    private TranslationErrorType errorType;

    @Column(name = "correction", columnDefinition = "text")
    private String correction;

    @Column(name = "source_language")
    private String sourceLanguage;

    @Column(name = "target_language")
    private String targetLanguage;

    @Column(name = "model")
    private String model;

    @Column(name = "prompt_name")
    private String promptName;

    @Column(name = "prompt_version")
    private String promptVersion;

    @Override
    public boolean isNegative() {
        return score != null && score < 0;
    }
}
