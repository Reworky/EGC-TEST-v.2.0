package ru.gamebot.platform.domain.repository;

import jakarta.persistence.LockModeType;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.gamebot.platform.domain.model.AppUser;

public interface AppUserRepository extends JpaRepository<AppUser, Long> {

    Optional<AppUser> findByTelegramId(Long telegramId);

    /** Следующая порция не заблокированных игроков по возрастанию id (сплошная проверка заданий Flyer, 10.12.2026). */
    List<AppUser> findTop100ByIdGreaterThanAndBlockedFalseOrderByIdAsc(Long id);

    /** Игроки, которым вопрос про возраст и страну показали в окне [from, before], без ответа и без напоминания (напоминание одно). */
    @org.springframework.data.jpa.repository.Query("select u from AppUser u where u.aboutPromptedAt is not null and u.aboutPromptedAt >= :from and u.aboutPromptedAt < :before "
            + "and u.aboutRemindedAt is null and u.blocked = false and (u.age is null or ((u.country is null or u.country = '') and u.phoneNumber is null))")
    List<AppUser> findAboutRemindDue(@org.springframework.data.repository.query.Param("from") java.time.LocalDateTime from,
                                     @org.springframework.data.repository.query.Param("before") java.time.LocalDateTime before);

    /** Точечная отметка «напоминание ушло»: вызывающий планировщик держит «старый» объект игрока, полная запись затёрла бы чужие поля. */
    @org.springframework.transaction.annotation.Transactional
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("update AppUser u set u.aboutRemindedAt = :at where u.id = :id")
    void markAboutReminded(@org.springframework.data.repository.query.Param("id") Long id, @org.springframework.data.repository.query.Param("at") java.time.LocalDateTime at);

    Optional<AppUser> findByNicknameIgnoreCase(String nickname);

    /** Уникальный индекс на nickname регистрозависимый, поэтому «Саша» и «саша» могут жить в базе одновременно —
     * findByNicknameIgnoreCase на таком нике бросает IncorrectResultSizeDataAccessException («2 results»). */
    Optional<AppUser> findFirstByNicknameIgnoreCaseOrderByIdAsc(String nickname);

    boolean existsByNicknameIgnoreCase(String nickname);

    Optional<AppUser> findByTelegramUsernameIgnoreCase(String telegramUsername);

    long countByLastBotActivityAtAfter(LocalDateTime since);

    long countByLastMiniAppOpenAtAfter(LocalDateTime since);

    /* Определение «активного игрока» для DAU/MAU (исправлено 2026-10-11): (1) только ИГРОКИ - прошедшие регистрацию (подписка на канал)
     *  ИЛИ выполнившие хотя бы один квест (после онбординга v2 первый квест можно взять без подписки); разовые заходы по рекламе
     *  без регистрации раньше раздували MAU более чем вдвое (57% «активных» давали ~8 заходов в сутки); (2) активность - только по
     *  временным меткам lastBotActivityAt (любое действие в боте, в том числе нажатия кнопок) и lastMiniAppOpenAt: окна DAU/MAU теперь
     *  скользящие и одинаковые. Поле lastActivityDate (дата, обновляется только текстовыми сообщениями) из расчёта убрано: метки
     *  заведены 08.09.2026, а 30-дневное окно полностью лежит после этой даты. */

    /** То же самое, с фильтром по источнику трафика (см. UserService.getEngagementReport) — sourceFilter:
     *  null = вся аудитория, "ORGANIC" = только trafficSourceCode IS NULL (органика/реферал), иначе —
     *  точное совпадение с кодом конкретной рекламной закупки. maxCreatedAt (не null только для
     *  "Без рекламы") — дополнительно отсекает свежие регистрации: сразу после закупа в MAU/DAU
     *  попадает партия только что зарегистрированных, которые технически "активны" просто потому что
     *  недавно зашли, ещё не успели ни прижиться, ни отвалиться — это раздувает цифру до того, как
     *  станет ясно, реальные это игроки или нет. null = без этого ограничения. */
    @Query("SELECT COUNT(DISTINCT u) FROM AppUser u WHERE (u.lastBotActivityAt >= :sinceDateTime OR u.lastMiniAppOpenAt >= :sinceDateTime) "
            + "AND (u.registrationCompleted = true OR u.completedQuests > 0) "
            + "AND (:sourceFilter IS NULL OR (:sourceFilter = 'ORGANIC' AND u.trafficSourceCode IS NULL) OR u.trafficSourceCode = :sourceFilter) "
            + "AND (:maxCreatedAt IS NULL OR u.createdAt <= :maxCreatedAt)")
    long countDistinctActiveSince(@Param("sinceDateTime") LocalDateTime sinceDateTime,
                                   @Param("sourceFilter") String sourceFilter, @Param("maxCreatedAt") LocalDateTime maxCreatedAt);

