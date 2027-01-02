package ru.gamebot.platform.domain.repository;

import java.time.LocalDateTime;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.gamebot.platform.domain.enums.RewardRequestStatus;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.model.RewardItem;
import ru.gamebot.platform.domain.model.RewardRequest;

public interface RewardRequestRepository extends JpaRepository<RewardRequest, Long> {

    void deleteAllByUser(AppUser user);

    /** Заявки игрока, оплаченные рублями, по порядку создания: разовый пересчёт состава (ExchangedRubBackfillRunner, 16.12.2026). */
    List<RewardRequest> findByUserAndFromSponsorTrueOrderByCreatedAtAsc(AppUser user);

    @EntityGraph(attributePaths = {"user", "rewardItem"})
    List<RewardRequest> findAllByStatusOrderByCreatedAtAsc(RewardRequestStatus status);

    @EntityGraph(attributePaths = {"user", "rewardItem"})
    List<RewardRequest> findAllByUserOrderByCreatedAtDesc(AppUser user);

    @EntityGraph(attributePaths = {"user", "rewardItem"})
    List<RewardRequest> findAllByUserAndStatusOrderByCreatedAtDesc(AppUser user, RewardRequestStatus status);

    @EntityGraph(attributePaths = {"user", "rewardItem"})
    java.util.Optional<RewardRequest> findWithUserAndRewardItemById(Long id);

    /** Сколько выплат игроку уже выполнено (заявки на вывод со статусом APPROVED) - для проверки игрока перед выплатой. */
    @Query("SELECT COUNT(r) FROM RewardRequest r WHERE r.user = :user AND r.rewardItem.category = 'Вывод' AND r.status = 'APPROVED'")
    long countPaidWithdrawalsByUser(@Param("user") AppUser user);

    /** Сколько наград магазина (не вывод) уже выдано игроку: для карточки заявки модератору. */
    @Query("SELECT COUNT(r) FROM RewardRequest r WHERE r.user = :user AND r.rewardItem.category <> 'Вывод' AND r.status = 'APPROVED'")
    long countIssuedShopRewardsByUser(@Param("user") AppUser user);

    /** Что игрок указывал в прошлых заявках на награды этой группы (email/ID для выдачи), новые первыми: для предложения «выдать на те же данные» (06.11.2026). Передавать PageRequest.of(0, 1). */
    @Query("SELECT r.payoutDetails FROM RewardRequest r WHERE r.user = :user AND r.rewardItem.purchaseGroup = :group AND r.payoutDetails IS NOT NULL AND r.payoutDetails <> '' AND r.status <> 'REJECTED' AND r.status <> 'CANCELLED' ORDER BY r.createdAt DESC")
    List<String> findRecentPayoutDetails(@Param("user") AppUser user, @Param("group") String group, Pageable pageable);

    /** Прошлые заявки игрока с данными выдачи по нескольким группам, ЛЮБОЙ статус, новые первыми: [payoutDetails, status, adminComment] (ссылка обмена CS2). */
    @Query("SELECT r.payoutDetails, r.status, r.adminComment FROM RewardRequest r WHERE r.user = :user AND r.rewardItem.purchaseGroup IN :groups AND r.payoutDetails IS NOT NULL AND r.payoutDetails <> '' ORDER BY r.createdAt DESC")
    List<Object[]> findRecentPayoutRows(@Param("user") AppUser user, @Param("groups") List<String> groups, Pageable pageable);

    /** Сколько EXC игрок вывел за всё время любым способом (рубли, TON, звёзды): заявки на вывод, кроме отклонённых и отменённых. Порог 10 000 EXC для рублей на карту партнёра (05.11.2026). */
    @Query("SELECT COALESCE(SUM(COALESCE(r.paidPriceCoins, r.rewardItem.priceCoins)), 0) FROM RewardRequest r WHERE r.user = :user AND r.rewardItem.category = 'Вывод' AND r.fromSponsor = false AND r.status <> 'REJECTED' AND r.status <> 'CANCELLED'")
    long sumActiveWithdrawalExcByUser(@Param("user") AppUser user);

