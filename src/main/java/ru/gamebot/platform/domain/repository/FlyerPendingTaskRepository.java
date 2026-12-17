package ru.gamebot.platform.domain.repository;

import java.time.LocalDateTime;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import ru.gamebot.platform.domain.model.FlyerPendingTask;

public interface FlyerPendingTaskRepository extends JpaRepository<FlyerPendingTask, Long> {

    boolean existsBySignature(String signature);

    List<FlyerPendingTask> findTop200ByFirstSeenAtGreaterThanEqualOrderByFirstSeenAtAsc(LocalDateTime since);

    List<FlyerPendingTask> findByFirstSeenAtLessThan(LocalDateTime before);
}
