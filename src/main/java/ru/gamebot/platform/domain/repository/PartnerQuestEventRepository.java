package ru.gamebot.platform.domain.repository;

import java.time.LocalDateTime;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.gamebot.platform.domain.model.PartnerQuestEvent;

public interface PartnerQuestEventRepository extends JpaRepository<PartnerQuestEvent, Long> {

    @Query("SELECT COUNT(DISTINCT e.telegramId) FROM PartnerQuestEvent e WHERE e.type = :type AND e.createdAt >= :from AND e.createdAt < :to")
    long countUsersByType(@Param("type") String type, @Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    @Query("SELECT COUNT(e) FROM PartnerQuestEvent e WHERE e.type = :type AND e.createdAt >= :from AND e.createdAt < :to")
    long countByTypeBetween(@Param("type") String type, @Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    java.util.List<ru.gamebot.platform.domain.model.PartnerQuestEvent> findAllByTypeAndCreatedAtBetweenOrderByCreatedAtDesc(String type, LocalDateTime from, LocalDateTime to);

    /** Открытия карточек спонсорских квестов за период: [questId, уникальных игроков]. */
    @Query("SELECT e.questId, COUNT(DISTINCT e.telegramId) FROM PartnerQuestEvent e WHERE e.type = 'SPONSOR_VIEWED' AND e.questId IS NOT NULL AND e.createdAt >= :from AND e.createdAt < :to GROUP BY e.questId")
    java.util.List<Object[]> countViewersByQuest(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    /** Кто открывал карточки банковских квестов: по номерам квестов или карточку квеста ОТП (старые события без номера). */
    @Query("SELECT DISTINCT e.telegramId FROM PartnerQuestEvent e WHERE e.type = 'CARD_VIEWED' OR (e.type = 'SPONSOR_VIEWED' AND e.questId IN :questIds)")
    java.util.List<Long> findBankViewers(@Param("questIds") java.util.Collection<Long> questIds);

    /** Время первого нажатия «Начать» игроком не раньше after (взятия квеста); null - не нажимал. */
    @Query("SELECT MIN(e.createdAt) FROM PartnerQuestEvent e WHERE e.telegramId = :telegramId AND e.type = 'START_CLICKED' AND e.createdAt >= :after")
    LocalDateTime findFirstClickAt(@Param("telegramId") Long telegramId, @Param("after") LocalDateTime after);
}