    /** Живые заявки на вывод ДРУГИХ игроков с реквизитами — для проверки «реквизиты уже используются другим аккаунтом». */
    @Query("SELECT r FROM RewardRequest r JOIN FETCH r.user JOIN FETCH r.rewardItem ri WHERE ri.category = 'Вывод' AND r.payoutDetails IS NOT NULL "
            + "AND r.user.id <> :userId AND r.status IN ('PENDING', 'IN_PROGRESS', 'APPROVED')")
    List<RewardRequest> findActiveWithdrawalsWithDetailsOfOtherUsers(@Param("userId") Long userId);

    /** Блокировка строки заявки на время транзакции (SELECT ... FOR UPDATE): одобрение, отклонение и отмена одной заявки
     *  идут строго по очереди, иначе отмена игроком во время выплаты давала и деньги, и возврат EXC (аудит вывода 2026-10-03). */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT r FROM RewardRequest r WHERE r.id = :id")
    java.util.Optional<RewardRequest> findByIdForUpdate(@Param("id") Long id);

    @Query("SELECT COALESCE(SUM(r.budgetSpentUnits), 0) FROM RewardRequest r WHERE r.user = :user AND r.status <> 'REJECTED' AND r.status <> 'CANCELLED'")
    long sumBudgetSpentByUser(@Param("user") AppUser user);

    long countByStatus(RewardRequestStatus status);

    long countByStatusIn(java.util.Collection<RewardRequestStatus> statuses);

    @Query("SELECT COUNT(r) FROM RewardRequest r WHERE r.status IN :statuses AND r.rewardItem.category <> 'Вывод'")
    long countNonWithdrawalByStatusIn(@Param("statuses") java.util.Collection<RewardRequestStatus> statuses);

    @Query("SELECT DISTINCT r FROM RewardRequest r JOIN FETCH r.user JOIN FETCH r.rewardItem WHERE r.status = :status AND r.rewardItem.category = :category ORDER BY r.createdAt ASC")
    List<RewardRequest> findAllByStatusAndRewardItemCategoryOrderByCreatedAtAsc(@Param("status") RewardRequestStatus status, @Param("category") String category);

    void deleteAllByRewardItem(RewardItem rewardItem);

    /** Игроки, у которых хотя бы один вывод уже выплачен (для приглашения в партнёрский квест в первую очередь). */
    @Query("SELECT DISTINCT r.user.id FROM RewardRequest r WHERE r.rewardItem.category = 'Вывод' AND r.status = 'APPROVED'")
    List<Long> findUserIdsWithPaidWithdrawals();

    /** Выплаты на вывод с указанной даты, вместе с игроком - догонялка «повторим?» (PayoutReturnNudgeService). */
    @Query("SELECT r FROM RewardRequest r JOIN FETCH r.user WHERE r.rewardItem.category = 'Вывод' AND r.status = 'APPROVED' AND r.paidAt >= :since ORDER BY r.paidAt")
    List<RewardRequest> findPaidWithdrawalsSince(@Param("since") LocalDateTime since);

    @Query("SELECT COUNT(r) FROM RewardRequest r WHERE r.user = :user AND r.rewardItem.category = 'Вывод' AND r.status = 'PENDING'")
    long countPendingWithdrawalsByUser(@Param("user") AppUser user);

    @Query("SELECT COUNT(r) FROM RewardRequest r WHERE r.user = :user AND r.rewardItem.category = 'Вывод' AND r.status NOT IN ('CANCELLED', 'REJECTED') AND r.createdAt >= :since")
    long countWithdrawalsByUserSince(@Param("user") AppUser user, @Param("since") LocalDateTime since);

    @Query("SELECT COUNT(r) FROM RewardRequest r WHERE r.user = :user AND r.rewardItem.purchaseGroup = :group AND r.status NOT IN ('CANCELLED', 'REJECTED') AND r.createdAt >= :since")
    long countActiveByUserAndGroupSince(@Param("user") AppUser user, @Param("group") String group, @Param("since") LocalDateTime since);

    @Query("SELECT COUNT(r) FROM RewardRequest r WHERE r.user = :user AND r.rewardItem.purchaseGroup = :group AND r.status NOT IN ('CANCELLED', 'REJECTED')")
    long countActiveByUserAndGroupAllTime(@Param("user") AppUser user, @Param("group") String group);

    @Query("SELECT COUNT(r) FROM RewardRequest r WHERE r.user = :user AND r.rewardItem.purchaseGroup = 'council_egc' AND r.status NOT IN ('CANCELLED', 'REJECTED') AND r.createdAt >= :since")
    long countActiveCouncilSince(@Param("user") AppUser user, @Param("since") LocalDateTime since);

