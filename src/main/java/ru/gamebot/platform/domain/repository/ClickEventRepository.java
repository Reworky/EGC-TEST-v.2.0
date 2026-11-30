package ru.gamebot.platform.domain.repository;

import java.time.LocalDateTime;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import ru.gamebot.platform.domain.model.ClickEvent;

public interface ClickEventRepository extends JpaRepository<ClickEvent, Long> {

    List<ClickEvent> findBySourceCodeAndCreatedAtAfterOrderByCreatedAtAscIdAsc(String sourceCode, LocalDateTime since);

    List<ClickEvent> findByCreatedAtAfterOrderByCreatedAtAscIdAsc(LocalDateTime since);

    List<ClickEvent> findByTelegramIdOrderByCreatedAtAscIdAsc(Long telegramId);
}