    /** То же самое, с сегментацией по членству в отряде вместо источника трафика - разовая диагностика
     *  гипотезы "отряды удерживают активность" (ТЗ EGC_TZ_otryady, 2026-10-01), Этап 1. inSquad=true -
     *  squadId IS NOT NULL, false - IS NULL. Отдельный метод, а не переиспользование sourceFilter: это
     *  два разных среза аудитории, смешивать их в одном параметре было бы путаницей осей. */
    @Query("SELECT COUNT(DISTINCT u) FROM AppUser u WHERE (u.lastBotActivityAt >= :sinceDateTime OR u.lastMiniAppOpenAt >= :sinceDateTime) "
            + "AND (u.registrationCompleted = true OR u.completedQuests > 0) "
            + "AND ((:inSquad = true AND u.squadId IS NOT NULL) OR (:inSquad = false AND u.squadId IS NULL))")
    long countDistinctActiveSinceBySquad(@Param("sinceDateTime") LocalDateTime sinceDateTime,
                                          @Param("inSquad") boolean inSquad);

    /** Сопоставимая когорта для сравнения «в отряде» / «без отряда» (UserService.getSquadMatchedReport): зарегистрированные, аккаунт не младше
     *  createdBefore, не меньше minQuests одобренных квестов. */
    @Query("SELECT COUNT(u) FROM AppUser u WHERE u.registrationCompleted = true AND u.createdAt <= :createdBefore AND u.completedQuests >= :minQuests "
            + "AND ((:inSquad = true AND u.squadId IS NOT NULL) OR (:inSquad = false AND u.squadId IS NULL))")
    long countMatchedCohort(@Param("inSquad") boolean inSquad, @Param("createdBefore") LocalDateTime createdBefore, @Param("minQuests") int minQuests);

    @Query("SELECT COUNT(u) FROM AppUser u WHERE (u.lastBotActivityAt >= :since OR u.lastMiniAppOpenAt >= :since) "
            + "AND u.registrationCompleted = true AND u.createdAt <= :createdBefore AND u.completedQuests >= :minQuests "
            + "AND ((:inSquad = true AND u.squadId IS NOT NULL) OR (:inSquad = false AND u.squadId IS NULL))")
    long countMatchedCohortActiveSince(@Param("since") LocalDateTime since, @Param("inSquad") boolean inSquad,
                                       @Param("createdBefore") LocalDateTime createdBefore, @Param("minQuests") int minQuests);

    /**
     * Блокирует строку пользователя на время транзакции (SELECT ... FOR UPDATE).
     * Нужно везде, где идёт схема "проверить лимит → записать" (взятие квеста и т.п.),
     * чтобы конкурентные запросы не могли пройти проверку одновременно (гонка состояний).
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT u FROM AppUser u WHERE u.id = :id")
    Optional<AppUser> findByIdForUpdate(@Param("id") Long id);

    /** Отметка отправленного напоминания (NotificationGateService) - точечный UPDATE, чтобы не затирать остальные поля игрока. */
    @Modifying
    @Query("UPDATE AppUser u SET u.lastNudgeAt = :at, u.lastNudgePriority = :priority, u.lastNudgeReturned = false WHERE u.id = :id")
    int markNudge(@Param("id") Long id, @Param("at") LocalDateTime at, @Param("priority") int priority);

    @Modifying
    @Query("UPDATE AppUser u SET u.lastNudgeReturned = true WHERE u.id = :id")
    int markNudgeReturned(@Param("id") Long id);

    /** Бюджет вывода (WithdrawBudgetService) меняется только этими точечными UPDATE: поле помечено updatable=false, чтобы устаревшая копия игрока его не затирала. */
    // 22.12.2026: нативный SQL. В JPQL Hibernate оборачивал параметр в cast(? as bigint default 0) из-за columnDefinition поля, H2 такой синтаксис не принимает (SQLGrammarException, /wbudget give и начисление за карту падали).
    @Modifying
    @Query(value = "UPDATE app_users SET gram_units = gram_units + :delta WHERE id = :id", nativeQuery = true)
    int addGram(@Param("id") Long id, @Param("delta") long delta);

    @Modifying
    @Query(value = "UPDATE app_users SET gram_units = gram_units - :units WHERE id = :id AND gram_units >= :units", nativeQuery = true)
    int spendGram(@Param("id") Long id, @Param("units") long units);

    @Query("SELECT COALESCE(SUM(u.gramUnits), 0) FROM AppUser u")
    long sumGramUnits();

    @Modifying
    @Query(value = "UPDATE app_users SET stars_balance = stars_balance + :delta WHERE id = :id", nativeQuery = true)
    int addStars(@Param("id") Long id, @Param("delta") long delta);

    @Modifying
    @Query(value = "UPDATE app_users SET stars_balance = stars_balance - :stars WHERE id = :id AND stars_balance >= :stars", nativeQuery = true)
    int spendStars(@Param("id") Long id, @Param("stars") long stars);

    @Query("SELECT COALESCE(SUM(u.starsBalance), 0) FROM AppUser u")
    long sumStarsBalance();

    @Modifying
    @org.springframework.transaction.annotation.Transactional
    @Query(value = "UPDATE app_users SET limit_currency = :currency WHERE id = :id", nativeQuery = true)
    int setLimitCurrency(@Param("id") Long id, @Param("currency") String currency);

    @Modifying
    @Query(value = "UPDATE app_users SET withdraw_budget_units = withdraw_budget_units + :delta WHERE id = :id", nativeQuery = true)
    int addWithdrawBudget(@Param("id") Long id, @Param("delta") long delta);