    /** Отклонённые заявки игрока по группе, чей комментарий начинается с метки (кейс CS2: обмен не принят вовремя), начиная с даты: защита аккаунта на маркетплейсе (24.11.2026). */
    @Query("SELECT COUNT(r) FROM RewardRequest r WHERE r.user = :user AND r.rewardItem.purchaseGroup = :group AND r.status = 'REJECTED' AND r.adminComment LIKE :marker AND r.createdAt >= :since")
    long countRejectedWithMarkerSince(@Param("user") AppUser user, @Param("group") String group, @Param("marker") String marker, @Param("since") LocalDateTime since);

    /** Выданные заявки игрока по группе с меткой в комментарии (получатель отменил принятый обмен CS2), начиная с даты. */
    @Query("SELECT COUNT(r) FROM RewardRequest r WHERE r.user = :user AND r.rewardItem.purchaseGroup = :group AND r.status = 'APPROVED' AND r.adminComment LIKE :marker AND r.createdAt >= :since")
    long countApprovedWithMarkerSince(@Param("user") AppUser user, @Param("group") String group, @Param("marker") String marker, @Param("since") LocalDateTime since);

    /** Выданные (APPROVED) заявки игрока по группе с даты, по которым он ещё не оставил отзыв: жёсткий замок на следующий скин (25.11.2026). Новые первыми. */
    @Query("SELECT r FROM RewardRequest r JOIN FETCH r.rewardItem WHERE r.user = :user AND r.rewardItem.purchaseGroup = :group AND r.status = 'APPROVED' AND r.paidAt >= :since AND NOT EXISTS (SELECT b.id FROM BotReview b WHERE b.rewardRequestId = r.id) ORDER BY r.paidAt DESC")
    List<RewardRequest> findIssuedWithoutReview(@Param("user") AppUser user, @Param("group") String group, @Param("since") LocalDateTime since);

    /** id выданных заявок группы, закрытых начиная с даты (наблюдение за отменой обмена продавцом в течение 7 дней). */
    @Query("SELECT r.id FROM RewardRequest r WHERE r.rewardItem.purchaseGroup = :group AND r.status = 'APPROVED' AND r.paidAt >= :since ORDER BY r.paidAt")
    List<Long> findApprovedIdsSince(@Param("group") String group, @Param("since") LocalDateTime since);

    @Query("SELECT COALESCE(MAX(r.displayId), 0) FROM RewardRequest r WHERE r.rewardItem.category = 'Вывод'")
    long findMaxWithdrawalDisplayId();

    /** Заявки на награды магазина (не вывод) ДРУГИХ игроков с теми же данными выдачи (email/ID, без учёта регистра и пробелов по краям), кроме отклонённых и отменённых: поиск мультиаккаунтов по данным выдачи (06.11.2026). */
    @Query("SELECT r FROM RewardRequest r JOIN FETCH r.user JOIN FETCH r.rewardItem WHERE r.rewardItem.category <> 'Вывод' AND r.status <> 'REJECTED' AND r.status <> 'CANCELLED' AND r.payoutDetails IS NOT NULL AND LOWER(TRIM(r.payoutDetails)) = :key AND r.user <> :excludeUser")
    List<RewardRequest> findOtherUsersRewardRequestsWithData(@Param("key") String key, @Param("excludeUser") AppUser excludeUser);

    @Query("SELECT r FROM RewardRequest r JOIN FETCH r.user JOIN FETCH r.rewardItem WHERE r.rewardItem.category = 'Вывод' AND r.status IN ('APPROVED','PENDING','IN_PROGRESS') AND r.payoutDetails LIKE :needle AND r.user <> :excludeUser")
    List<RewardRequest> findApprovedWithdrawalsWithPayoutDetailsContaining(@Param("needle") String needle, @Param("excludeUser") AppUser excludeUser);

    // COALESCE на paidPriceCoins — снимок реально списанной суммы (см. RewardService.actualPaidPrice).
    // rewardItem.priceCoins один на всех, кто когда-либо купил эту позицию каталога (звёзды, игровая
    // валюта) — без снимка сумма "плыла" бы каждый раз, когда меняется Health Ratio.
    @Query("SELECT COALESCE(SUM(COALESCE(r.paidPriceCoins, r.rewardItem.priceCoins)), 0) FROM RewardRequest r WHERE r.rewardItem.category = 'Вывод' AND r.status = 'APPROVED' AND r.fromSponsor = false")
    long sumApprovedWithdrawalExc();

