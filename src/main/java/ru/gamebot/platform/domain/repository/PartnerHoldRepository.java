package ru.gamebot.platform.domain.repository;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.gamebot.platform.domain.model.PartnerHold;

public interface PartnerHoldRepository extends JpaRepository<PartnerHold, Long> {

    Optional<PartnerHold> findByNetworkAndActionId(String network, String actionId);

    List<PartnerHold> findByTelegramIdAndHoldStateOrderByCreatedAtDesc(Long telegramId, String holdState);

    List<PartnerHold> findByHoldStateOrderByCreatedAtAsc(String holdState);

    @Query("select coalesce(sum(h.amountUnits), 0) from PartnerHold h where h.telegramId = :tg and h.holdState = 'HELD'")
    long sumHeld(@Param("tg") Long telegramId);
}