    /** Метка «последний раз был в боте/мини-аппе» (счётчик онлайна); нативный UPDATE не трогает остальные поля. */
    @Modifying
    @Query(value = "UPDATE app_users SET last_seen_at = :ts WHERE telegram_id = :tid", nativeQuery = true)
    int markSeen(@Param("tid") Long telegramId, @Param("ts") LocalDateTime ts);

    @Query(value = "SELECT COUNT(*) FROM app_users WHERE last_seen_at >= :since", nativeQuery = true)
    long countSeenSince(@Param("since") LocalDateTime since);

    @Modifying
    @Query(value = "UPDATE app_users SET withdraw_budget_units = withdraw_budget_units - :units WHERE id = :id AND withdraw_budget_units >= :units", nativeQuery = true)
    int spendWithdrawBudget(@Param("id") Long id, @Param("units") long units);

    @Query("SELECT u.withdrawBudgetUnits FROM AppUser u WHERE u.id = :id")
    Long withdrawBudgetOf(@Param("id") Long id);

    @Modifying
    @Query(value = "UPDATE app_users SET withdraw_budget_gram = withdraw_budget_gram + :delta WHERE id = :id", nativeQuery = true)
    int addWithdrawBudgetGram(@Param("id") Long id, @Param("delta") long delta);

    @Modifying
    @Query(value = "UPDATE app_users SET withdraw_budget_gram = withdraw_budget_gram - :units WHERE id = :id AND withdraw_budget_gram >= :units", nativeQuery = true)
    int spendWithdrawBudgetGram(@Param("id") Long id, @Param("units") long units);

    @Query("SELECT u.withdrawBudgetGram FROM AppUser u WHERE u.id = :id")
    Long withdrawBudgetGramOf(@Param("id") Long id);

    @Modifying
    @Query(value = "UPDATE app_users SET withdraw_budget_stars = withdraw_budget_stars + :delta WHERE id = :id", nativeQuery = true)
    int addWithdrawBudgetStars(@Param("id") Long id, @Param("delta") long delta);

    @Modifying
    @Query(value = "UPDATE app_users SET withdraw_budget_stars = withdraw_budget_stars - :units WHERE id = :id AND withdraw_budget_stars >= :units", nativeQuery = true)
    int spendWithdrawBudgetStars(@Param("id") Long id, @Param("units") long units);

    @Query("SELECT u.withdrawBudgetStars FROM AppUser u WHERE u.id = :id")
    Long withdrawBudgetStarsOf(@Param("id") Long id);

    List<AppUser> findAllByRegistrationCompletedTrueOrderByXpDescTelegramIdAsc();

    List<AppUser> findAllByRegistrationCompletedTrueOrderByWeeklyXpDescTelegramIdAsc();

    List<AppUser> findTop20ByRegistrationCompletedTrueOrderByXpDescTelegramIdAsc();

    /** Ввёл никнейм, но не подтвердил подписку на канал — кандидаты на автоактивацию,
     * если бот сам обнаружит, что они уже подписались (не дождавшись возврата в бота). */
    List<AppUser> findAllByProfileCompletedTrueAndRegistrationCompletedFalse();

    /** Воронка ДО того, как игрок попадает в когорту churnDayReport (та смотрит только на
     *  registrationCompleted=true) - сколько вообще когда-либо написали боту (AppUser создаётся в
     *  UserService.getOrCreate на первое сообщение), сколько дошли до ввода ника (profileCompleted),
     *  и сколько застряли именно на обязательной подписке на канал (profileCompleted=true,
     *  registrationCompleted=false - см. UserService.findPendingChannelActivation,
     *  GamePlatformBot.checkPendingChannelActivations). Карта роста EGC, п.6 - без этого слоя кризис
     *  активации дня 0 был виден только частично, учитывая людей, уже прошедших эту подписку. */
    long countByCreatedAtLessThanEqual(LocalDateTime cutoff);

    long countByProfileCompletedTrueAndCreatedAtLessThanEqual(LocalDateTime cutoff);

    long countByProfileCompletedTrueAndRegistrationCompletedFalseAndCreatedAtLessThanEqual(LocalDateTime cutoff);

    List<AppUser> findTop20ByRegistrationCompletedTrueOrderByWeeklyXpDescTelegramIdAsc();

    /** Только реально активные на этой неделе игроки — без этого топ-20 добивался нулями (неактивные, но с малым TG ID). */
    List<AppUser> findTop20ByRegistrationCompletedTrueAndWeeklyXpGreaterThanOrderByWeeklyXpDescTelegramIdAsc(long weeklyXp);

    long countByRegistrationCompletedTrue();

    /** Сумма токенов на спонсорских балансах всех игроков (18.11.2026). */
    @Query("SELECT COALESCE(SUM(u.sponsorCoins), 0) FROM AppUser u")
    long sumSponsorCoins();

    /** Сколько игроков держат токены на спонсорском балансе. */
    long countBySponsorCoinsGreaterThan(long amount);

    @Query("SELECT COALESCE(SUM(u.coins), 0) FROM AppUser u")
    long sumAllCoins();

