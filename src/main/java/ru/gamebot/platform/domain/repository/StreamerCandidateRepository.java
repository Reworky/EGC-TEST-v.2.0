package ru.gamebot.platform.domain.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import ru.gamebot.platform.domain.model.StreamerCandidate;

public interface StreamerCandidateRepository extends JpaRepository<StreamerCandidate, Long> {

    Optional<StreamerCandidate> findByLogin(String login);

    List<StreamerCandidate> findTop10BySentAtIsNullAndLastSeenAtAfterOrderBySeenCountDescLastSeenAtDesc(LocalDateTime after);

    long countBySentAtIsNullAndLastSeenAtAfter(LocalDateTime after);
}
