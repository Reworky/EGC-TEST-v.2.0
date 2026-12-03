package ru.gamebot.platform.domain.repository;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;
import ru.gamebot.platform.domain.model.BotTopic;

public interface BotTopicRepository extends JpaRepository<BotTopic, Long> {

    List<BotTopic> findByTelegramId(Long telegramId);

    @Transactional
    long deleteByTelegramId(Long telegramId);
}