    /** EXC на балансах игроков, которые были активны (бот, мини-апп или любое действие) не раньше since: «живой» долг для курса фонда (05.11.2026). Пустая дата активности = не активен. */
    @Query("SELECT COALESCE(SUM(u.coins), 0) FROM AppUser u WHERE u.lastActivityDate >= :sinceDate OR u.lastBotActivityAt >= :sinceTime OR u.lastMiniAppOpenAt >= :sinceTime")
    long sumCoinsActiveSince(@Param("sinceDate") java.time.LocalDate sinceDate, @Param("sinceTime") java.time.LocalDateTime sinceTime);

    @Query("SELECT COALESCE(SUM(u.tickets), 0) FROM AppUser u")
    long sumAllTickets();

    @Query("SELECT COUNT(u) FROM AppUser u WHERE u.registrationCompleted = true AND u.createdAt >= :since")
    long countNewUsersSince(@Param("since") LocalDateTime since);

    List<AppUser> findTop5ByRegistrationCompletedTrueOrderByXpDescTelegramIdAsc();

    List<AppUser> findAllByFraudSuspectTrue();

    List<AppUser> findAllByAvatarFrameColorAndAvatarFrameImageIsNull(String avatarFrameColor);

    List<AppUser> findAllByTrafficSourceCodeOrderByCreatedAtDesc(String trafficSourceCode);

    long countByTrafficSourceCode(String trafficSourceCode);

    /** Недельный отчёт по росту: сколько пришло по метке источника с указанной даты. */
    long countByTrafficSourceCodeAndCreatedAtGreaterThanEqual(String trafficSourceCode, LocalDateTime since);

    long countByTrafficSourceCodeAndProfileCompletedTrue(String trafficSourceCode);

    long countByTrafficSourceCodeAndRegistrationCompletedTrue(String trafficSourceCode);

    long countByTrafficSourceCodeAndWelcomeBonusPaidTrue(String trafficSourceCode);

    // «Активность» игроков (исправлено 2026-10-11): раньше смотрели только на lastActivityDate - она обновляется текстовыми сообщениями
    // (и получением ежедневного бонуса), а нажатия кнопок не считались, поэтому «Активны за 7/30 дней», «Заходило сегодня» и возвраты D7/D30
    // занижались для тех, кто пользуется ботом кнопками. Теперь активен тот, у кого ЛЮБОЙ из трёх признаков (дата сообщения, метка действия в
    // боте, метка открытия мини-аппа) попадает в период; считаются те же игроки, что в DAU/MAU: прошёл регистрацию или выполнил квест.
    // Публичные методы остались с прежними сигнатурами (default), поэтому вызывающий код не менялся.

    default long countActiveOnDate(java.time.LocalDate day) {
        return countActivePlayersOnDay(day, day.atStartOfDay(), day.plusDays(1).atStartOfDay());
    }

    @Query("SELECT COUNT(u) FROM AppUser u WHERE (u.registrationCompleted = true OR u.completedQuests > 0) "
            + "AND (u.lastActivityDate = :day OR (u.lastBotActivityAt >= :dayStart AND u.lastBotActivityAt < :dayEnd) "
            + "OR (u.lastMiniAppOpenAt >= :dayStart AND u.lastMiniAppOpenAt < :dayEnd))")
    long countActivePlayersOnDay(@Param("day") java.time.LocalDate day, @Param("dayStart") LocalDateTime dayStart, @Param("dayEnd") LocalDateTime dayEnd);

    default long countActiveSince(java.time.LocalDate since) {
        return countActivePlayersSince(since, since.atStartOfDay());
    }

    @Query("SELECT COUNT(u) FROM AppUser u WHERE (u.registrationCompleted = true OR u.completedQuests > 0) "
            + "AND (u.lastActivityDate >= :since OR u.lastBotActivityAt >= :sinceTs OR u.lastMiniAppOpenAt >= :sinceTs)")
    long countActivePlayersSince(@Param("since") java.time.LocalDate since, @Param("sinceTs") LocalDateTime sinceTs);

    /** То же самое ("Активны за N дней", вкладка «Активность»), сегментировано по членству в отряде -
     *  ТЗ EGC_TZ_otryady (2026-10-01), Этап 1. */
    default long countActiveSinceBySquad(java.time.LocalDate since, boolean inSquad) {
        return countActivePlayersSinceBySquad(since, since.atStartOfDay(), inSquad);
    }

    @Query("SELECT COUNT(u) FROM AppUser u WHERE (u.registrationCompleted = true OR u.completedQuests > 0) "
            + "AND (u.lastActivityDate >= :since OR u.lastBotActivityAt >= :sinceTs OR u.lastMiniAppOpenAt >= :sinceTs) "
            + "AND ((:inSquad = true AND u.squadId IS NOT NULL) OR (:inSquad = false AND u.squadId IS NULL))")
    long countActivePlayersSinceBySquad(@Param("since") java.time.LocalDate since, @Param("sinceTs") LocalDateTime sinceTs, @Param("inSquad") boolean inSquad);

    @Query("SELECT COUNT(u) FROM AppUser u WHERE u.registrationCompleted = true AND u.weeklyXp > :weeklyXp")
    long countWithMoreWeeklyXp(@Param("weeklyXp") long weeklyXp);

