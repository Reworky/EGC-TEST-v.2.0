package ru.gamebot.platform.domain.repository;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import ru.gamebot.platform.domain.model.WithdrawBudgetLog;

public interface WithdrawBudgetLogRepository extends JpaRepository<WithdrawBudgetLog, Long> {

    List<WithdrawBudgetLog> findTop20ByUserIdOrderByIdDesc(Long userId);

    List<WithdrawBudgetLog> findByUserIdOrderByIdAsc(Long userId);
}
