package ru.gamebot.platform.domain.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.gamebot.platform.domain.model.VpnCashbackClaim;

import java.util.List;
import java.util.Optional;

public interface VpnCashbackClaimRepository extends JpaRepository<VpnCashbackClaim, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from VpnCashbackClaim c where c.id = :id")
    Optional<VpnCashbackClaim> findByIdForUpdate(@Param("id") Long id);

    boolean existsByTelegramIdAndStatus(Long telegramId, String status);

    Optional<VpnCashbackClaim> findFirstByTelegramIdAndStatus(Long telegramId, String status);

    boolean existsByReceiptUniqueIdAndStatusNot(String receiptUniqueId, String status);

    long countByStatus(String status);

    List<VpnCashbackClaim> findTop10ByStatusOrderByCreatedAtAsc(String status);
}
