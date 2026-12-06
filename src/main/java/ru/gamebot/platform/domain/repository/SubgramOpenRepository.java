package ru.gamebot.platform.domain.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.gamebot.platform.domain.model.SubgramOpen;

public interface SubgramOpenRepository extends JpaRepository<SubgramOpen, Long> {
}
