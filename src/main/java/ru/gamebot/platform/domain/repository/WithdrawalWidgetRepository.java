package ru.gamebot.platform.domain.repository;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import ru.gamebot.platform.domain.model.WithdrawalWidget;

public interface WithdrawalWidgetRepository extends JpaRepository<WithdrawalWidget, Long> {
    Optional<WithdrawalWidget> findByRequestId(Long requestId);
}
