package ru.gamebot.platform.domain.repository;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.gamebot.platform.domain.model.StreamerPartner;

public interface StreamerPartnerRepository extends JpaRepository<StreamerPartner, Long> {

    Optional<StreamerPartner> findByTelegramId(Long telegramId);

    Optional<StreamerPartner> findBySlug(String slug);

    List<StreamerPartner> findAllByOrderByCreatedAtDesc();

    @Modifying
    @Query("update StreamerPartner p set p.clicks = p.clicks + 1 where p.id = :id")
    int incrementClicks(@Param("id") Long id);

    @Modifying
    @Query("update StreamerPartner p set p.earnedRub = p.earnedRub + :rub, p.paidActive = p.paidActive + 1 where p.id = :id")
    int addPaidActive(@Param("id") Long id, @Param("rub") long rub);
}
