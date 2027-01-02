package ru.gamebot.platform.domain.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.gamebot.platform.domain.enums.SubmissionStatus;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.model.Quest;
import ru.gamebot.platform.domain.model.QuestSubmission;

public interface QuestSubmissionRepository extends JpaRepository<QuestSubmission, Long> {

    /** Последнее действие по квестам у каждого из игроков: [id игрока, MAX(updatedAt)] (автокик афк из отряда, SquadInactivityService). */
    @Query("SELECT s.user.id, MAX(s.updatedAt) FROM QuestSubmission s WHERE s.user.id IN :userIds GROUP BY s.user.id")
    List<Object[]> findLastActivityByUserIds(@Param("userIds") java.util.Collection<Long> userIds);

    /** Заявки на банковские квесты: [telegramId игрока, статус]. */
    @Query("SELECT s.user.telegramId, s.status FROM QuestSubmission s WHERE s.quest.id IN :questIds")
    List<Object[]> findUserStatusesByQuestIds(@Param("questIds") java.util.Collection<Long> questIds);

    /** Взятые за окно и ещё не закрытые заявки (напоминания о спонсорских квестах). */
    @EntityGraph(attributePaths = {"user", "quest"})
    List<QuestSubmission> findAllByStatusAndCreatedAtBetween(SubmissionStatus status, LocalDateTime from, LocalDateTime to);

    @EntityGraph(attributePaths = {"user", "quest"})
    List<QuestSubmission> findAllByStatusOrderByCreatedAtAsc(SubmissionStatus status);

    @EntityGraph(attributePaths = {"user", "quest"})
    List<QuestSubmission> findAllByUserOrderByCreatedAtDesc(AppUser user);

    /** Кто брал квесты этой игры с указанной даты (для рассылки о новых квестах по игре, PlatformPushService). */
    @Query("SELECT DISTINCT s.user.id FROM QuestSubmission s WHERE s.quest.gameName = :game AND s.createdAt >= :since")
    List<Long> findUserIdsWithSubmissionInGameSince(@Param("game") String game, @Param("since") LocalDateTime since);

    @EntityGraph(attributePaths = {"user", "quest"})
    Optional<QuestSubmission> findTopByUserAndQuestOrderByCreatedAtDesc(AppUser user, Quest quest);

    /** Все заявки игрока по списку квестов, новые первыми: последняя заявка по каждому квесту одним запросом (спонсорские квесты, 03.12.2026). */
    java.util.List<QuestSubmission> findByUserAndQuestInOrderByCreatedAtDesc(AppUser user, java.util.Collection<Quest> quests);

    @EntityGraph(attributePaths = {"user", "quest"})
    List<QuestSubmission> findAllByQuestAndStatusOrderByUpdatedAtAsc(Quest quest, SubmissionStatus status);

    @EntityGraph(attributePaths = {"user", "quest"})
    Optional<QuestSubmission> findWithUserAndQuestById(Long id);

    Optional<QuestSubmission> findFirstByUserAndStatusOrderByUpdatedAtAsc(AppUser user, SubmissionStatus status);

    long countByStatus(SubmissionStatus status);

    /** Удержанные награды, срок которых пришёл (порциями, чтобы после простоя бота не было залпа проверок и сообщений). */
    @EntityGraph(attributePaths = {"user", "quest"})
    List<QuestSubmission> findTop100ByHeldStatusAndHeldReleaseAtBeforeOrderByHeldReleaseAtAsc(String heldStatus, LocalDateTime before);

    @Query("SELECT COUNT(s) FROM QuestSubmission s WHERE s.quest = :quest AND s.status = 'APPROVED' AND s.channelLeftAt IS NOT NULL")
    long countLeftChannelByQuest(@Param("quest") Quest quest);

    @Query("SELECT COUNT(s) FROM QuestSubmission s WHERE s.quest = :quest AND s.heldStatus = :heldStatus")
    long countByQuestAndHeldStatus(@Param("quest") Quest quest, @Param("heldStatus") String heldStatus);

    /** UGC: сколько заявок на проверке или одобренных уже содержат этот ключ ролика (код Reels/TikTok id/YouTube id) в ссылке - защита от повторной сдачи того же ролика. */
    @Query("SELECT COUNT(s) FROM QuestSubmission s WHERE LOWER(s.quest.gameName) = 'ugc' AND (s.status = 'PENDING' OR s.status = 'APPROVED') AND s.externalLink IS NOT NULL AND LOWER(s.externalLink) LIKE LOWER(CONCAT('%', :key, '%'))")
    long countUgcWithLinkKey(@Param("key") String key);

    /** UGC: сколько роликов уже оплачено (одобрено с начисленной наградой) - строка «Уже выплачено за UGC» на экране раздела. */
    @Query("SELECT COUNT(s) FROM QuestSubmission s WHERE LOWER(s.quest.gameName) = 'ugc' AND s.status = 'APPROVED' AND s.awardedCoins IS NOT NULL AND s.awardedCoins > 0")
    long countPaidUgc();

    @Query("SELECT COALESCE(SUM(s.awardedCoins), 0) FROM QuestSubmission s WHERE LOWER(s.quest.gameName) = 'ugc' AND s.status = 'APPROVED' AND s.awardedCoins IS NOT NULL AND s.awardedCoins > 0")
    long sumPaidUgcCoins();

    /** Пилот UGC в EXCASH (UgcPilotService): удержанные и уже зачисленные суммы, число заявок, лимит игрока за сутки. */
    @Query("SELECT COALESCE(SUM(s.heldCoins), 0) FROM QuestSubmission s WHERE s.heldStatus = :status")
    long sumHeldCoinsByStatus(@Param("status") String status);

    long countByHeldStatus(String heldStatus);

    long countByUserAndHeldStatus(AppUser user, String heldStatus);

    java.util.Optional<QuestSubmission> findFirstByUserAndHeldStatusOrderByIdAsc(AppUser user, String heldStatus);

    /** Выбор по UGC-ролику делается один раз и только владельцем заявки. */
    @org.springframework.data.jpa.repository.Modifying
    @Query("UPDATE QuestSubmission s SET s.heldStatus = :to WHERE s.id = :id AND s.user.id = :userId AND s.heldStatus = 'UGC_CHOICE'")
    int claimUgcChoice(@Param("id") Long id, @Param("userId") Long userId, @Param("to") String to);

