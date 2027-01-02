package ru.gamebot.platform.domain.repository;

import java.time.LocalDateTime;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.model.ExcTransaction;

public interface ExcTransactionRepository extends JpaRepository<ExcTransaction, Long> {

    List<ExcTransaction> findByUserOrderByCreatedAtDesc(AppUser user, Pageable pageable);

    long countByUser(AppUser user);

    boolean existsByUserAndType(AppUser user, String type);

    java.util.Optional<ExcTransaction> findFirstByUserAndTypeOrderByCreatedAtDesc(AppUser user, String type);

    /** Только рублёвые (спонсорские) операции игрока: история рублей в админ-карточке. */
    List<ExcTransaction> findByUserAndSponsorTrueOrderByCreatedAtDesc(AppUser user, Pageable pageable);

    long countByUserAndSponsorTrue(AppUser user);

    /** Вся рублёвая история игроков, хотя бы раз менявших EXC на рубли, по порядку операций: разовый пересчёт «обменянных» рублей (ExchangedRubBackfillRunner, 16.12.2026). */
    @Query("SELECT t FROM ExcTransaction t WHERE t.sponsor = true AND t.user IN "
            + "(SELECT c.user FROM ExcTransaction c WHERE c.sponsor = true AND c.type = 'CONVERT') ORDER BY t.user.id ASC, t.id ASC")
    List<ExcTransaction> findSponsorHistoryOfConverters();

    boolean existsByUserAndDescription(AppUser user, String description);

    /** Получал ли игрок начисление этого типа с таким окончанием описания (разовые награды, например за размер отряда). */
    boolean existsByUserAndTypeAndDescriptionEndingWith(AppUser user, String type, String suffix);

    /** Сколько раз с указанного момента встретилась запись с точно таким описанием (лимит джекпотов рекламного колеса в сутки). */
    long countByDescriptionAndCreatedAtGreaterThanEqual(String description, LocalDateTime since);

    @Query("SELECT COALESCE(SUM(t.amount), 0) FROM ExcTransaction t WHERE t.amount > 0 AND t.sponsor = false AND t.type NOT IN ('TAP', 'TAP_DAILY') AND t.createdAt >= :since")
    long sumEarnedSince(@Param("since") LocalDateTime since);

    /** Сумма операций одного типа с момента since (суточный потолок «Сундука заданий» считается по типу DAILY_TASKS). */
    @Query("SELECT COALESCE(SUM(t.amount), 0) FROM ExcTransaction t WHERE t.type = :type AND t.createdAt >= :since")
    long sumAmountByTypeSince(@Param("type") String type, @Param("since") LocalDateTime since);

    @Query("SELECT COUNT(t) FROM ExcTransaction t WHERE t.type = :type AND t.createdAt >= :since")
    long countByTypeSince(@Param("type") String type, @Param("since") LocalDateTime since);

