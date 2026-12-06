package ru.gamebot.platform.domain.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.gamebot.platform.domain.model.SubgramCompletion;

public interface SubgramCompletionRepository extends JpaRepository<SubgramCompletion, Long> {

    boolean existsByTelegramIdAndResourceId(Long telegramId, String resourceId);
}
