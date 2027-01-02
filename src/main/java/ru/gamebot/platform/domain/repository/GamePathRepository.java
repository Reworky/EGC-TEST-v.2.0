package ru.gamebot.platform.domain.repository;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import ru.gamebot.platform.domain.model.GamePath;

public interface GamePathRepository extends JpaRepository<GamePath, Long> {

    Optional<GamePath> findByTelegramIdAndOffer(Long telegramId, String offer);

    List<GamePath> findByClosedFalse();

    List<GamePath> findByPendingFileIdIsNotNull();

    boolean existsByProofIdsContaining(String proofId);
}
