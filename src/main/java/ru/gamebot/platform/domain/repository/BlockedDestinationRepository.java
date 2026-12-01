package ru.gamebot.platform.domain.repository;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import ru.gamebot.platform.domain.model.BlockedDestination;

public interface BlockedDestinationRepository extends JpaRepository<BlockedDestination, Long> {

    Optional<BlockedDestination> findByDestKey(String destKey);
}
