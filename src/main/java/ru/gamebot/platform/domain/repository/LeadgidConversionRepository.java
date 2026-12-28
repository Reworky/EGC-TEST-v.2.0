package ru.gamebot.platform.domain.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.gamebot.platform.domain.model.LeadgidConversion;

public interface LeadgidConversionRepository extends JpaRepository<LeadgidConversion, Long> {

    /** Тот же статус той же конверсии уже приходил (LeadGid может повторять постбек). */
    boolean existsByExternalIdAndStatusNorm(String externalId, String statusNorm);

    /** Банк уже сообщил о заявке по этому взятию квеста. */
    boolean existsBySubmissionId(Long submissionId);

    /** Конверсии с заявкой из бота и заданным статусом - для напоминаний о действии по карте. */
    java.util.List<LeadgidConversion> findByStatusNormAndSubmissionIdIsNotNull(String statusNorm);

    boolean existsBySubmissionIdAndStatusNorm(Long submissionId, String statusNorm);
}