    /** Рейтинг рефереров по реферальному доходу за окно — [userId, sumAmount], для еженедельного топа. */
    @Query("SELECT t.user.id, SUM(t.amount) FROM ExcTransaction t "
            + "WHERE t.type IN ('REFERRAL', 'REFERRAL_FIRST_QUEST_BONUS') AND t.amount > 0 AND t.createdAt >= :from AND t.createdAt < :to "
            + "GROUP BY t.user.id ORDER BY SUM(t.amount) DESC")
    List<Object[]> findReferralEarningsRankingBetween(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    /** Игровые начисления незаблокированных игроков с момента since: [userId, сумма, дата]. Дни и суммы по игрокам считает ClubEarningsService. */
    @Query("SELECT t.user.id, t.amount, t.createdAt FROM ExcTransaction t WHERE t.amount > 0 AND t.sponsor = false AND t.createdAt >= :since "
            + "AND t.type NOT IN ('SHOP_REFUND', 'TRANSFER', 'WITHDRAWAL', 'WELCOME_BONUS', 'TAP', 'TAP_DAILY') AND t.user.blocked = false")
    List<Object[]> findGameEarningRows(@Param("since") LocalDateTime since);

    // ── Экономика рефералки (2026-09-09): тип REFERRAL смешивает два разных начисления рефереру —
    // разовый бонус "+300 EXC за приглашение" (description "Реферальный бонус за приглашение: ...")
    // и еженедельный ручеёк "10% с квеста реферала" (description "N% с квеста реферала ..."). Для
    // сравнения кандидата на разовый бонус с РЕАЛЬНЫМ ручейком нужен только второй — иначе метрика
    // завышена почти вдвое за счёт инстант-бонуса, который в любом случае остаётся неизменным.
    @Query("SELECT COALESCE(SUM(t.amount), 0) FROM ExcTransaction t "
            + "WHERE t.type = 'REFERRAL' AND t.description LIKE '%с квеста реферала%'")
    long sumReferralTrickleOnly();

    @Query("SELECT COALESCE(SUM(t.amount), 0) FROM ExcTransaction t "
            + "WHERE t.type = 'REFERRAL' AND t.description LIKE '%с квеста реферала%' AND t.createdAt >= :since")
    long sumReferralTrickleSince(@Param("since") LocalDateTime since);

    @Query("SELECT COUNT(DISTINCT t.user.id) FROM ExcTransaction t "
            + "WHERE t.type = 'REFERRAL' AND t.description LIKE '%с квеста реферала%'")
    long countReferrersWithTrickleEarnings();

    /** Операции EXC за период для выгрузки в CSV: [дата, telegramId, тип, сумма]. */
    @Query("SELECT t.createdAt, t.user.telegramId, t.type, t.amount FROM ExcTransaction t "
            + "WHERE t.createdAt >= :from AND t.createdAt < :to ORDER BY t.createdAt ASC")
    List<Object[]> findRowsBetween(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    /** Рублёвые начисления игрока за квесты (история квестов на сайте: сколько из награды пришло рублями). */
    @Query("SELECT t FROM ExcTransaction t WHERE t.user = :user AND t.sponsor = true AND t.type = 'QUEST' AND t.amount > 0")
    List<ExcTransaction> findSponsorQuestCredits(@Param("user") AppUser user);

    /** Заработано рублями с момента since (единицы 100 = 1 ₽): без возвратов и переноса админом из EXC. */
    @Query("SELECT COALESCE(SUM(t.amount), 0) FROM ExcTransaction t WHERE t.user = :user AND t.sponsor = true AND t.amount > 0 "
            + "AND t.createdAt >= :since AND t.type NOT IN ('SHOP_REFUND', 'TRANSFER', 'WITHDRAWAL', 'CONVERT') "
            + "AND (t.description IS NULL OR t.description NOT LIKE 'Админ: перенос%')")
    long sumSponsorEarnedByUserSince(@Param("user") AppUser user, @Param("since") LocalDateTime since);

    /** Сколько EXC игрок обменял на рубли за всё время (положительное число). */
    @Query("SELECT COALESCE(-SUM(t.amount), 0) FROM ExcTransaction t WHERE t.user = :user AND t.type = 'CONVERT' AND t.sponsor = false")
    long sumConvertedExc(@Param("user") AppUser user);

    long countByUserAndTypeAndSponsorFalseAndCreatedAtAfter(AppUser user, String type, LocalDateTime since);

    /** Заработано игроком с момента since (профиль на сайте): только положительные начисления, без возвратов за покупки, переводов и возвратов вывода. */
    @Query("SELECT COALESCE(SUM(t.amount), 0) FROM ExcTransaction t WHERE t.user = :user AND t.sponsor = false AND t.amount > 0 "
            + "AND t.createdAt >= :since AND t.type NOT IN ('SHOP_REFUND', 'TRANSFER', 'WITHDRAWAL', 'CONVERT')")
    long sumEarnedByUserSince(@Param("user") AppUser user, @Param("since") LocalDateTime since);

    /** Сумма отрицательных операций EXC внутри платформы с момента since (магазин, предметы, взносы и т.п.; результат ≤ 0): выводы,
     *  списания админом и конфискации не считаются. Для «потрачено» берите модуль. */
    @Query("SELECT COALESCE(SUM(t.amount), 0) FROM ExcTransaction t WHERE t.amount < 0 AND t.sponsor = false AND t.createdAt >= :since "
            + "AND t.type NOT IN ('WITHDRAWAL', 'DEBIT', 'CONFISCATE', 'CONVERT')")
    long sumNegativeSince(@Param("since") LocalDateTime since);

    /** Начислено на спонсорские балансы в окне [from, to) (положительные операции, токены). */
    @Query("SELECT COALESCE(SUM(t.amount), 0) FROM ExcTransaction t WHERE t.sponsor = true AND t.amount > 0 AND t.type <> 'CONVERT' AND t.createdAt >= :from AND t.createdAt < :to")
    long sumSponsorEarnedBetween(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    /** Потрачено токенов спонсорского баланса в магазине наград в окне [from, to) (результат ≤ 0). */
    @Query("SELECT COALESCE(SUM(t.amount), 0) FROM ExcTransaction t WHERE t.sponsor = true AND t.type = 'SHOP_BUY' AND t.createdAt >= :from AND t.createdAt < :to")
    long sumSponsorShopSpentBetween(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);
}