    /** Приближение — фильтр по createdAt заявки, не по моменту одобрения (отдельного поля даты
     *  одобрения у RewardRequest нет). Для отчёта под рекламодателя точность до дня не критична. */
    @Query("SELECT COALESCE(SUM(COALESCE(r.paidPriceCoins, r.rewardItem.priceCoins)), 0) FROM RewardRequest r WHERE r.rewardItem.category = 'Вывод' AND r.status = 'APPROVED' AND r.fromSponsor = false AND r.createdAt >= :since")
    long sumApprovedWithdrawalExcSince(@Param("since") LocalDateTime since);

    @Query("SELECT COUNT(DISTINCT r.user.id) FROM RewardRequest r WHERE r.rewardItem.category = 'Вывод' AND r.status = 'APPROVED'")
    long countDistinctUsersWithApprovedWithdrawals();

    @EntityGraph(attributePaths = {"user", "rewardItem"})
    Page<RewardRequest> findAllByRewardItemCategoryOrderByCreatedAtDesc(String category, Pageable pageable);

    @Query("SELECT COALESCE(MAX(r.displayId), 0) FROM RewardRequest r WHERE r.rewardItem.category <> 'Вывод'")
    long findMaxShopDisplayId();

    @EntityGraph(attributePaths = {"rewardItem"})
    @Query("SELECT r FROM RewardRequest r WHERE r.rewardItem.category = 'Вывод' AND r.status = 'APPROVED'")
    List<RewardRequest> findAllApprovedWithdrawals();

    /** Лёгкая выборка выплаченных выводов для вкладки «Выводы»: игрок, момент (выплата, а у старых заявок без paid_at - создание),
     *  списанные EXC, рубли из заявки, группа позиции (Stars) и реквизиты (TON). */
    @Query("SELECT r.user.id, COALESCE(r.paidAt, r.createdAt), COALESCE(r.paidPriceCoins, r.rewardItem.priceCoins), "
            + "COALESCE(r.fixedRubValue, 0L), r.rewardItem.purchaseGroup, r.payoutDetails, r.fromSponsor "
            + "FROM RewardRequest r WHERE r.rewardItem.category = 'Вывод' AND r.status = 'APPROVED'")
    List<Object[]> findApprovedWithdrawalRows();

    /** Та же приближённая фильтрация по createdAt, что и в sumApprovedWithdrawalExcSince — для
     *  недельного/месячного отчёта по выводам (см. RewardService.withdrawalStatsSince). */
    @EntityGraph(attributePaths = {"rewardItem"})
    @Query("SELECT r FROM RewardRequest r WHERE r.rewardItem.category = 'Вывод' AND r.status = 'APPROVED' AND r.createdAt >= :since")
    List<RewardRequest> findApprovedWithdrawalsSince(@Param("since") LocalDateTime since);