    /** Место в общем топе одним запросом (тот же порядок, что findAllByRegistrationCompletedTrueOrderByXpDescTelegramIdAsc). */
    @Query("SELECT COUNT(u) FROM AppUser u WHERE u.registrationCompleted = true AND (u.xp > :xp OR (u.xp = :xp AND u.telegramId < :telegramId))")
    long countAheadOverall(@Param("xp") long xp, @Param("telegramId") Long telegramId);

    @Query("SELECT COUNT(u) FROM AppUser u WHERE u.registrationCompleted = true AND u.weeklyXp > 0")
    long countActiveThisWeek();

    @Query("SELECT COUNT(u) FROM AppUser u WHERE u.registrationCompleted = true AND u.createdAt >= :from AND u.createdAt < :to")
    long countRegisteredBetween(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    default long countRegisteredBetweenAndActiveSince(LocalDateTime from, LocalDateTime to, java.time.LocalDate activeSince) {
        return countCohortActiveSince(from, to, activeSince, activeSince.atStartOfDay());
    }

    @Query("SELECT COUNT(u) FROM AppUser u WHERE u.registrationCompleted = true AND u.createdAt >= :from AND u.createdAt < :to "
            + "AND (u.lastActivityDate >= :activeSince OR u.lastBotActivityAt >= :activeSinceTs OR u.lastMiniAppOpenAt >= :activeSinceTs)")
    long countCohortActiveSince(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to,
                                @Param("activeSince") java.time.LocalDate activeSince, @Param("activeSinceTs") LocalDateTime activeSinceTs);

    /** Та же когорта "возврата" (UserService.retention), сегментированная по ТЕКУЩЕМУ членству в отряде -
     *  см. countDistinctActiveSinceBySquad выше про смысл inSquad и почему не переиспользуется sourceFilter. */
    @Query("SELECT COUNT(u) FROM AppUser u WHERE u.registrationCompleted = true AND u.createdAt >= :from AND u.createdAt < :to "
            + "AND ((:inSquad = true AND u.squadId IS NOT NULL) OR (:inSquad = false AND u.squadId IS NULL))")
    long countRegisteredBetweenBySquad(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to, @Param("inSquad") boolean inSquad);

    default long countRegisteredBetweenAndActiveSinceBySquad(LocalDateTime from, LocalDateTime to, java.time.LocalDate activeSince, boolean inSquad) {
        return countCohortActiveSinceBySquad(from, to, activeSince, activeSince.atStartOfDay(), inSquad);
    }

    @Query("SELECT COUNT(u) FROM AppUser u WHERE u.registrationCompleted = true AND u.createdAt >= :from AND u.createdAt < :to "
            + "AND (u.lastActivityDate >= :activeSince OR u.lastBotActivityAt >= :activeSinceTs OR u.lastMiniAppOpenAt >= :activeSinceTs) "
            + "AND ((:inSquad = true AND u.squadId IS NOT NULL) OR (:inSquad = false AND u.squadId IS NULL))")
    long countCohortActiveSinceBySquad(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to,
                                       @Param("activeSince") java.time.LocalDate activeSince, @Param("activeSinceTs") LocalDateTime activeSinceTs,
                                       @Param("inSquad") boolean inSquad);

    long countByRegistrationCompletedTrueAndSquadIdIsNotNull();

    long countByRegistrationCompletedTrueAndSquadIdIsNull();

    /** Сырьё для «момента оттока» (карта роста EGC, п.2): [createdAt, lastActivityDate] каждого
     *  зарегистрированного игрока, чей аккаунт создан не позже maxCreatedAt - чтобы в когорту не попадали
     *  совсем свежие регистрации, которые технически ещё не успели показать свой реальный день отвала
     *  (см. UserService.churnDayReport). lastActivityDate обновляется на КАЖДОЕ сообщение боту
     *  (registerActivity), поэтому разница с createdAt - надёжный прокси "на какой день человек зашёл
     *  в последний раз", даже без отдельного лога визитов. */
    @Query("SELECT u.createdAt, u.lastActivityDate, u.lastBotActivityAt, u.lastMiniAppOpenAt FROM AppUser u WHERE u.registrationCompleted = true AND u.createdAt <= :maxCreatedAt")
    List<Object[]> findCreatedAtAndLastActivityForChurn(@Param("maxCreatedAt") LocalDateTime maxCreatedAt);

    /** Перекрёстная проверка "отряды vs рефералка" (ТЗ EGC_TZ_otryady, рекомендация после Этапа 1, 2026-10-01):
     *  разрыв в удержании у "в отряде" может быть тенью уже известного эффекта "реферальный трафик качественнее
     *  рекламного" (самоотбор), а не самостоятельным эффектом отрядов. referredByTelegramId - отдельное поле от
     *  trafficSourceCode (см. UserService.getEngagementReport), это именно приглашение другом, а не источник закупа. */
    @Query("SELECT COUNT(u) FROM AppUser u WHERE u.registrationCompleted = true "
            + "AND ((:inSquad = true AND u.squadId IS NOT NULL) OR (:inSquad = false AND u.squadId IS NULL)) "
            + "AND ((:referred = true AND u.referredByTelegramId IS NOT NULL) OR (:referred = false AND u.referredByTelegramId IS NULL))")
    long countBySquadAndReferral(@Param("inSquad") boolean inSquad, @Param("referred") boolean referred);

    /** id активных с момента (та же трактовка активности, что в DAU/MAU) — для когортной аналитики пачек. */
    @Query("SELECT u.id FROM AppUser u WHERE u.lastActivityDate >= :sinceDate OR u.lastBotActivityAt >= :sinceDateTime OR u.lastMiniAppOpenAt >= :sinceDateTime")
    List<Long> findActiveUserIdsSince(@Param("sinceDate") java.time.LocalDate sinceDate, @Param("sinceDateTime") LocalDateTime sinceDateTime);

    @Query("SELECT COUNT(DISTINCT u) FROM AppUser u WHERE (u.lastBotActivityAt >= :sinceDateTime OR u.lastMiniAppOpenAt >= :sinceDateTime) "
            + "AND (u.registrationCompleted = true OR u.completedQuests > 0) "
            + "AND ((:inSquad = true AND u.squadId IS NOT NULL) OR (:inSquad = false AND u.squadId IS NULL)) "
            + "AND ((:referred = true AND u.referredByTelegramId IS NOT NULL) OR (:referred = false AND u.referredByTelegramId IS NULL))")
    long countDistinctActiveSinceBySquadAndReferral(@Param("sinceDateTime") LocalDateTime sinceDateTime,
                                                     @Param("inSquad") boolean inSquad, @Param("referred") boolean referred);

    /** Воронка "сколько квестов реально сделал новый игрок" — для диагностики, отваливаются ли
     *  новички после первого квеста (проблема вовлечения) или ещё раньше (проблема первого опыта). */
    @Query("SELECT COUNT(u) FROM AppUser u WHERE u.registrationCompleted = true AND u.createdAt >= :from AND u.createdAt < :to AND u.completedQuests >= :minQuests AND u.completedQuests <= :maxQuests")
    long countRegisteredBetweenWithCompletedQuestsBetween(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to, @Param("minQuests") int minQuests, @Param("maxQuests") int maxQuests);

    /** Для разбивки "0 квестов" на "не вернулись вовсе" vs "вернулись, но квест не взяли" —
     *  сравнение lastBotActivityAt/createdAt по конкретным строкам делается в Java (UserService),
     *  дата-функции в JPQL не переносимы между H2/прод БД. */
    @Query("SELECT u FROM AppUser u WHERE u.registrationCompleted = true AND u.createdAt >= :from AND u.createdAt < :to AND u.completedQuests = :completedQuests")
    List<AppUser> findRegisteredBetweenWithCompletedQuests(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to, @Param("completedQuests") int completedQuests);

    List<AppUser> findAllBySquadId(Long squadId);

    /** Все участники всех отрядов одним запросом: рейтинг и каталог считают XP и состав без запроса на каждый отряд. */
    List<AppUser> findAllBySquadIdIsNotNull();

    long countBySquadId(Long squadId);

    /** Топ стран по числу игроков — для статистики под рекламодателя. country — свободный текст
     *  (self-reported через profile:edit_country), возможны дубли из-за разного написания/регистра. */
    @Query("SELECT u.country, COUNT(u) FROM AppUser u WHERE u.registrationCompleted = true AND u.country IS NOT NULL AND u.country <> '' GROUP BY u.country ORDER BY COUNT(u) DESC")
    List<Object[]> countUsersByCountry();

    @Query("SELECT COUNT(u) FROM AppUser u WHERE u.registrationCompleted = true AND u.createdAt >= :since AND u.referredByTelegramId IS NOT NULL")
    long countReferredNewUsersSince(@Param("since") LocalDateTime since);

    /** Воронка «пришли по реферальной ссылке» для калькулятора стримеров (StreamerDealService): все, кто нажал /start по ссылке друга. */
    @Query("SELECT COUNT(u) FROM AppUser u WHERE u.referredByTelegramId IS NOT NULL AND u.createdAt >= :since")
    long countReferredCreatedSince(@Param("since") LocalDateTime since);

    @Query("SELECT COUNT(u) FROM AppUser u WHERE u.referredByTelegramId IS NOT NULL AND u.registrationCompleted = true AND u.createdAt >= :since")
    long countReferredRegisteredSince(@Param("since") LocalDateTime since);

    @Query("SELECT COUNT(u) FROM AppUser u WHERE u.referredByTelegramId IS NOT NULL AND u.registrationCompleted = true AND u.completedQuests > 0 AND u.createdAt >= :since")
    long countReferredQuestersSince(@Param("since") LocalDateTime since);

    // ── Экономика рефералки (2026-09-09) — для расчёта разового бонуса рефереру vs текущие 10% ──
    @Query("SELECT COUNT(u) FROM AppUser u WHERE u.registrationCompleted = true AND u.referredByTelegramId IS NOT NULL")
    long countAllReferredUsers();

    @Query("SELECT COUNT(u) FROM AppUser u WHERE u.registrationCompleted = true AND u.referredByTelegramId IS NOT NULL AND u.completedQuests >= 1")
    long countReferredUsersWithAtLeastOneQuest();

    @Query("SELECT COALESCE(AVG(u.completedQuests), 0) FROM AppUser u WHERE u.registrationCompleted = true AND u.referredByTelegramId IS NOT NULL")
    double avgCompletedQuestsAmongReferred();

    // ── Полная реферальная активность (22.12.2026, админка «Рефералы») ──
    @Query("SELECT COUNT(u) FROM AppUser u WHERE u.referredByTelegramId IS NOT NULL")
    long countAllReferredStarted();

    @Query("SELECT COUNT(u) FROM AppUser u WHERE u.registrationCompleted = true AND u.referredByTelegramId IS NOT NULL AND u.completedQuests >= 3")
    long countReferredWithThreeQuests();

    @Query("SELECT COUNT(u) FROM AppUser u WHERE u.referredByTelegramId IS NOT NULL AND u.referralActive = false")
    long countReferredInactive();

    @Query("SELECT COUNT(u) FROM AppUser u WHERE u.referredByTelegramId IS NOT NULL AND u.blocked = true")
    long countReferredBlocked();

    @Query("SELECT COUNT(DISTINCT u.referredByTelegramId) FROM AppUser u WHERE u.registrationCompleted = true AND u.referredByTelegramId IS NOT NULL")
    long countDistinctReferrers();

    /** Топ рефереров: [telegramId реферера, приглашённых зарегистрировалось, из них с квестом]. */
    @Query("SELECT u.referredByTelegramId, COUNT(u), SUM(CASE WHEN u.completedQuests > 0 THEN 1 ELSE 0 END) FROM AppUser u "
            + "WHERE u.registrationCompleted = true AND u.referredByTelegramId IS NOT NULL GROUP BY u.referredByTelegramId ORDER BY COUNT(u) DESC")
    List<Object[]> topReferrers(org.springframework.data.domain.Pageable pageable);

    List<AppUser> findTop10ByReferredByTelegramIdIsNotNullOrderByCreatedAtDesc();
    // Суммы по referralEarnedExc сознательно НЕ используем для этого отчёта — поле смешивает
    // разовый инстант-бонус "+300 EXC за приглашение" и еженедельный "10% с квеста реферала" под
    // одним и тем же полем/типом транзакции. См. ExcTransactionRepository.sumReferralTrickleOnly —
    // там они разделены по тексту заметки.

    Optional<AppUser> findByPhoneNumberAndTelegramIdNot(String phoneNumber, Long excludeTelegramId);

    /** Серия новичку «возьми первый квест»: идёт, пока человек не взял ни одного квеста (а не пока не нажал кнопку онбординга),
     * только в окне после старта (since) - накопленная до деплоя база не получит залп. Подписку на канал не прошедшие
     * органические игроки тоже в списке: им уйдёт напоминание про подписку (заявки трафиковых разбирает админ). */
    @Query("SELECT u FROM AppUser u WHERE u.profileCompleted = true AND u.onboardingStartedAt IS NOT NULL AND u.onboardingStartedAt > :since "
            + "AND u.onboardingNotificationsSent < 3 AND u.blocked = false AND u.lastQuestTakenAt IS NULL AND u.completedQuests = 0 "
            + "AND (u.registrationCompleted = true OR u.trafficSourceCode IS NULL)")
    List<AppUser> findUsersAwaitingFirstQuest(@Param("since") java.time.LocalDateTime since);

    /** Приглашённые, зарегистрировавшиеся в окне [from, to] и не выполнившие первый квест, пригласившему о них ещё не напоминали (напоминание «твой друг не начал»). */
    @Query("SELECT u FROM AppUser u WHERE u.referredByTelegramId IS NOT NULL AND u.completedQuests = 0 AND u.referrerNudgeSentAt IS NULL "
            + "AND u.blocked = false AND u.createdAt >= :from AND u.createdAt <= :to ORDER BY u.createdAt ASC")
    List<AppUser> findStalledReferredFriends(@Param("from") java.time.LocalDateTime from, @Param("to") java.time.LocalDateTime to,
                                             org.springframework.data.domain.Pageable pageable);

    List<AppUser> findAllByReferredByTelegramIdIsNotNullAndReferralActiveTrue();

    List<AppUser> findAllByReferredByTelegramId(Long telegramId);

    @Query("SELECT u FROM AppUser u WHERE u.clashOfClansTag IS NOT NULL OR u.clashRoyaleTag IS NOT NULL ORDER BY u.telegramId")
    List<AppUser> findAllWithClashTags();

    /** Все игроки, пришедшие по метке закупа, — сырьё для сравнения источников (TrafficFunnelService):
     *  код, id, дата регистрации, флаги профиля/активации и три поля активности (как в MAU/DAU). */
    @org.springframework.data.jpa.repository.Query("SELECT u.trafficSourceCode, u.id, u.createdAt, u.profileCompleted, u.registrationCompleted, "
            + "u.lastActivityDate, u.lastBotActivityAt, u.lastMiniAppOpenAt FROM AppUser u WHERE u.trafficSourceCode IS NOT NULL")
    List<Object[]> findTrafficSourceUsersForFunnel();

    long countByBlockedTrue();

    /** Подписчики EGC Pass прямо сейчас (для «социального доказательства» и аналитики). */
    @Query("SELECT COUNT(u) FROM AppUser u WHERE u.egcPassActiveUntil > :now")
    long countEgcPassActive(@Param("now") java.time.LocalDateTime now);

    /** Атомарно «занимает» ежедневный бонус на сегодня: 1 - занял, 0 - уже получен (в том числе параллельным запросом из бота или мини-аппа). Вызывать только внутри транзакции начисления. */
    @Modifying
    @Query("UPDATE AppUser u SET u.lastBonusDate = :today WHERE u.id = :id AND (u.lastBonusDate IS NULL OR u.lastBonusDate <> :today)")
    int claimDailyBonusDay(@Param("id") Long id, @Param("today") java.time.LocalDate today);

    /** То же для бесплатного сундука дня: 1 - занял, 0 - уже открыт (в том числе параллельным запросом). Вызывать только внутри транзакции начисления приза. */
    @Modifying
    @Query("UPDATE AppUser u SET u.lastChestOpenedDate = :today WHERE u.id = :id AND (u.lastChestOpenedDate IS NULL OR u.lastChestOpenedDate <> :today)")
    int claimChestDay(@Param("id") Long id, @Param("today") java.time.LocalDate today);

    /** «Доля фрода» в витрине проекта: зарегистрированные игроки, заблокированные или помеченные подозрительными. */
    @Query("SELECT COUNT(u) FROM AppUser u WHERE u.registrationCompleted = true AND (u.blocked = true OR u.fraudSuspect = true)")
    long countFraudOrBlocked();

    /** «Ядро» для «Пульса проекта»: игроки с минимум minQuests выполненных квестов и аккаунтом не моложе maxCreatedAt, заходившие с since (бот или мини-апп). */
    @Query("SELECT COUNT(u) FROM AppUser u WHERE u.completedQuests >= :minQuests AND u.createdAt <= :maxCreatedAt "
            + "AND (u.registrationCompleted = true OR u.completedQuests > 0) "
            + "AND (u.lastBotActivityAt >= :since OR u.lastMiniAppOpenAt >= :since)")
    long countCoreActiveSince(@Param("since") LocalDateTime since, @Param("minQuests") int minQuests,
                              @Param("maxCreatedAt") LocalDateTime maxCreatedAt);

    @Query("SELECT COUNT(u) FROM AppUser u WHERE u.registrationCompleted = true AND u.fraudSuspect = true")
    long countFraudSuspects();

    long countByReferredByTelegramIdIsNotNull();

    /** Вкладка аналитики UGC: приход по реферальной ссылке автора с момента, когда он взял первый UGC-квест. */
    long countByReferredByTelegramIdAndCreatedAtGreaterThanEqual(Long referrerTelegramId, LocalDateTime since);

    long countByReferredByTelegramIdAndCreatedAtGreaterThanEqualAndRegistrationCompletedTrue(Long referrerTelegramId, LocalDateTime since);

    long countByReferredByTelegramIdAndCreatedAtGreaterThanEqualAndCompletedQuestsGreaterThan(Long referrerTelegramId, LocalDateTime since, int completedQuests);

    /** Стрим-пакет: «активные» приглашённые - активировались, выполнили не меньше N квестов и зарегистрированы не позже createdBefore (N дней в клубе). */
    long countByReferredByTelegramIdAndRegistrationCompletedTrueAndBlockedFalseAndCompletedQuestsGreaterThanEqualAndCreatedAtLessThanEqual(
            Long referrerTelegramId, int minQuests, LocalDateTime createdBefore);

    long countByReferredByTelegramIdIsNotNullAndCreatedAtGreaterThanEqualAndCreatedAtLessThan(LocalDateTime from, LocalDateTime to);

    long countByTrafficSourceCodeIsNotNullAndCreatedAtGreaterThanEqualAndCreatedAtLessThan(LocalDateTime from, LocalDateTime to);

    /** Регистрации за период для выгрузки в CSV (границы: from включительно, to исключительно). */
    List<AppUser> findAllByCreatedAtGreaterThanEqualAndCreatedAtLessThanOrderByCreatedAtAsc(LocalDateTime from, LocalDateTime to);

    // Один игровой аккаунт - один аккаунт клуба (2026-10-16): тег уже привязан к другому аккаунту?
    boolean existsByBrawlStarsTagIgnoreCaseAndTelegramIdNot(String tag, Long telegramId);
    boolean existsByClashRoyaleTagIgnoreCaseAndTelegramIdNot(String tag, Long telegramId);
    boolean existsByClashOfClansTagIgnoreCaseAndTelegramIdNot(String tag, Long telegramId);
    boolean existsByDotaAccountIdAndTelegramIdNot(Long accountId, Long telegramId);
    boolean existsByCs2SteamId64AndTelegramIdNot(Long steamId64, Long telegramId);
    boolean existsByPubgAccountIdAndTelegramIdNot(String accountId, Long telegramId);

    /** Удержанные реферальные бонусы, условия которых выполнены (см. ReferralBonusReleaseScheduler): активирован, достаточно квестов, прошло достаточно дней. */
    List<AppUser> findAllByReferralFirstQuestBonusPendingTrueAndRegistrationCompletedTrueAndCompletedQuestsGreaterThanEqualAndCreatedAtBefore(int minQuests, LocalDateTime before);
}
