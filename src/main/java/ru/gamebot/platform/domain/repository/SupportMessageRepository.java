package ru.gamebot.platform.domain.repository;

import java.time.LocalDateTime;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;
import ru.gamebot.platform.domain.model.SupportMessage;

public interface SupportMessageRepository extends JpaRepository<SupportMessage, Long> {

    List<SupportMessage> findTop20ByChatIdOrderByIdDesc(Long chatId);

    @Transactional
    long deleteByCreatedAtBefore(LocalDateTime before);
}