    @Query("SELECT COALESCE(SUM(s.heldCoins), 0) FROM QuestSubmission s WHERE s.user = :user AND s.heldStatus IN ('UGC_HOLD', 'UGC_CHOICE', 'UGC_RELEASED', 'UGC_LIMIT') AND s.heldReleaseAt >= :since")
    long sumUgcPilotHeldByUserSince(@Param("user") AppUser user, @Param("since") LocalDateTime since);

    @Query("SELECT COUNT(DISTINCT s.user.id) FROM QuestSubmission s WHERE s.heldStatus IN ('UGC_HOLD', 'UGC_CHOICE', 'UGC_RELEASED', 'UGC_LIMIT')")
    long countUgcPilotPlayers();

    /** Вкладка аналитики UGC (UgcAnalyticsService): заявки UGC-квестов, взятые или одобренные в окне, и дата первого взятого автором одобренного UGC-квеста. */
    @Query("SELECT s FROM QuestSubmission s JOIN FETCH s.quest q JOIN FETCH s.user u WHERE LOWER(q.gameName) = 'ugc' AND s.createdAt >= :from AND s.createdAt < :to")
    List<QuestSubmission> findUgcCreatedBetween(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    @Query("SELECT s FROM QuestSubmission s JOIN FETCH s.quest q JOIN FETCH s.user u WHERE LOWER(q.gameName) = 'ugc' AND s.status = 'APPROVED' AND s.updatedAt >= :from AND s.updatedAt < :to")
    List<QuestSubmission> findUgcApprovedBetween(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    @Query("SELECT MIN(s.createdAt) FROM QuestSubmission s WHERE s.user = :user AND LOWER(s.quest.gameName) = 'ugc' AND s.status = 'APPROVED'")
    Optional<LocalDateTime> findFirstUgcApprovedTakenAt(@Param("user") AppUser user);

    long countByQuest(Quest quest);

    @Query("SELECT COUNT(s) FROM QuestSubmission s WHERE s.quest = :quest AND s.status = 'APPROVED'")
    long countApprovedByQuest(@Param("quest") Quest quest);

    /** Места, занятые заявками на карту (21.12.2026, владелец): разные игроки со взятой, поданной или подтверждённой заявкой, без отказов банка. */
    @Query("SELECT COUNT(DISTINCT s.user.id) FROM QuestSubmission s WHERE s.quest = :quest AND s.status IN ('DRAFT','PENDING','NEEDS_INFO','APPROVED') AND s.bankDeclinedAt IS NULL")
    long countTakenByQuest(@Param("quest") Quest quest);

    /** Сколько EXC начислено по одобренным заявкам квестов сезонного события (затраты события для потолка questBudgetExc). */
    @Query("SELECT COALESCE(SUM(s.awardedCoins), 0) FROM QuestSubmission s WHERE s.quest.eventCode = :eventCode AND s.status = 'APPROVED'")
    long sumAwardedCoinsByEventCode(@Param("eventCode") String eventCode);

    @Query("SELECT COUNT(s) FROM QuestSubmission s WHERE s.quest = :quest AND s.status = 'APPROVED' AND s.updatedAt >= :from AND s.updatedAt < :to")
    long countApprovedByQuestBetween(@Param("quest") Quest quest,
                                     @Param("from") LocalDateTime from,
                                     @Param("to") LocalDateTime to);

    @Query("SELECT COUNT(s) FROM QuestSubmission s WHERE s.user = :user AND s.quest = :quest AND s.status = 'APPROVED' AND s.updatedAt >= :since")
    long countApprovedByUserAndQuestSince(@Param("user") AppUser user, @Param("quest") Quest quest, @Param("since") LocalDateTime since);

    void deleteAllByUser(AppUser user);

    void deleteAllByQuest(Quest quest);

    @Query("SELECT COUNT(s) FROM QuestSubmission s WHERE s.user = :user AND s.quest.gameName = :gameName AND (:category IS NULL AND s.quest.category IS NULL OR s.quest.category = :category) AND s.status = 'APPROVED' AND s.updatedAt >= :since")
    long countApprovedByUserAndGameAndCategorySince(@Param("user") AppUser user, @Param("gameName") String gameName, @Param("category") String category, @Param("since") LocalDateTime since);

    @Query("SELECT MAX(s.updatedAt) FROM QuestSubmission s WHERE s.user = :user AND s.quest.gameName = :gameName AND s.status = 'APPROVED'")
    Optional<LocalDateTime> findLastApprovedDateByUserAndGame(@Param("user") AppUser user, @Param("gameName") String gameName);

    @Query("SELECT MAX(s.updatedAt) FROM QuestSubmission s WHERE s.user = :user AND s.quest.gameName = :gameName AND (:category IS NULL AND s.quest.category IS NULL OR s.quest.category = :category) AND s.status = 'APPROVED'")
    Optional<LocalDateTime> findLastApprovedDateByUserAndGameAndCategory(@Param("user") AppUser user, @Param("gameName") String gameName, @Param("category") String category);

    @Query("SELECT MAX(s.updatedAt) FROM QuestSubmission s WHERE s.user = :user AND s.quest = :quest AND s.status = 'APPROVED'")
    Optional<LocalDateTime> findLastApprovedDateByUserAndQuest(@Param("user") AppUser user, @Param("quest") Quest quest);

    /** Уникальные игроки, у кого одобрен хотя бы один квест с такого-то момента — для метрики
     *  "% выполнивших квест за неделю" (см. UserService.getEngagementReport). */
    @Query("SELECT COUNT(DISTINCT s.user) FROM QuestSubmission s WHERE s.status = 'APPROVED' AND s.updatedAt >= :since")
    long countDistinctUsersWithApprovedSince(@Param("since") LocalDateTime since);

    /** То же самое, с фильтром по источнику трафика и минимальному возрасту аккаунта — см.
     *  AppUserRepository.countDistinctActiveSince для семантики sourceFilter/maxCreatedAt. */
    @Query("SELECT COUNT(DISTINCT s.user) FROM QuestSubmission s WHERE s.status = 'APPROVED' AND s.updatedAt >= :since "
            + "AND (:sourceFilter IS NULL OR (:sourceFilter = 'ORGANIC' AND s.user.trafficSourceCode IS NULL) OR s.user.trafficSourceCode = :sourceFilter) "
            + "AND (:maxCreatedAt IS NULL OR s.user.createdAt <= :maxCreatedAt)")
    long countDistinctUsersWithApprovedSince(@Param("since") LocalDateTime since, @Param("sourceFilter") String sourceFilter, @Param("maxCreatedAt") LocalDateTime maxCreatedAt);

    /** То же самое, сегментировано по членству в отряде - ТЗ EGC_TZ_otryady (2026-10-01), Этап 1.
     *  См. AppUserRepository.countDistinctActiveSinceBySquad про смысл inSquad. */
    @Query("SELECT COUNT(DISTINCT s.user) FROM QuestSubmission s WHERE s.status = 'APPROVED' AND s.updatedAt >= :since "
            + "AND ((:inSquad = true AND s.user.squadId IS NOT NULL) OR (:inSquad = false AND s.user.squadId IS NULL))")
    long countDistinctUsersWithApprovedSinceBySquad(@Param("since") LocalDateTime since, @Param("inSquad") boolean inSquad);

    /** Telegram ID игрока + дата одобрения для каждого одобренного квеста — сырьё для расчёта
     *  ретеншена "вернулся ли за вторым квестом в течение недели после первого" в Java, а не в JPQL
     *  (оконные функции по группам неудобно/невозможно выразить переносимо между H2 и Postgres). */
    @Query("SELECT s.user.telegramId, s.updatedAt FROM QuestSubmission s WHERE s.status = 'APPROVED'")
    List<Object[]> findApprovedUserIdAndDateForRetention();

    /** То же самое, с фильтром по источнику трафика и минимальному возрасту аккаунта — см.
     *  AppUserRepository.countDistinctActiveSince для семантики sourceFilter/maxCreatedAt. */
    @Query("SELECT s.user.telegramId, s.updatedAt FROM QuestSubmission s WHERE s.status = 'APPROVED' "
            + "AND (:sourceFilter IS NULL OR (:sourceFilter = 'ORGANIC' AND s.user.trafficSourceCode IS NULL) OR s.user.trafficSourceCode = :sourceFilter) "
            + "AND (:maxCreatedAt IS NULL OR s.user.createdAt <= :maxCreatedAt)")
    List<Object[]> findApprovedUserIdAndDateForRetention(@Param("sourceFilter") String sourceFilter, @Param("maxCreatedAt") LocalDateTime maxCreatedAt);

    /** То же самое, сегментировано по членству в отряде - ТЗ EGC_TZ_otryady (2026-10-01), Этап 1. */
    @Query("SELECT s.user.telegramId, s.updatedAt FROM QuestSubmission s WHERE s.status = 'APPROVED' "
            + "AND ((:inSquad = true AND s.user.squadId IS NOT NULL) OR (:inSquad = false AND s.user.squadId IS NULL))")
    List<Object[]> findApprovedUserIdAndDateForRetentionBySquad(@Param("inSquad") boolean inSquad);

    @Query("SELECT COUNT(s) FROM QuestSubmission s WHERE s.user = :user AND s.status IN ('APPROVED', 'REJECTED', 'NEEDS_INFO')")
    long countReviewedByUser(@Param("user") AppUser user);

    @Query("SELECT COUNT(s) FROM QuestSubmission s WHERE s.user = :user AND s.status = 'APPROVED'")
    long countApprovedByUser(@Param("user") AppUser user);

    /** Одобренные спонсорские квесты игрока (sponsored или внешнее автоподтверждение). */
    @Query("SELECT COUNT(s) FROM QuestSubmission s WHERE s.user = :user AND s.status = 'APPROVED' AND (s.quest.sponsored = true OR s.quest.externalAutoApprove = true)")
    long countApprovedSponsoredByUser(@Param("user") AppUser user);

    @Query("SELECT s.createdAt FROM QuestSubmission s WHERE s.user = :user AND s.status = 'PENDING' ORDER BY s.createdAt DESC")
    List<LocalDateTime> findRecentPendingSubmissionTimes(@Param("user") AppUser user);

    @Query("SELECT COUNT(s) FROM QuestSubmission s WHERE s.status = 'APPROVED'")
    long countAllApproved();

    @Query("SELECT COUNT(s) FROM QuestSubmission s WHERE s.status = 'APPROVED' AND s.updatedAt >= :since")
    long countApprovedSince(@Param("since") LocalDateTime since);

    @Query("SELECT CASE WHEN COUNT(s) > 0 THEN true ELSE false END FROM QuestSubmission s " +
           "WHERE s.user = :user AND s.status = 'APPROVED' AND s.updatedAt >= :since")
    boolean existsApprovedByUserSince(@Param("user") AppUser user, @Param("since") LocalDateTime since);

    @Query("SELECT COUNT(s) FROM QuestSubmission s WHERE s.status IN ('APPROVED', 'REJECTED')")
    long countModerated();

    @Query("SELECT COALESCE(SUM(COALESCE(s.awardedCoins, s.quest.rewardCoins)), 0) FROM QuestSubmission s WHERE s.status = 'APPROVED'")
    long sumAllIssuedCoins();

    @Query("SELECT COALESCE(SUM(COALESCE(s.awardedCoins, s.quest.rewardCoins)), 0) FROM QuestSubmission s WHERE s.user = :user AND s.status = 'APPROVED'")
    long sumIssuedCoinsByUser(@Param("user") AppUser user);

    /** EXC за одобренные не-партнёрские (игровые) квесты с момента since: счётчик потолка стартового буста новичка. */
    @Query("SELECT COALESCE(SUM(COALESCE(s.awardedCoins, s.quest.rewardCoins)), 0) FROM QuestSubmission s WHERE s.user = :user AND s.status = 'APPROVED' AND s.quest.sponsored = false AND s.quest.externalOfferId IS NULL AND s.updatedAt >= :since")
    long sumApprovedGameCoinsSince(@Param("user") AppUser user, @Param("since") java.time.LocalDateTime since);

    @Query("SELECT s.quest.gameName FROM QuestSubmission s WHERE s.status = 'APPROVED' GROUP BY s.quest.gameName ORDER BY COUNT(s) DESC")
    List<String> findTopGameNames();

    @Query("SELECT COALESCE(MAX(s.displayId), 0) FROM QuestSubmission s")
    long findMaxDisplayId();

    @Query("SELECT COALESCE(MAX(s.completionDisplayId), 0) FROM QuestSubmission s")
    long findMaxCompletionDisplayId();

    @Query("SELECT COUNT(s) FROM QuestSubmission s WHERE s.user = :user AND s.status = 'APPROVED' AND s.updatedAt >= :since AND s.updatedAt < :until")
    long countApprovedByUserBetween(@Param("user") AppUser user, @Param("since") LocalDateTime since, @Param("until") LocalDateTime until);

    @Query("SELECT s.quest.id, s.quest.title, s.quest.gameName, s.quest.category, COUNT(s) as cnt FROM QuestSubmission s WHERE s.status = 'APPROVED' GROUP BY s.quest.id, s.quest.title, s.quest.gameName, s.quest.category ORDER BY cnt DESC")
    List<Object[]> findTopQuestsByCompletions();

    @Query("SELECT s.quest.id, s.quest.title, s.quest.gameName, s.quest.rewardCoins, COUNT(s) as cnt FROM QuestSubmission s WHERE s.status = 'APPROVED' AND s.updatedAt >= :since GROUP BY s.quest.id, s.quest.title, s.quest.gameName, s.quest.rewardCoins ORDER BY cnt DESC")
    List<Object[]> findTopQuestsByCompletionsSince(@Param("since") java.time.LocalDateTime since);

    /** Антифрод-аудит: аккаунты с 2+ одобренными заявками по квесту, помеченному oneTimePerAccount —
     *  это те, кто фармил такой квест ДО фикса (проверка текущего состояния аккаунта вместо действия). */
    @Query("SELECT s.user.id, s.user.nickname, s.user.telegramId, s.quest.title, s.quest.gameName, s.quest.rewardCoins, COUNT(s) as cnt " +
           "FROM QuestSubmission s WHERE s.quest.oneTimePerAccount = true AND s.status = 'APPROVED' " +
           "GROUP BY s.user.id, s.user.nickname, s.user.telegramId, s.quest.title, s.quest.gameName, s.quest.rewardCoins " +
           "HAVING COUNT(s) > 1 ORDER BY cnt DESC")
    List<Object[]> findOneTimeQuestRepeatOffenders();

    @EntityGraph(attributePaths = {"user", "quest"})
    @Query("SELECT s FROM QuestSubmission s WHERE s.user = :user AND s.status = 'APPROVED' ORDER BY s.updatedAt DESC")
    List<QuestSubmission> findAllApprovedByUserOrderByUpdatedAtDesc(@Param("user") AppUser user);

    /** Последние засчитанные игровые квесты (не партнёрские) для бегущей строки на сайте, свежие первыми. */
    @EntityGraph(attributePaths = {"user", "quest"})
    @Query("SELECT s FROM QuestSubmission s WHERE s.status = 'APPROVED' AND s.updatedAt >= :since "
            + "AND s.quest.sponsored = false AND s.quest.externalAutoApprove = false ORDER BY s.updatedAt DESC")
    List<QuestSubmission> findRecentApprovedGameQuests(@Param("since") java.time.LocalDateTime since, org.springframework.data.domain.Pageable page);

    /** Первая заявка каждого игрока (по времени создания): пары [id игрока, квест] для разрезов когортной аналитики (RetentionService). */
    @Query("SELECT s.user.id, q FROM QuestSubmission s JOIN s.quest q WHERE s.createdAt IS NOT NULL "
            + "AND s.createdAt = (SELECT MIN(s2.createdAt) FROM QuestSubmission s2 WHERE s2.user = s.user)")
    List<Object[]> findFirstSubmissionPerUser();

    @Query("SELECT s FROM QuestSubmission s WHERE s.quest = :quest AND s.status IN ('DRAFT','PENDING','REJECTED','NEEDS_INFO')")
    List<QuestSubmission> findActiveByQuest(@Param("quest") Quest quest);

    @Query("SELECT COUNT(s) FROM QuestSubmission s WHERE s.status IN ('DRAFT','PENDING','NEEDS_INFO') AND (s.expiresAt IS NULL OR s.expiresAt > CURRENT_TIMESTAMP)")
    long countActiveInProgress();

    /** Решённые (одобрены/отклонены) заявки за период - для цифр страницы доказательств (ProofStatsService). */
    @Query("SELECT s FROM QuestSubmission s JOIN FETCH s.quest q JOIN FETCH s.user u WHERE s.status IN ('APPROVED','REJECTED') AND s.updatedAt >= :since")
    List<QuestSubmission> findDecidedSince(@Param("since") java.time.LocalDateTime since);

    /** Кандидаты на автозакрытие брошенных (AbandonedQuestService): «взят»/«нужна информация», срок не истёк, заявка и её последнее изменение старше
     *  before, игрок не заходил с activeBefore (или дата захода не записана). «На проверке» сюда не попадает намеренно. */
    @Query("SELECT s FROM QuestSubmission s JOIN FETCH s.user u JOIN FETCH s.quest q WHERE s.status IN ('DRAFT','NEEDS_INFO') "
            + "AND (s.expiresAt IS NULL OR s.expiresAt > CURRENT_TIMESTAMP) AND s.createdAt < :before "
            + "AND (s.updatedAt IS NULL OR s.updatedAt < :before) AND (u.lastActivityDate IS NULL OR u.lastActivityDate < :activeBefore) "
            + "ORDER BY s.createdAt ASC")
    List<QuestSubmission> findAbandonedCandidates(@Param("before") java.time.LocalDateTime before,
                                                  @Param("activeBefore") java.time.LocalDate activeBefore);

    /** То же, но только квесты игроков, которые заходили в бота не раньше since (отсекает «брошенные» квесты). */
    @Query("SELECT COUNT(s) FROM QuestSubmission s WHERE s.status IN ('DRAFT','PENDING','NEEDS_INFO') AND (s.expiresAt IS NULL OR s.expiresAt > CURRENT_TIMESTAMP) "
            + "AND s.user.lastActivityDate >= :since")
    long countActiveInProgressByUsersActiveSince(@Param("since") java.time.LocalDate since);

    @Query("SELECT CASE WHEN COUNT(s) > 0 THEN true ELSE false END FROM QuestSubmission s " +
           "WHERE s.user.id <> :userId AND s.photoUniqueIds IS NOT NULL " +
           "AND s.photoUniqueIds <> '' AND s.photoUniqueIds LIKE CONCAT('%', :uid, '%')")
    boolean existsByPhotoUniqueIdFromOtherUser(@Param("uid") String uid, @Param("userId") Long userId);

    /** Тот же скриншот, повторно поданный ТЕМ ЖЕ игроком в другой заявке (фарм одного отчёта) —
     *  existsByPhotoUniqueIdFromOtherUser этот случай намеренно не ловит, он только про чужие заявки. */
    @Query("SELECT CASE WHEN COUNT(s) > 0 THEN true ELSE false END FROM QuestSubmission s " +
           "WHERE s.user.id = :userId AND s.id <> :submissionId AND s.photoUniqueIds IS NOT NULL " +
           "AND s.photoUniqueIds <> '' AND s.photoUniqueIds LIKE CONCAT('%', :uid, '%')")
    boolean existsByPhotoUniqueIdFromSameUser(@Param("uid") String uid, @Param("userId") Long userId, @Param("submissionId") Long submissionId);

    /** Сумма EXC (rewardCoins) по одобренным заявкам пользователя за период — для дайджеста. */
    @Query("SELECT COALESCE(SUM(COALESCE(s.awardedCoins, s.quest.rewardCoins)), 0) FROM QuestSubmission s WHERE s.user = :user AND s.status = 'APPROVED' AND s.updatedAt >= :from AND s.updatedAt < :to")
    long sumApprovedCoinsByUserBetween(@Param("user") AppUser user, @Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    /** Рейтинг пользователей по XP за прошлую неделю: [userId, xpSum], по убыванию — для дайджеста. */
    @Query("SELECT s.user.id, SUM(s.quest.rewardXp) FROM QuestSubmission s WHERE s.status = 'APPROVED' AND s.updatedAt >= :from AND s.updatedAt < :to GROUP BY s.user.id ORDER BY SUM(s.quest.rewardXp) DESC")
    List<Object[]> findUserXpRankingBetween(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    /** Заявки по спонсорским квестам с ручной проверкой (без автопроверки подписки), ждущие модерации с момента before - для напоминания модераторам. */
    @Query("SELECT s FROM QuestSubmission s WHERE s.status = 'PENDING' AND s.quest.sponsored = true AND s.quest.channelCheckChatId IS NULL AND s.updatedAt < :before")
    List<QuestSubmission> findPendingSponsoredManualBefore(@Param("before") LocalDateTime before);

    /** Все активные заявки (DRAFT/PENDING) у которых истёк дедлайн — для автоотмены. */
    @EntityGraph(attributePaths = {"user", "quest"})
    @Query("SELECT s FROM QuestSubmission s WHERE s.status = 'DRAFT' AND s.expiresAt IS NOT NULL AND s.expiresAt < CURRENT_TIMESTAMP")
    List<QuestSubmission> findExpiredActive();

    /** Активные заявки, дедлайн которых наступит в интервале (now, upperBound], предупреждение ещё не отправлено. */
    @EntityGraph(attributePaths = {"user", "quest"})
    @Query("SELECT s FROM QuestSubmission s WHERE s.status = 'DRAFT' AND s.expiresAt IS NOT NULL AND s.expiresAt > CURRENT_TIMESTAMP AND s.expiresAt <= :upperBound AND s.deadlineWarningSent = false")
    List<QuestSubmission> findExpiringBefore(@Param("upperBound") LocalDateTime upperBound);

    // 24ч кулдаун — единый для всех неспонсорских квестов (см. QuestService.cooldownHours, старая
    // отдельная 336ч-ветка для category="Сложные" убрана 2026-09-17 — категории нигде не видны
    // игроку, было молчаливое зависание кулдауна там, где игрок не мог понять причину). Раньше
    // здесь ещё был отдельный findUsersWhoseHardQuestCooldownExpiredBetween-запрос на 336ч для «Сложные» —
    // убран вместе с этой веткой, иначе игрок стал бы фактически доступен для повтора через 24ч
    // (по актуальному cooldownHours), но уведомление об этом пришло бы только через 14 дней.
    @Query("SELECT s.user.telegramId, s.quest.gameName, s.quest.title " +
           "FROM QuestSubmission s " +
           "WHERE s.status = 'APPROVED' AND s.quest.sponsored = false " +
           "GROUP BY s.user.telegramId, s.quest.id, s.quest.gameName, s.quest.title " +
           "HAVING MAX(s.updatedAt) BETWEEN :from AND :to")
    List<Object[]> findUsersWhoseNormalQuestCooldownExpiredBetween(
            @Param("from") java.time.LocalDateTime from,
            @Param("to") java.time.LocalDateTime to);

    /** Повторное напоминание (2026-09-20, запрошено пользователем) — игрок получил первое "кулдаун
     *  снят" уведомление, но так и не взял квест заново. Берём последнюю (MAX updatedAt) одобренную
     *  заявку на пару (пользователь, квест) через коррелированный подзапрос — если бы игрок уже взял
     *  квест снова, появилась бы более новая APPROVED-заявка и она стала бы MAX, эта строка перестала
     *  бы сюда попадать (то же свойство, что уже использует findUsersWhoseNormalQuestCooldownExpiredBetween
     *  выше, просто нужны сами сущности, а не только имена — чтобы проставить cooldownReminderSentAt). */
    @EntityGraph(attributePaths = {"user", "quest"})
    @Query("SELECT s FROM QuestSubmission s WHERE s.status = 'APPROVED' AND s.quest.sponsored = false " +
           "AND s.cooldownReminderSentAt IS NULL AND s.updatedAt <= :cutoff " +
           "AND s.updatedAt = (SELECT MAX(s2.updatedAt) FROM QuestSubmission s2 " +
           "WHERE s2.user = s.user AND s2.quest = s.quest AND s2.status = 'APPROVED')")
    List<QuestSubmission> findApprovedNeedingCooldownReminder(@Param("cutoff") java.time.LocalDateTime cutoff);

    /** Для отчёта "Активность автоквестов" — сколько разных игроков получили одобрение по игре с указанной даты. */
    @Query("SELECT COUNT(DISTINCT s.user.id) FROM QuestSubmission s " +
           "WHERE s.quest.gameName = :gameName AND s.status = 'APPROVED' AND s.updatedAt >= :since")
    long countDistinctApprovedUsersByGameSince(@Param("gameName") String gameName, @Param("since") LocalDateTime since);

    /** Для отчёта "Активность автоквестов" — сколько всего одобрений по игре с указанной даты. */
    @Query("SELECT COUNT(s) FROM QuestSubmission s " +
           "WHERE s.quest.gameName = :gameName AND s.status = 'APPROVED' AND s.updatedAt >= :since")
    long countApprovedByGameSince(@Param("gameName") String gameName, @Param("since") LocalDateTime since);

    /** Сколько заявок игрока по партнёрской миссии игры gameName уже с начисленным бонусом (bonusPaidAt): больше нуля - бейдж, финал и защита от повторной выплаты. */
    @Query("SELECT COUNT(s) FROM QuestSubmission s WHERE s.user.id = :userId AND s.quest.gameName = :gameName AND s.bonusPaidAt IS NOT NULL")
    long countBonusPaid(@Param("userId") Long userId, @Param("gameName") String gameName);

    /** Сколько РАЗНЫХ квестов от партнёров игрок выполнил (спонсорские и офферы партнёрских сетей; без подписок на каналы): условие открытия вывода EXC (17.12.2026). */
    @Query("SELECT COUNT(DISTINCT s.quest.id) FROM QuestSubmission s WHERE s.user.id = :userId AND s.status = 'APPROVED' "
            + "AND s.quest.channelCheckChatId IS NULL AND (s.quest.sponsored = true OR s.quest.externalOfferId IS NOT NULL)")
    long countApprovedPartnerQuests(@Param("userId") Long userId);

    /** Одобренные заявки игрока по партнёрской миссии игры gameName, новые первыми (для отметки «бонус выплачен»). */
    @EntityGraph(attributePaths = {"user", "quest"})
    @Query("SELECT s FROM QuestSubmission s WHERE s.user.id = :userId AND s.quest.gameName = :gameName AND s.status = 'APPROVED' ORDER BY s.updatedAt DESC")
    List<QuestSubmission> findApprovedByUserAndGame(@Param("userId") Long userId, @Param("gameName") String gameName);

    /** Заявки игрока по партнёрской миссии игры gameName кроме отменённых, новые первыми (запасной путь отметки «бонус выплачен», когда одобренной заявки нет). */
    @EntityGraph(attributePaths = {"user", "quest"})
    @Query("SELECT s FROM QuestSubmission s WHERE s.user.id = :userId AND s.quest.gameName = :gameName AND s.status <> 'CANCELLED' ORDER BY s.createdAt DESC")
    List<QuestSubmission> findNotCancelledByUserAndGame(@Param("userId") Long userId, @Param("gameName") String gameName);

    /** id игроков (AppUser.id) с одобренной заявкой по партнёрской миссии игры gameName, по которой банк уже выплатил бонус: для метки «🤝» в рейтинге, отрядах и ленте выплат. */
    @Query("SELECT DISTINCT s.user.id FROM QuestSubmission s WHERE s.quest.gameName = :gameName AND s.status = 'APPROVED' AND s.bonusPaidAt IS NOT NULL")
    List<Long> findApprovedUserIdsByGame(@Param("gameName") String gameName);

    /** Открытые заявки партнёрской миссии игры gameName (черновики и одобренные), взятые не раньше after: для напоминаний OtpMissionReminderService. */
    @EntityGraph(attributePaths = {"user", "quest"})
    @Query("SELECT s FROM QuestSubmission s WHERE s.quest.gameName = :gameName AND s.status IN ('DRAFT', 'APPROVED') AND s.createdAt >= :after")
    List<QuestSubmission> findPartnerMissionOpen(@Param("gameName") String gameName, @Param("after") LocalDateTime after);

    /** Все заявки, взятые начиная с since (для сводки по спонсорским квестам за сутки). */
    @EntityGraph(attributePaths = {"user", "quest"})
    @Query("SELECT s FROM QuestSubmission s WHERE s.createdAt >= :since ORDER BY s.createdAt")
    List<QuestSubmission> findTakenSince(@Param("since") LocalDateTime since);

    /** Заявки на Brawl-квесты «сыграй/выиграй N боёв» (N от 2), взятые между after и before, по которым прогресс всё ещё 0 и напоминание «не играл» не отправлялось. */
    @EntityGraph(attributePaths = {"user", "quest"})
    @Query("SELECT s FROM QuestSubmission s WHERE s.status = 'DRAFT' AND s.noPlayNudgeSentAt IS NULL AND s.brawlProgressCount = 0 " +
           "AND s.createdAt <= :before AND s.createdAt >= :after AND (s.expiresAt IS NULL OR s.expiresAt > CURRENT_TIMESTAMP) " +
           "AND s.quest.brawlVerifyType = 'BATTLES' AND s.quest.brawlTargetCount >= 2 AND s.user.brawlStarsTag IS NOT NULL")
    List<QuestSubmission> findBrawlBattlesNotStarted(@Param("before") LocalDateTime before, @Param("after") LocalDateTime after);

    /** То же для Dota 2: после взятия не обработан ни один матч (курсор пуст). */
    @EntityGraph(attributePaths = {"user", "quest"})
    @Query("SELECT s FROM QuestSubmission s WHERE s.status = 'DRAFT' AND s.noPlayNudgeSentAt IS NULL " +
           "AND s.createdAt <= :before AND s.createdAt >= :after AND (s.expiresAt IS NULL OR s.expiresAt > CURRENT_TIMESTAMP) " +
           "AND s.quest.dotaVerifyType IS NOT NULL AND s.dotaLastProcessedMatchId IS NULL AND s.user.dotaAccountId IS NOT NULL")
    List<QuestSubmission> findDotaNotStarted(@Param("before") LocalDateTime before, @Param("after") LocalDateTime after);

    /** То же для CS2: статистика читается (база снята), прогресса нет. Для квестов «за один матч» сыгранный матч
     *  помечает заявку в Cs2QuestVerificationService, поэтому сыгравшим напоминание не уходит. */
    @EntityGraph(attributePaths = {"user", "quest"})
    @Query("SELECT s FROM QuestSubmission s WHERE s.status = 'DRAFT' AND s.noPlayNudgeSentAt IS NULL " +
           "AND s.createdAt <= :before AND s.createdAt >= :after AND (s.expiresAt IS NULL OR s.expiresAt > CURRENT_TIMESTAMP) " +
           "AND s.quest.cs2VerifyType IS NOT NULL AND s.cs2BaselineValue IS NOT NULL AND s.cs2ProgressCount = 0 AND s.user.cs2SteamId64 IS NOT NULL")
    List<QuestSubmission> findCs2NotStarted(@Param("before") LocalDateTime before, @Param("after") LocalDateTime after);

    /** То же для PUBG: после взятия не было матчей (курсор пуст или стоит на времени взятия). */
    @EntityGraph(attributePaths = {"user", "quest"})
    @Query("SELECT s FROM QuestSubmission s WHERE s.status = 'DRAFT' AND s.noPlayNudgeSentAt IS NULL " +
           "AND s.createdAt <= :before AND s.createdAt >= :after AND (s.expiresAt IS NULL OR s.expiresAt > CURRENT_TIMESTAMP) " +
           "AND s.quest.pubgVerifyType IS NOT NULL AND s.pubgProgressCount = 0 AND s.user.pubgAccountId IS NOT NULL " +
           "AND (s.pubgLastProcessedMatchTime IS NULL OR s.pubgLastProcessedMatchTime <= s.createdAt)")
    List<QuestSubmission> findPubgNotStarted(@Param("before") LocalDateTime before, @Param("after") LocalDateTime after);

    /** То же для Clash Royale: только «игровые» типы (бои, победы, три короны, кубки) - донат/кланвойны/прокачка от самой игры не зависят. */
    @EntityGraph(attributePaths = {"user", "quest"})
    @Query("SELECT s FROM QuestSubmission s WHERE s.status = 'DRAFT' AND s.noPlayNudgeSentAt IS NULL AND s.clashRoyaleProgressCount = 0 " +
           "AND s.createdAt <= :before AND s.createdAt >= :after AND (s.expiresAt IS NULL OR s.expiresAt > CURRENT_TIMESTAMP) " +
           "AND s.quest.clashRoyaleVerifyType IN ('BATTLE_COUNT', 'WINS', 'THREE_CROWN_WINS', 'TROPHIES') " +
           "AND s.quest.clashRoyaleTargetCount >= 2 AND s.user.clashRoyaleTag IS NOT NULL")
    List<QuestSubmission> findClashRoyaleNotStarted(@Param("before") LocalDateTime before, @Param("after") LocalDateTime after);

    /** То же для Clash of Clans: атаки, трофеи, кубки Строительной базы, сбор ресурсов. Защита/донат/войны/прокачка/ачивки не нужны - от «не зашёл поиграть» не зависят. */
    @EntityGraph(attributePaths = {"user", "quest"})
    @Query("SELECT s FROM QuestSubmission s WHERE s.status = 'DRAFT' AND s.noPlayNudgeSentAt IS NULL AND s.clashProgressCount = 0 " +
           "AND s.createdAt <= :before AND s.createdAt >= :after AND (s.expiresAt IS NULL OR s.expiresAt > CURRENT_TIMESTAMP) " +
           "AND s.quest.clashVerifyType IN ('ATTACK_WINS', 'TROPHIES', 'BUILDER_TROPHIES', 'RESOURCES') " +
           "AND s.quest.clashTargetCount >= 2 AND s.user.clashOfClansTag IS NOT NULL")
    List<QuestSubmission> findClashNotStarted(@Param("before") LocalDateTime before, @Param("after") LocalDateTime after);

    /** Незавершённые заявки на квесты с включённой авто-верификацией через Brawl Stars API, у пользователя привязан тег, срок не истёк. */
    @EntityGraph(attributePaths = {"user", "quest"})
    @Query("SELECT s FROM QuestSubmission s WHERE s.status = 'DRAFT' AND s.quest.brawlVerifyType IS NOT NULL " +
           "AND s.user.brawlStarsTag IS NOT NULL AND (s.expiresAt IS NULL OR s.expiresAt > CURRENT_TIMESTAMP)")
    List<QuestSubmission> findInProgressBrawlAutoVerify();

    /** Незавершённые заявки на квесты с включённой авто-верификацией через Clash of Clans API, у пользователя привязан тег, срок не истёк. */
    @EntityGraph(attributePaths = {"user", "quest"})
    @Query("SELECT s FROM QuestSubmission s WHERE s.status = 'DRAFT' AND s.quest.clashVerifyType IS NOT NULL " +
           "AND s.user.clashOfClansTag IS NOT NULL AND (s.expiresAt IS NULL OR s.expiresAt > CURRENT_TIMESTAMP)")
    List<QuestSubmission> findInProgressClashAutoVerify();

    /** Незавершённые заявки на квесты с включённой авто-верификацией через Clash Royale API, у пользователя привязан тег, срок не истёк. */
    @EntityGraph(attributePaths = {"user", "quest"})
    @Query("SELECT s FROM QuestSubmission s WHERE s.status = 'DRAFT' AND s.quest.clashRoyaleVerifyType IS NOT NULL " +
           "AND s.user.clashRoyaleTag IS NOT NULL AND (s.expiresAt IS NULL OR s.expiresAt > CURRENT_TIMESTAMP)")
    List<QuestSubmission> findInProgressClashRoyaleAutoVerify();

    /** Незавершённые заявки на квесты с включённой авто-верификацией через Steam Web API (Dota 2), у пользователя привязан аккаунт, срок не истёк. */
    @EntityGraph(attributePaths = {"user", "quest"})
    @Query("SELECT s FROM QuestSubmission s WHERE s.status = 'DRAFT' AND s.quest.dotaVerifyType IS NOT NULL " +
           "AND s.user.dotaAccountId IS NOT NULL AND (s.expiresAt IS NULL OR s.expiresAt > CURRENT_TIMESTAMP)")
    List<QuestSubmission> findInProgressDotaAutoVerify();

    /** Незавершённые заявки на квесты с включённой авто-верификацией через Steam Web API (CS2), у пользователя привязан SteamID64, срок не истёк. */
    @EntityGraph(attributePaths = {"user", "quest"})
    @Query("SELECT s FROM QuestSubmission s WHERE s.status = 'DRAFT' AND s.quest.cs2VerifyType IS NOT NULL " +
           "AND s.user.cs2SteamId64 IS NOT NULL AND (s.expiresAt IS NULL OR s.expiresAt > CURRENT_TIMESTAMP)")
    List<QuestSubmission> findInProgressCs2AutoVerify();

    /** Незавершённые заявки на квесты с включённой авто-верификацией через официальный PUBG API (PC), у пользователя привязан accountId, срок не истёк. */
    @EntityGraph(attributePaths = {"user", "quest"})
    @Query("SELECT s FROM QuestSubmission s WHERE s.status = 'DRAFT' AND s.quest.pubgVerifyType IS NOT NULL " +
           "AND s.user.pubgAccountId IS NOT NULL AND (s.expiresAt IS NULL OR s.expiresAt > CURRENT_TIMESTAMP)")
    List<QuestSubmission> findInProgressPubgAutoVerify();

    /** Одобренные квесты и выданные EXC по каждому игроку, пришедшему по метке закупа
     *  (TrafficFunnelService: доля сделавших 1-й/2-й квест). */
    @Query("SELECT s.user.id, COUNT(s), COALESCE(SUM(s.awardedCoins), 0) FROM QuestSubmission s "
            + "WHERE s.status = 'APPROVED' AND s.user.trafficSourceCode IS NOT NULL GROUP BY s.user.id")
    List<Object[]> countApprovedPerTrafficUser();

    /** Сколько раз квест БРАЛИ с момента since, в разрезе статуса заявки (квест, статус, число) - отличает «никто не берёт»
     *  от «берут, но не доходят до одобрения» и показывает, где очередь модерации, а где отказы (QuestPoolHealthService). */
    @Query("SELECT s.quest.id, s.status, COUNT(s) FROM QuestSubmission s WHERE s.createdAt >= :since GROUP BY s.quest.id, s.status")
    List<Object[]> countTakenByStatusGroupedByQuestSince(@Param("since") LocalDateTime since);

    /** Одобренные квесты участников отряда в окне [from, to) — командная цель недели (SquadService). */
    @Query("SELECT COUNT(s) FROM QuestSubmission s WHERE s.status = 'APPROVED' AND s.updatedAt >= :from AND s.updatedAt < :to AND s.user.squadId = :squadId")
    long countApprovedBySquadBetween(@Param("squadId") Long squadId, @Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    /** Участники отряда, у которых в окне есть хотя бы один одобренный квест (получают награду за цель). */
    @Query("SELECT DISTINCT s.user.id FROM QuestSubmission s WHERE s.status = 'APPROVED' AND s.updatedAt >= :from AND s.updatedAt < :to AND s.user.squadId = :squadId")
    List<Long> findApprovedUserIdsBySquadBetween(@Param("squadId") Long squadId, @Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    /** Времена одобрения квестов участников отряда — для серии отряда (дней подряд). */
    @Query("SELECT s.updatedAt FROM QuestSubmission s WHERE s.status = 'APPROVED' AND s.updatedAt >= :since AND s.user.squadId = :squadId")
    List<LocalDateTime> findApprovedTimesBySquadSince(@Param("squadId") Long squadId, @Param("since") LocalDateTime since);

    /** Одобренные выполнения по парам (игрок, игра) с момента since — «основная игра» игрока для когортной аналитики пачек. */
    @Query("SELECT s.user.id, s.quest.gameName, COUNT(s) FROM QuestSubmission s WHERE s.status = 'APPROVED' AND s.updatedAt >= :since "
            + "AND s.quest.gameName IS NOT NULL GROUP BY s.user.id, s.quest.gameName")
    List<Object[]> countApprovedByUserAndGameSince(@Param("since") LocalDateTime since);

    /** Одобренные выполнения по играм в окне [from, to). */
    @Query("SELECT s.quest.gameName, COUNT(s) FROM QuestSubmission s WHERE s.status = 'APPROVED' AND s.updatedAt >= :from AND s.updatedAt < :to "
            + "AND s.quest.gameName IS NOT NULL GROUP BY s.quest.gameName")
    List<Object[]> countApprovedByGameBetween(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    /** Число одобренных выполнений по каждому квесту с момента since (QuestPoolHealthService). */
    @Query("SELECT s.quest.id, COUNT(s) FROM QuestSubmission s WHERE s.status = 'APPROVED' AND s.updatedAt >= :since GROUP BY s.quest.id")
    List<Object[]> countApprovedGroupedByQuestSince(@Param("since") LocalDateTime since);

    /** Время проверки модератором: [создана, проверена] по одобренным и отклонённым заявкам за период (среднее считается в Java). */
    @Query("SELECT s.createdAt, s.updatedAt FROM QuestSubmission s WHERE s.status IN ('APPROVED', 'REJECTED') "
            + "AND s.updatedAt >= :from AND s.updatedAt < :to AND s.createdAt IS NOT NULL AND s.updatedAt IS NOT NULL")
    List<Object[]> findReviewTimesBetween(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    @Query("SELECT s.createdAt FROM QuestSubmission s WHERE s.status = 'PENDING' AND s.createdAt IS NOT NULL")
    List<LocalDateTime> findPendingCreatedAt();

    @Query("SELECT COUNT(s) FROM QuestSubmission s WHERE s.status = 'APPROVED' AND s.updatedAt >= :from AND s.updatedAt < :to")
    long countApprovedBetween(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    @Query("SELECT COUNT(s) FROM QuestSubmission s WHERE s.status = 'REJECTED' AND s.updatedAt >= :from AND s.updatedAt < :to")
    long countRejectedBetween(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    @Query("SELECT COUNT(s) FROM QuestSubmission s WHERE s.duplicatePhotoDetected = true AND s.createdAt >= :from AND s.createdAt < :to")
    long countDuplicatePhotosBetween(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    /** Одобрения по игрокам за период: [telegramId, никнейм, число] по убыванию - топ и поиск выбросов (фрод-вкладка). */
    @Query("SELECT s.user.telegramId, s.user.nickname, COUNT(s) FROM QuestSubmission s WHERE s.status = 'APPROVED' "
            + "AND s.updatedAt >= :from AND s.updatedAt < :to GROUP BY s.user.telegramId, s.user.nickname ORDER BY COUNT(s) DESC")
    List<Object[]> findApprovalsPerUserBetween(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    /** Одобрения по отрядам за период: [squadId, число] по убыванию - топ-5 активных отрядов для вкладки
     *  «Отряды» (ТЗ EGC_TZ_otryady, Этап 2) и для рубрики «Топ отрядов» в контент-плане канала. */
    @Query("SELECT s.user.squadId, COUNT(s) FROM QuestSubmission s WHERE s.status = 'APPROVED' "
            + "AND s.updatedAt >= :since AND s.user.squadId IS NOT NULL GROUP BY s.user.squadId ORDER BY COUNT(s) DESC")
    List<Object[]> findApprovedCountBySquadSince(@Param("since") LocalDateTime since);

    /** Одобренные выполнения за период для выгрузки в CSV: [id, telegramId, название, игра, дата, EXC]. */
    @Query("SELECT s.id, s.user.telegramId, s.quest.title, s.quest.gameName, s.updatedAt, s.awardedCoins FROM QuestSubmission s "
            + "WHERE s.status = 'APPROVED' AND s.updatedAt >= :from AND s.updatedAt < :to ORDER BY s.updatedAt ASC")
    List<Object[]> findApprovedRowsBetween(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    /** Все заявки за период (с игроком и квестом), для анализа "потолка ограничений" (кулдауны/слоты) - см. EngagementCeilingService.
     *  Явный JPQL вместо производного метода - сортировка по вложенным полям user.id/quest.gameName в имени метода ненадёжна. */
    @EntityGraph(attributePaths = {"user", "quest"})
    @Query("SELECT s FROM QuestSubmission s WHERE s.createdAt >= :since ORDER BY s.user.id ASC, s.quest.gameName ASC, s.createdAt ASC")
    List<QuestSubmission> findAllSince(@Param("since") LocalDateTime since);
}
