package ru.gamebot.platform.domain.repository;

import java.time.LocalDateTime;
import org.springframework.data.jpa.repository.JpaRepository;
import ru.gamebot.platform.domain.model.FlyerTaskReward;

public interface FlyerTaskRewardRepository extends JpaRepository<FlyerTaskReward, Long> {

    boolean existsBySignature(String signature);

    java.util.List<FlyerTaskReward> findByNotifiedAtIsNull();

    java.util.List<FlyerTaskReward> findBySignatureIn(java.util.Collection<String> signatures);

    long countByCreatedAtGreaterThanEqual(LocalDateTime since);

    /** Сколько Flyer заплатил нам за оплаченные игрокам задания с указанной даты, ₽. */
    @org.springframework.data.jpa.repository.Query("select coalesce(sum(r.priceRub), 0) from FlyerTaskReward r where r.createdAt >= :since")
    double sumPriceRubSince(@org.springframework.data.repository.query.Param("since") LocalDateTime since);

    /** Сколько выплачено игрокам за те же задания, единицы рублёвого баланса (100 = 1 ₽). */
    @org.springframework.data.jpa.repository.Query("select coalesce(sum(r.rewardUnits), 0) from FlyerTaskReward r where r.createdAt >= :since")
    long sumRewardUnitsSince(@org.springframework.data.repository.query.Param("since") LocalDateTime since);
}
