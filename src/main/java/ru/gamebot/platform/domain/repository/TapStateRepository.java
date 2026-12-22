package ru.gamebot.platform.domain.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.gamebot.platform.domain.model.TapState;

public interface TapStateRepository extends JpaRepository<TapState, Long> {
}
