package ru.gamebot.platform.domain.repository;

import java.time.LocalDateTime;
import org.springframework.data.jpa.repository.JpaRepository;
import ru.gamebot.platform.domain.model.FlyerTaskReward;

public interface FlyerTaskRewardRepository extends JpaRepository<FlyerTaskReward, Long> {

    boolean existsBySignature(String signature);

    long countByCreatedAtGreaterThanEqual(LocalDateTime since);
}
