package ru.gamebot.platform.domain.repository;

import java.time.LocalDateTime;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import ru.gamebot.platform.domain.model.FlyerVisit;

public interface FlyerVisitRepository extends JpaRepository<FlyerVisit, Long> {

    List<FlyerVisit> findTop200ByOpenedAtGreaterThanEqualOrderByOpenedAtDesc(LocalDateTime since);

    List<FlyerVisit> findByOpenedAtGreaterThanEqual(LocalDateTime since);
}