    /** Выплаченные заявки на вывод по дате выплаты [from, to); у старых заявок без paidAt - по дате создания. Для аналитики. */
    @EntityGraph(attributePaths = {"rewardItem"})
    @Query("SELECT r FROM RewardRequest r WHERE r.rewardItem.category = 'Вывод' AND r.status = 'APPROVED' "
            + "AND COALESCE(r.paidAt, r.createdAt) >= :from AND COALESCE(r.paidAt, r.createdAt) < :to")
    List<RewardRequest> findApprovedWithdrawalsPaidBetween(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    /** Последние выплаченные выводы (лента выплат в боте): по моменту выплаты, у старых заявок без paid_at - по созданию. */
    @EntityGraph(attributePaths = {"user", "rewardItem"})
    @Query("SELECT r FROM RewardRequest r WHERE r.rewardItem.category = 'Вывод' AND r.status = 'APPROVED' ORDER BY COALESCE(r.paidAt, r.createdAt) DESC")
    List<RewardRequest> findRecentApprovedWithdrawals(Pageable pageable);

    /** Последние выданные награды магазина (не вывод) для ленты выплат: только закрытые менеджером (paid_at заполнен; мгновенная косметика без выдачи сюда не попадает). */
    @EntityGraph(attributePaths = {"user", "rewardItem"})
    @Query("SELECT r FROM RewardRequest r WHERE (r.rewardItem.category IS NULL OR r.rewardItem.category <> 'Вывод') AND r.status = 'APPROVED' AND r.paidAt IS NOT NULL ORDER BY r.paidAt DESC")
    List<RewardRequest> findRecentIssuedRewards(Pageable pageable);

    /** Выданные награды магазина, закрытые не раньше since (для итогов ленты выплат: за сутки, неделю, всё время). */
    @EntityGraph(attributePaths = {"rewardItem"})
    @Query("SELECT r FROM RewardRequest r WHERE (r.rewardItem.category IS NULL OR r.rewardItem.category <> 'Вывод') AND r.status = 'APPROVED' AND r.paidAt IS NOT NULL AND r.paidAt >= :since")
    List<RewardRequest> findIssuedRewardsSince(@Param("since") LocalDateTime since);

    /** Сколько разных игроков получили выплату (для поста «сводка выплат» в канале). */
    @Query("SELECT COUNT(DISTINCT r.user.id) FROM RewardRequest r WHERE r.rewardItem.category = 'Вывод' AND r.status = 'APPROVED' AND r.createdAt >= :since")
    long countDistinctWithdrawalUsersSince(@Param("since") LocalDateTime since);

    /** Популярное в магазине: число заказов по товарам каталога (без вывода и отменённых) с даты. Строки: [id товара, число заказов], от большего к меньшему. */
    @Query("SELECT r.rewardItem.id, COUNT(r) FROM RewardRequest r WHERE r.rewardItem.category <> 'Вывод' AND r.status IN ('APPROVED','PENDING','IN_PROGRESS') AND r.createdAt >= :since GROUP BY r.rewardItem.id ORDER BY COUNT(r) DESC")
    List<Object[]> countShopOrdersByItemSince(@Param("since") LocalDateTime since);

    // ── Спонсорский баланс (18.11.2026): вывод и траты токенов, оплаченных со спонсорского баланса
    /** Выплаченные заявки вывода со спонсорского баланса в окне [from, to) (по дате создания, как остальная аналитика вывода). */
    @Query("SELECT r FROM RewardRequest r WHERE r.rewardItem.category = 'Вывод' AND r.fromSponsor = true AND r.status = 'APPROVED' AND r.createdAt >= :from AND r.createdAt < :to")
    List<RewardRequest> findApprovedSponsorWithdrawalsBetween(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    /** Рублёвые части смешанных выводов: выплаченные в окне [from, to) и ждущие выплаты (для аналитики рублёвого баланса). */
    @Query("SELECT COALESCE(SUM(r.sponsorPart), 0) FROM RewardRequest r WHERE r.sponsorPart > 0 AND r.status = 'APPROVED' AND r.createdAt >= :from AND r.createdAt < :to")
    long sumApprovedMixedSponsorPartBetween(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    @Query("SELECT COALESCE(SUM(r.sponsorPart), 0) FROM RewardRequest r WHERE r.sponsorPart > 0 AND r.status IN ('PENDING', 'IN_PROGRESS')")
    long sumPendingMixedSponsorPart();

    /** Какая часть выплаченных в окне [from, to) и ждущих выплаты заявок вывода рублями получена обменом EXC (RewardRequest.exchangedPart, 16.12.2026). */
    @Query("SELECT COALESCE(SUM(r.exchangedPart), 0) FROM RewardRequest r WHERE r.rewardItem.category = 'Вывод' AND r.fromSponsor = true AND r.status = 'APPROVED' AND r.createdAt >= :from AND r.createdAt < :to")
    long sumApprovedSponsorExchangedBetween(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    @Query("SELECT COALESCE(SUM(r.exchangedPart), 0) FROM RewardRequest r WHERE r.rewardItem.category = 'Вывод' AND r.fromSponsor = true AND r.status IN ('PENDING', 'IN_PROGRESS')")
    long sumPendingSponsorExchanged();

    /** Заявки вывода со спонсорского баланса, ждущие выплаты. */
    @Query("SELECT r FROM RewardRequest r WHERE r.rewardItem.category = 'Вывод' AND r.fromSponsor = true AND r.status IN ('PENDING', 'IN_PROGRESS')")
    List<RewardRequest> findPendingSponsorWithdrawals();
}
