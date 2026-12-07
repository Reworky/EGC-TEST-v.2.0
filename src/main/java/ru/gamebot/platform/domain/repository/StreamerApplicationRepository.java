package ru.gamebot.platform.domain.repository;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import ru.gamebot.platform.domain.model.StreamerApplication;

public interface StreamerApplicationRepository extends JpaRepository<StreamerApplication, Long> {

    Optional<StreamerApplication> findFirstByTelegramIdAndStatus(Long telegramId, String status);

    boolean existsBySlugAndStatus(String slug, String status);

    List<StreamerApplication> findAllByStatusOrderByCreatedAtAsc(String status);

    long countByStatus(String status);
}
