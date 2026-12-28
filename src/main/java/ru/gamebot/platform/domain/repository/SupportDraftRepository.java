package ru.gamebot.platform.domain.repository;

import java.time.LocalDateTime;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import ru.gamebot.platform.domain.model.SupportDraft;

public interface SupportDraftRepository extends JpaRepository<SupportDraft, Long> {

    List<SupportDraft> findByChatIdAndStatusIn(Long chatId, List<String> statuses);

    List<SupportDraft> findByStatusInOrderByIdAsc(List<String> statuses);

    List<SupportDraft> findByCardMessageId(Long cardMessageId);

    long countByCreatedAtAfter(LocalDateTime after);

    long countByStatusAndCreatedAtAfter(String status, LocalDateTime after);
}
