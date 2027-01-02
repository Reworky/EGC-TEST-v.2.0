package ru.gamebot.platform.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import ru.gamebot.platform.domain.enums.SubmissionStatus;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.model.Poll;
import ru.gamebot.platform.domain.model.Quest;
import ru.gamebot.platform.domain.model.QuestSubmission;
import ru.gamebot.platform.domain.repository.QuestRepository;
import ru.gamebot.platform.domain.repository.QuestSubmissionRepository;
import ru.gamebot.platform.domain.repository.WheelSpinLogRepository;
import ru.gamebot.platform.event.CooldownExpiredEvent;
import ru.gamebot.platform.event.DormancyReengagementEvent;
import ru.gamebot.platform.event.OnboardingReminderEvent;
import ru.gamebot.platform.event.PollClosedEvent;
import ru.gamebot.platform.event.QuestDeadlineWarningEvent;
import ru.gamebot.platform.event.QuestExpiredEvent;
import ru.gamebot.platform.event.WeeklyReviewSummaryEvent;
import ru.gamebot.platform.event.SquadMidweekTeaserEvent;
import ru.gamebot.platform.event.StreakAtRiskEvent;
import ru.gamebot.platform.event.WeeklyDigestActiveEvent;
import ru.gamebot.platform.event.WeeklyDigestInactiveEvent;
import ru.gamebot.platform.service.TournamentService;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import ru.gamebot.platform.domain.repository.AppUserRepository;

@Slf4j
@Component
@RequiredArgsConstructor
public class WeeklyResetScheduler {

    private final UserService userService;
    private final HealthRatioService healthRatioService;
    private final PollService pollService;
    private final TournamentService tournamentService;
    private final SquadService squadService;
    private final QuestSubmissionRepository questSubmissionRepository;
    private final QuestRepository questRepository;
    private final WheelSpinLogRepository wheelSpinLogRepository;
    private final WheelService wheelService;
    private final QuestRewardBoostService questRewardBoostService;
    private final ru.gamebot.platform.domain.repository.BotReviewRepository botReviewRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final PlatformSnapshotService platformSnapshotService;
    private final NewsService newsService;
    private final AppUserRepository appUserRepository;
    private final SeasonService seasonService;
    private final BrawlQuestVerificationService brawlQuestVerificationService;
    private final ClashQuestVerificationService clashQuestVerificationService;
    private final ClashRoyaleQuestVerificationService clashRoyaleQuestVerificationService;
    private final Dota2QuestVerificationService dota2QuestVerificationService;
    private final Cs2QuestVerificationService cs2QuestVerificationService;
    private final PubgQuestVerificationService pubgQuestVerificationService;
    private final ScheduledBroadcastService scheduledBroadcastService;
    private final AchievementCheckService achievementCheckService;
    private final NotificationGateService notificationGate;
    private final NudgeLaunch nudgeLaunch;
    private final QuestService questService;

    private static final int[] DORMANCY_TIER_DAYS = {14, 30, 60};
    private static final long[] DORMANCY_TIER_EXC = {300, 750, 1500};

    @Scheduled(cron = "0 0 0 * * MON")
    public void resetWeeklyLeaderboard() {
        try {
            squadService.rewardTopSquad();
        } catch (Exception e) {
            log.error("Squad weekly reward failed — continuing with XP reset", e);
        }
        try {
            squadService.settleWeeklyGoals();
        } catch (Exception e) {
            log.error("Squad weekly goals settlement failed", e);
        }
        try {
            squadService.resetWeeklyBonusPoints();
        } catch (Exception e) {
            log.error("Squad weekly bonus points reset failed", e);
        }
        try {
            LocalDateTime weekEnd = LocalDate.now().with(DayOfWeek.MONDAY).atStartOfDay();
            LocalDateTime weekStart = weekEnd.minusWeeks(1);
            userService.rewardTopReferrers(weekStart, weekEnd);
        } catch (Exception e) {
            log.error("Referral weekly leaderboard reward failed — continuing with XP reset", e);
        }
        try {
            userService.resetWeeklyXp();
            log.info("Weekly XP has been reset.");
        } catch (Exception e) {
            log.error("Weekly XP reset failed", e);
        }
        try {
            healthRatioService.recalculate();
        } catch (Exception e) {
            log.error("Health ratio recalculate after weekly reset failed", e);
        }
    }

    // Тизер рейтинга отрядов в середине недели — держит канал живым между "Залом Славы"
    // по понедельникам и выплатой приза; время 12:00, а не полночь, чтобы попасть в активные часы.
    // С 2026-09-26 тизер среды создаёт ChannelContentService (черновик в БД, расписание и включение - в админке «Контент канала»);
    // этот метод оставлен без @Scheduled, чтобы не дублировать пост.
    public void postSquadMidweekTeaser() {
        try {
            List<SquadService.SquadRankEntry> top = squadService.getLeaderboard().stream().limit(5).toList();
            if (top.isEmpty()) return;
            eventPublisher.publishEvent(new SquadMidweekTeaserEvent(this, top));
        } catch (Exception e) {
            log.error("Squad midweek teaser failed", e);
        }
    }

    // Раз в неделю, утро понедельника — предложить админу обобщённый отчёт по отзывам за прошлую
    // неделю для репоста в основной канал как соцдоказательство. Заменяет репост одного отдельного
    // отзыва (по явному запросу 2026-09-14: "не конкретный отзыв, а один обобщённый за неделю") —
    // приурочено к тому, что админ сам готовит недельный итоговый отчёт по понедельникам.
    // 04.10.2026: по просьбе владельца перенесено с понедельника на субботу 14:00 UTC (17:00 МСК): в понедельник слишком много автопостов, а отзывы за 7 дней от сброса недели не зависят.
    // 06.10.2026: сетка владельца (МСК+4, между постами ровно 4 часа) - суббота 13:00 UTC (20:00 у владельца).
    @Scheduled(cron = "0 0 13 * * SAT")
    public void postWeeklyReviewSummary() {
        try {
            LocalDateTime weekAgo = LocalDateTime.now().minusDays(7);
            List<ru.gamebot.platform.domain.model.BotReview> weekReviews =
                    botReviewRepository.findAllByStatusAndCreatedAtAfterOrderByStarsDescCreatedAtDesc(
                            ru.gamebot.platform.domain.enums.BotReviewStatus.PUBLISHED, weekAgo);
            if (weekReviews.isEmpty()) return;
            eventPublisher.publishEvent(new WeeklyReviewSummaryEvent(this,
                    weekReviews.stream().map(ru.gamebot.platform.domain.model.BotReview::getId).toList()));
        } catch (Exception e) {
            log.error("Weekly review summary failed", e);
        }
    }

    @Scheduled(fixedDelay = 3_600_000)
    public void recalculateHealthRatio() {
        healthRatioService.recalculate();
    }

    @Scheduled(fixedDelay = 60_000)
    public void closeExpiredPolls() {
        List<Poll> expired = pollService.findExpiredUnclosed();
        for (Poll poll : expired) {
            pollService.close(poll);
            eventPublisher.publishEvent(new PollClosedEvent(this, poll));
            log.info("Poll {} closed and results published.", poll.getId());
        }
    }

    @Scheduled(fixedDelay = 60_000)
    public void processTournaments() {
        tournamentService.activateRegistrationTournaments();
        tournamentService.announceTournamentStages();
        tournamentService.settleFinishedTournaments();
    }

    // Проверяем каждые 5 минут, у кого истёк кулдаун на повтор квеста. Срок у игрока свой (QuestService.cooldownHours): 4 ч у новичка,
    // 12 ч у UGC, иначе 24 ч (отдельная 336ч-ветка для «Сложные» убрана 2026-09-17). Раньше окно всегда было 24 ч, и новичок с кулдауном 4 ч
    // получал «кулдаун снят» с опозданием на 20 часов (24.10.2026). Окна 4/12/24 ч не пересекаются, поэтому игрок не получит дубль, а при
    // запуске бэклога нет - каждое окно скользящее, 5 минут.
    @Scheduled(fixedDelay = 300_000)
    public void notifyCooldownExpired() {
        if (questService.farmNoWalls()) return; // 20.12.2026 (владелец): при схеме «фарм» пауз почти нет, «кулдаун снят» не шлём
        LocalDateTime now = LocalDateTime.now();
        for (int hours : new int[]{4, 12, 24}) {
            notifyExpired(questSubmissionRepository.findUsersWhoseNormalQuestCooldownExpiredBetween(
                    now.minusHours(hours).minusMinutes(5), now.minusHours(hours)), hours);
        }
    }

    // Первое "Кулдаун снят!" (см. notifyCooldownExpired выше) одноразовое по конструкции — скользящее
    // окно само не повторяется. Игрок мог его пропустить/проигнорировать, поэтому спустя
    // COOLDOWN_REMINDER_DELAY_HOURS после снятия кулдауна, если квест так и не взят заново, шлём
    // мягкое повторное напоминание — но не более одного раза (см. cooldownReminderSentAt), не
    // регулярный спам. Реже основной проверки (30 минут, не 5) — не time-critical, не нужна точность.
    private static final int COOLDOWN_REMINDER_DELAY_HOURS = 12;

    @Scheduled(fixedDelay = 1_800_000)
    public void notifyCooldownReminderIfIgnored() {
        if (questService.farmNoWalls()) return; // то же для повторного напоминания
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime cutoff = now.minusHours(24 + COOLDOWN_REMINDER_DELAY_HOURS);
        // ИНЦИДЕНТ 2026-09-20: первый прогон после деплоя этой фичи нашёл ВЕСЬ исторический бэклог
        // (все просроченные квесты у всех игроков сразу, т.к. cooldownReminderSentAt у старых записей
        // ещё null) и разослал каждому пользователю по сообщению НА КАЖДЫЙ такой квест одним залпом —
        // выглядело как спам. Фикс: не больше ОДНОГО напоминания на пользователя за один прогон;
        // остальные его просроченные квесты получат напоминание в следующих прогонах (раз в 30 минут),
        // а не все разом. Множество uniqueUsersNotifiedThisRun — не БД-состояние, только на этот прогон.
        java.util.Set<Long> notifiedThisRun = new java.util.HashSet<>();
        int markedInactiveThisRun = 0;
        for (QuestSubmission s : questSubmissionRepository.findApprovedNeedingCooldownReminder(cutoff)) {
            Long telegramId = s.getUser().getTelegramId();
            // Общий кулдаун игры от другого квеста мог ещё идти (заявка #240): не пишем «кулдаун снят», пока квест реально не доступен;
            // отметку не ставим - напоминание придёт на одном из следующих тиков, когда кулдаун закончится
            if (!questService.isCooldownFree(s.getUser(), s.getQuest())) continue;
            // Квест выведен из игры (смена пачки, выключен): напоминать не о чем; метку ставим, чтобы не разбирать его на каждом проходе
            if (!s.getQuest().isActive()) {
                // не больше 300 отметок за проход: накопленный бэклог таких заявок разбирается постепенно, без длинной записи в БД за один тик
                if (markedInactiveThisRun++ < 300) {
                    try {
                        s.setCooldownReminderSentAt(now);
                        questSubmissionRepository.save(s);
                    } catch (Exception e) {
                        log.warn("Failed to mark cooldown reminder for inactive quest of user {}", telegramId, e);
                    }
                }
                continue;
            }
            if (!notifiedThisRun.add(telegramId)) continue;
            // Лимит частоты ДО отметки cooldownReminderSentAt: отклонённое напоминание не «сгорает», а повторится на следующем тике
            if (!notificationGate.tryAcquire(s.getUser(), NudgeType.COOLDOWN_REMINDER)) continue;
            try {
                s.setCooldownReminderSentAt(now);
                questSubmissionRepository.save(s);
                eventPublisher.publishEvent(new ru.gamebot.platform.event.CooldownReminderEvent(
                        this, telegramId, s.getQuest().getGameName(), s.getQuest().getTitle()));
            } catch (Exception e) {
                log.warn("Failed to send cooldown reminder to user {}", telegramId, e);
            }
        }
    }

    // Автоотмена просроченных заявок — каждый час
    @Scheduled(fixedDelay = 3_600_000)
    public void cancelExpiredSubmissions() {
        List<QuestSubmission> expired = questSubmissionRepository.findExpiredActive();
        for (QuestSubmission s : expired) {
            try {
                s.setStatus(SubmissionStatus.CANCELLED);
                s.setUpdatedAt(LocalDateTime.now());
                questSubmissionRepository.save(s);
                eventPublisher.publishEvent(new QuestExpiredEvent(this,
                        s.getUser().getTelegramId(), s.getQuest().getTitle()));
            } catch (Exception e) {
                log.warn("Failed to auto-cancel expired submission {}", s.getId(), e);
            }
        }
        if (!expired.isEmpty()) {
            log.info("Auto-cancelled {} expired quest submission(s)", expired.size());
        }
    }

    // Проверка прогресса авто-верификации квестов Brawl Stars — частота — см. fixedDelay ниже (с 30.12.2026 чаще) (было 10, см. ниже).
    // Официальный battlelog-эндпоинт отдаёт только ПОСЛЕДНИЕ ~25 боёв без пагинации (см. javadoc
    // BrawlStarsApiService.fetchBattleLog) — это общий лог аккаунта, туда попадают ВСЕ бои игрока,
    // не только подходящие под квест. Активный игрок легко успевает сыграть 25+ боёв между опросами
    // раз в 10 минут — тогда старые бои вытесняются из лога раньше, чем курсор успевает их увидеть,
    // и прогресс квеста молча теряется без следа (жалоба игрока 2026-09-17: "нужно 5 матчей, играю
    // 20 — не засчитывается"). Более частый опрос не убирает проблему полностью (риск есть при любом
    // интервале > 0), но резко сокращает окно, в которое это может произойти.
    @Scheduled(fixedDelay = 45_000, scheduler = ru.gamebot.platform.config.SchedulingConfig.GAME_CHECKS)
    public void checkBrawlAutoVerifyProgress() {
        try {
            brawlQuestVerificationService.checkInProgressSubmissions();
        } catch (Exception e) {
            log.error("Brawl auto-verify check failed", e);
        }
    }

    // Проверка прогресса авто-верификации квестов Clash of Clans — частота — см. fixedDelay ниже (с 30.12.2026 чаще) (выровнено с Brawl
    // Stars 2026-09-22 по прямому запросу: единый темп проверки для всех игр с авто-верификацией,
    // чтобы задержка первого зачёта не отличалась от игры к игре).
    @Scheduled(fixedDelay = 45_000, scheduler = ru.gamebot.platform.config.SchedulingConfig.GAME_CHECKS)
    public void checkClashAutoVerifyProgress() {
        try {
            clashQuestVerificationService.checkInProgressSubmissions();
        } catch (Exception e) {
            log.error("Clash auto-verify check failed", e);
        }
    }

    // Проверка прогресса авто-верификации квестов Clash Royale — частота — см. fixedDelay ниже (с 30.12.2026 чаще) (см. комментарий у checkClashAutoVerifyProgress).
    @Scheduled(fixedDelay = 45_000, scheduler = ru.gamebot.platform.config.SchedulingConfig.GAME_CHECKS)
    public void checkClashRoyaleAutoVerifyProgress() {
        try {
            clashRoyaleQuestVerificationService.checkInProgressSubmissions();
        } catch (Exception e) {
            log.error("Clash Royale auto-verify check failed", e);
        }
    }

    // Проверка прогресса авто-верификации квестов Dota 2 (Steam Web API) — частота — см. fixedDelay ниже (с 30.12.2026 чаще) (см. комментарий у checkClashAutoVerifyProgress).
    @Scheduled(fixedDelay = 5_000, scheduler = ru.gamebot.platform.config.SchedulingConfig.STEAM_CHECKS)
    public void checkDotaAutoVerifyProgress() {
        try {
            dota2QuestVerificationService.checkInProgressSubmissions();
        } catch (Exception e) {
            log.error("Dota auto-verify check failed", e);
        }
    }

    // Проверка прогресса авто-верификации квестов CS2 (Steam Web API): кого опрашивать, решает SteamPollPacer, частота — см. fixedDelay ниже (с 30.12.2026 чаще) (см. комментарий у checkClashAutoVerifyProgress).
    @Scheduled(fixedDelay = 5_000, scheduler = ru.gamebot.platform.config.SchedulingConfig.STEAM_CHECKS)
    public void checkCs2AutoVerifyProgress() {
        try {
            cs2QuestVerificationService.checkInProgressSubmissions();
        } catch (Exception e) {
            log.error("CS2 auto-verify check failed", e);
        }
    }

    // Проверка прогресса авто-верификации квестов PUBG PC (официальный API developer.pubg.com) — частота — см. fixedDelay ниже (с 30.12.2026 чаще) (см. комментарий у checkClashAutoVerifyProgress).
    @Scheduled(fixedDelay = 45_000, scheduler = ru.gamebot.platform.config.SchedulingConfig.PUBG_CHECKS)
    public void checkPubgAutoVerifyProgress() {
        try {
            pubgQuestVerificationService.checkInProgressSubmissions();
        } catch (Exception e) {
            log.error("PUBG auto-verify check failed", e);
        }
    }

    // Проверка достижений (новый XP-уровень / круглая сумма EXC) — каждые 10 минут
    @Scheduled(fixedDelay = 600_000)
    public void checkAchievementMilestones() {
        try {
            achievementCheckService.checkMilestones();
        } catch (Exception e) {
            log.error("Achievement milestone check failed", e);
        }
    }

    // Рассылки, запланированные админом на конкретное время — проверяем раз в минуту
    @Scheduled(fixedDelay = 60_000)
    public void checkScheduledBroadcasts() {
        try {
            scheduledBroadcastService.checkDue();
        } catch (Exception e) {
            log.error("Scheduled broadcast check failed", e);
        }
    }

    // Предупреждение о дедлайне за 2 часа — каждые 10 минут
    @Scheduled(fixedDelay = 600_000)
    public void warnApproachingDeadlines() {
        LocalDateTime twoHoursFromNow = LocalDateTime.now().plusMinutes(120);
        List<QuestSubmission> expiring = questSubmissionRepository.findExpiringBefore(twoHoursFromNow);
        for (QuestSubmission s : expiring) {
            try {
                long minutesLeft = ChronoUnit.MINUTES.between(LocalDateTime.now(), s.getExpiresAt());
                notificationGate.tryAcquire(s.getUser(), NudgeType.QUEST_DEADLINE); // идёт всегда (bypass), пишется в журнал
                s.setDeadlineWarningSent(true);
                questSubmissionRepository.save(s);
                eventPublisher.publishEvent(new QuestDeadlineWarningEvent(this,
                        s.getUser().getTelegramId(), s.getQuest().getTitle(), minutesLeft, s.getQuest().getChannelCheckChatId() != null,
                        s.getQuest().isExternalAutoApprove() || s.getQuest().getBrawlVerifyType() != null || s.getQuest().getClashVerifyType() != null
                                || s.getQuest().getClashRoyaleVerifyType() != null || s.getQuest().getDotaVerifyType() != null
                                || s.getQuest().getCs2VerifyType() != null || s.getQuest().getPubgVerifyType() != null));
            } catch (Exception e) {
                log.warn("Failed to send deadline warning for submission {}", s.getId(), e);
            }
        }
    }

    // Еженедельный дайджест — понедельник 10:00 UTC (через 10ч после сброса XP)
    @Scheduled(cron = "0 0 10 * * MON")
    public void sendWeeklyDigests() {
        LocalDateTime weekEnd = LocalDate.now().with(DayOfWeek.MONDAY).atStartOfDay(); // сегодня 00:00
        LocalDateTime weekStart = weekEnd.minusWeeks(1);                                 // прошлый пн 00:00

        // Одним запросом: рейтинг всех пользователей по XP за прошлую неделю
        List<Object[]> rankingRows = questSubmissionRepository.findUserXpRankingBetween(weekStart, weekEnd);
        Map<Long, Long> userXpMap = new HashMap<>();
        Map<Long, Integer> userRankMap = new HashMap<>();
        int rankCounter = 1;
        for (Object[] row : rankingRows) {
            Long userId = (Long) row[0];
            long xp = row[1] == null ? 0L : ((Number) row[1]).longValue();
            userXpMap.put(userId, xp);
            userRankMap.put(userId, rankCounter++);
        }

        // Только активные: сидеры пачек создают квесты «Сезон А/Б» выключенными (03.10 в дайджест попало 173 «новых» квестов, которых игроки не видели)
        long newQuestsCount = questRepository.countActiveCreatedBetween(weekStart, weekEnd);
        long totalSpins = wheelSpinLogRepository.countBetween(weekStart, weekEnd);

        for (AppUser user : userService.allRegisteredUsers()) {
            if (user.isBlocked()) continue;
            try {
                long completedQuests = questSubmissionRepository.countApprovedByUserBetween(user, weekStart, weekEnd);
                // «Давно не виделись» - только тем, кто за прошедшую неделю и сегодня не заходил ни в бота, ни в мини-апп (02.01.2027, владелец)
                boolean visited = (user.getLastActivityDate() != null && !user.getLastActivityDate().isBefore(weekStart.toLocalDate()))
                        || (user.getLastBotActivityAt() != null && !user.getLastBotActivityAt().isBefore(weekStart))
                        || (user.getLastMiniAppOpenAt() != null && !user.getLastMiniAppOpenAt().isBefore(weekStart));
                boolean inactiveDigest = completedQuests == 0 && !visited
                        && user.getCreatedAt() != null && user.getCreatedAt().isBefore(weekStart);
                if ((completedQuests > 0 || inactiveDigest) && !notificationGate.tryAcquire(user, NudgeType.WEEKLY_DIGEST)) {
                    continue; // лимит частоты: раз в неделю, если сегодня уже было более важное напоминание - дайджест пропускаем
                }

                if (completedQuests > 0) {
                    long earnedExc = questSubmissionRepository.sumApprovedCoinsByUserBetween(user, weekStart, weekEnd);
                    long lastWeekXp = userXpMap.getOrDefault(user.getId(), 0L);
                    String leagueName = UserService.getLeague(lastWeekXp).displayName;
                    int weeklyRank = userRankMap.getOrDefault(user.getId(), 0);
                    long xpToNextLevel = Math.max(0, userService.nextLevelCeiling(user.getXp()) - user.getXp());
                    // Без пасса: сколько добавил бы EGC Pass за эту неделю (+10% EXC, +5% XP; потолок бонуса в месяц не учитываем -
                    // строка «примерно»). Если пасс уже есть - 0, строка в дайджест не попадёт.
                    boolean hasPass = userService.isEgcPassActive(user);
                    eventPublisher.publishEvent(new WeeklyDigestActiveEvent(this,
                            user.getTelegramId(), completedQuests, earnedExc, lastWeekXp,
                            leagueName, weeklyRank, xpToNextLevel,
                            hasPass ? 0 : earnedExc / 10, hasPass ? 0 : lastWeekXp * 5 / 100));
                } else if (inactiveDigest) {
                    eventPublisher.publishEvent(new WeeklyDigestInactiveEvent(this,
                            user.getTelegramId(), newQuestsCount, totalSpins));
                }
            } catch (Exception e) {
                log.warn("Failed to process weekly digest for user {}", user.getTelegramId(), e);
            }
        }
        log.info("Weekly digests dispatched. Active window: {} – {}", weekStart, weekEnd);
    }

    // Снапшот платформы — каждый день в 00:05 (после еженедельного сброса в 00:00 в понедельник)
    @Scheduled(cron = "0 10 0 * * *")
    public void archiveOldNews() {
        try {
            int count = newsService.archiveOldNews(10);
            if (count > 0) log.info("Archived {} old news post(s)", count);
        } catch (Exception e) {
            log.warn("News archiving failed", e);
        }
    }

    @Scheduled(cron = "0 5 0 * * *")
    public void takeDailyPlatformSnapshot() {
        try {
            platformSnapshotService.takeSnapshot();
        } catch (Exception e) {
            log.warn("Daily platform snapshot failed", e);
        }
    }

    // Автопродолжение Season («Battle Pass»), если предыдущий истёк и новый не создали вручную — раз в день
    @Scheduled(cron = "0 15 0 * * *")
    public void checkSeasonContinuity() {
        try {
            seasonService.autoContinueIfLapsed();
        } catch (Exception e) {
            log.error("Season auto-continuation check failed", e);
        }
    }

    /** Серия новичку живёт не дольше этого окна от старта онбординга (3 сообщения укладываются в ~3 дня): без окна
     * включение нового условия разослало бы напоминания всем, кто когда-то нажал кнопку онбординга и не взял квест. */
    private static final int ONBOARDING_SERIES_WINDOW_DAYS = 5;

    // Напоминания новичку «возьми первый квест» (+30 мин, ~сутки, ~трое суток) — проверка каждый час
    @Scheduled(fixedDelay = 3_600_000)
    public void sendOnboardingReminders() {
        LocalDateTime now = LocalDateTime.now();
        for (AppUser user : appUserRepository.findUsersAwaitingFirstQuest(now.minusDays(ONBOARDING_SERIES_WINDOW_DAYS))) {
            try {
                if (user.getOnboardingStartedAt() == null) continue;
                // Пришедшие с рекламы без подписки получают серию только если зашли после деплоя: накопленных не догоняем
                if (!user.isRegistrationCompleted() && user.getTrafficSourceCode() != null
                        && user.getOnboardingStartedAt().isBefore(nudgeLaunch.since())) continue;
                int sent = user.getOnboardingNotificationsSent();
                LocalDateTime lastSent = user.getLastOnboardingNotification();

                boolean shouldSend = false;
                if (sent == 0 && now.isAfter(user.getOnboardingStartedAt().plusMinutes(30))) {
                    shouldSend = true;
                } else if (sent == 1 && lastSent != null && now.isAfter(lastSent.plusHours(24))) {
                    shouldSend = true;
                } else if (sent == 2 && lastSent != null && now.isAfter(lastSent.plusHours(48))) {
                    shouldSend = true;
                }

                // 14.11.2026 (владелец): второе напоминание «Скриншоты нужны не всегда» убрано. Тем, кто уже прошёл регистрацию, счётчик двигаем без отправки и без шлюза
                // уведомлений (третье напоминание придёт в те же сроки); не прошедшие регистрацию по-прежнему получают призыв завершить её.
                if (shouldSend && sent == 1 && user.isRegistrationCompleted()) {
                    user.setOnboardingNotificationsSent(sent + 1);
                    user.setLastOnboardingNotification(now);
                    appUserRepository.save(user);
                    continue;
                }
                if (shouldSend) {
                    if (!notificationGate.tryAcquire(user, NudgeType.ONBOARDING)) continue; // до отметки счётчика - повтор на следующем часовом тике
                    user.setOnboardingNotificationsSent(sent + 1);
                    user.setLastOnboardingNotification(now);
                    appUserRepository.save(user);
                    eventPublisher.publishEvent(new OnboardingReminderEvent(this, user.getTelegramId(), sent + 1));
                }
            } catch (Exception e) {
                log.warn("Failed to process onboarding reminder for user {}", user.getTelegramId(), e);
            }
        }
    }

    /** Напоминание пригласившему: друг пришёл по его ссылке 48 часов-7 суток назад, но не выполнил первый квест (06.10.2026).
     *  Окно в 7 суток и потолок 30 сообщений за запуск - после деплоя бэклог старых приглашённых не даст залпа; одному пригласившему
     *  не больше одного сообщения за запуск (остальные его друзья уйдут в следующий). Отметка referrerNudgeSentAt - один раз на друга. */
    @Scheduled(fixedDelay = 1_800_000, initialDelay = 300_000)
    public void remindReferrersAboutStalledFriends() {
        LocalDateTime now = LocalDateTime.now();
        java.util.Set<Long> notifiedReferrers = new java.util.HashSet<>();
        for (AppUser friend : appUserRepository.findStalledReferredFriends(now.minusDays(7), now.minusHours(48),
                org.springframework.data.domain.PageRequest.of(0, 30))) {
            try {
                Long referrerId = friend.getReferredByTelegramId();
                if (referrerId == null || referrerId.equals(friend.getTelegramId()) || !notifiedReferrers.add(referrerId)) continue;
                AppUser referrer = appUserRepository.findByTelegramId(referrerId).orElse(null);
                if (referrer == null || referrer.isBlocked() || !notificationGate.tryAcquire(referrer, NudgeType.REFERRAL)) continue;
                friend.setReferrerNudgeSentAt(now);
                appUserRepository.save(friend);
                eventPublisher.publishEvent(new ru.gamebot.platform.event.ReferredFriendStalledEvent(
                        this, referrerId, friend.getNickname(), friend.getTelegramUsername()));
            } catch (Exception e) {
                log.warn("Failed to process stalled referred friend {}", friend.getTelegramId(), e);
            }
        }
    }

    // Многоуровневые сообщения неактивным (14/30/60 дней без активности) — раз в день.
    // Дополняет, а не заменяет, еженедельный дайджест неактивным (sendWeeklyDigests) — тот лёгкий
    // и без EXC, этот — редкий, с обещанием бонуса за возвращение (сам бонус выдаётся при одобрении
    // ближайшего квеста, а не при рассылке — см. ниже). Число сообщений не меняется: та же отметка
    // lastDormancyTierNotified, так что накопленный бэклог не даст всплеска рассылок после деплоя.
    @Scheduled(cron = "0 30 8 * * *")
    public void checkDormancyTiers() {
        LocalDate today = LocalDate.now();
        for (AppUser user : userService.allRegisteredUsers()) {
            if (user.isBlocked()) continue;
            try {
                LocalDate lastActive = user.getLastActivityDate();
                if (lastActive == null) continue;
                long daysSince = ChronoUnit.DAYS.between(lastActive, today);

                int highestEligibleTier = 0;
                for (int i = DORMANCY_TIER_DAYS.length; i >= 1; i--) {
                    if (daysSince >= DORMANCY_TIER_DAYS[i - 1]) {
                        highestEligibleTier = i;
                        break;
                    }
                }
                if (highestEligibleTier == 0 || user.getLastDormancyTierNotified() >= highestEligibleTier) {
                    continue;
                }

                // Раньше EXC начислялись здесь же, за сам факт отсутствия (до 2 550 EXC на человека, вернулся он или
                // нет). Теперь бонус только обещается сообщением и выдаётся при одобрении ближайшего квеста
                // (UserService.claimDormancyReturnBonus). Предложение не суммируется: остаётся сумма последнего тира.
                // Лимит частоты ДО отметки тира: отклонённое сообщение не сгорает, тир повторно проверится завтра
                if (!notificationGate.tryAcquire(user, NudgeType.DORMANCY)) continue;
                long offer = DORMANCY_TIER_EXC[highestEligibleTier - 1];
                user.setDormancyBonusPendingExc(offer);
                user.setLastDormancyTierNotified(highestEligibleTier);
                appUserRepository.save(user);

                eventPublisher.publishEvent(new DormancyReengagementEvent(
                        this, user.getTelegramId(), highestEligibleTier, daysSince, offer));
            } catch (Exception e) {
                log.warn("Failed to process dormancy tier for user {}", user.getTelegramId(), e);
            }
        }
    }

    /** Предупреждение "серия входов под угрозой" — раз в день в 16:00 UTC (вечер в РФ/СНГ, за 8 ч до сгорания в 00:00 UTC), тем, кто заходил (отправлял
     * /start) ровно вчера и ещё не сегодня: если не зайти до полуночи, streakDays сбросится в 1
     * (см. UserService.registerActivity). Проверяется именно "вчера", а не "давно" — иначе задел бы
     * и тех, кто вообще забросил бота месяц назад со старым большим streakDays в базе (запрошено
     * 2026-09-14, конкретный сценарий из аудита вовлечённости). */
    @Scheduled(cron = "0 0 16 * * *")
    public void checkStreaksAtRisk() {
        LocalDate today = LocalDate.now();
        LocalDate yesterday = today.minusDays(1);
        for (AppUser user : userService.allRegisteredUsers()) {
            if (user.isBlocked()) continue;
            try {
                if (user.getStreakDays() < 2) continue;
                if (!yesterday.equals(user.getLastActivityDate())) continue;
                if (!notificationGate.tryAcquire(user, NudgeType.STREAK_AT_RISK)) continue;
                eventPublisher.publishEvent(new StreakAtRiskEvent(this, user.getTelegramId(), user.getStreakDays()));
            } catch (Exception e) {
                log.warn("Failed to process streak-at-risk check for user {}", user.getTelegramId(), e);
            }
        }
    }

    /** Сообщение «не успел»: серия прервалась (заявка поддержки/жалоба 2026-09-26 - предупреждение приходило ночью по местному времени,
     * игрок жал кнопку утром, уже после 00:00 UTC, и думал, что серия сохранена). Раз в день в 05:00 UTC (утро для РФ/СНГ) - тем, кто
     * не заходил вчера по UTC, у кого была серия от 2 дней и кто не успел вернуться до 05:00 (вернувшимся раньше бот сообщает сам при
     * /start). Сообщение однократное по построению: условие lastActivityDate == позавчера верно ровно в один день. Заодно снимается
     * снимок для восстановления за Stars. Через шлюз частоты как дополнение к предупреждению (bypassLimit), в журнал пишется. */
    @Scheduled(cron = "0 0 5 * * *")
    public void checkStreaksBroken() {
        LocalDate missedDay = LocalDate.now().minusDays(2);
        for (AppUser user : userService.allRegisteredUsers()) {
            if (user.isBlocked()) continue;
            try {
                if (user.getStreakDays() < 2) continue;
                if (!missedDay.equals(user.getLastActivityDate())) continue;
                // Подписчику EGC Pass серию бесплатно сохранит Pass, если зайти сегодня: вместо «серия прервалась» - подсказка
                if (userService.freeStreakSaveAvailable(user)) {
                    if (notificationGate.tryAcquire(user, NudgeType.STREAK_BROKEN)) {
                        eventPublisher.publishEvent(new ru.gamebot.platform.event.StreakSaveHintEvent(
                                this, user.getTelegramId(), user.getStreakDays()));
                    }
                    continue;
                }
                userService.captureStreakBreakIfNeeded(user);
                if (!userService.hasRestorableStreak(user)) continue;
                if (!notificationGate.tryAcquire(user, NudgeType.STREAK_BROKEN)) continue;
                eventPublisher.publishEvent(new ru.gamebot.platform.event.StreakBrokenEvent(
                        this, user.getTelegramId(), userService.restorableStreakDays(user)));
            } catch (Exception e) {
                log.warn("Failed to process streak-broken check for user {}", user.getTelegramId(), e);
            }
        }
    }

    private static final int WEEKEND_BOOST_PERCENT = 50; // +50% на первые QuestRewardBoostService.MAX_BOOSTED_QUESTS_PER_USER квеста игрока (решение владельца 2026-09-24; раньше ×2 на все)

    /** Буст выходных — с вечера пятницы (запуск задачи) до полуночи понедельника, EXC-награда за
     * одобренный квест удваивается для ВСЕХ игроков (см. QuestRewardBoostEvent / QuestService.computeReward,
     * складывается аддитивно с личным купленным бустом). Анонс в канал — только после одобрения
     * администратора (см. GamePlatformBot.onWeekendBoostStarted), сам буст уже активен сразу, ждать
     * согласования для его работы не нужно. Запрошено 2026-09-14 (аудит вовлечённости). */
    @Scheduled(cron = "0 0 18 * * FRI")
    public void startWeekendBoost() {
        try {
            LocalDateTime start = LocalDateTime.now();
            LocalDateTime end = LocalDate.now().plusDays(3).atStartOfDay(); // пятница + 3 = понедельник 00:00
            questRewardBoostService.create(start, end, WEEKEND_BOOST_PERCENT);
            eventPublisher.publishEvent(new ru.gamebot.platform.event.WeekendBoostStartedEvent(this, WEEKEND_BOOST_PERCENT, end));
        } catch (Exception e) {
            log.error("Failed to start weekend EXC boost", e);
        }
    }

    private static final int TICKET_RAFFLE_MIN_WINNERS = 3;
    private static final int TICKET_RAFFLE_MAX_WINNERS = 5;

    /** Ежедневный розыгрыш билетов колеса фортуны среди тех, кто заходил сегодня (бот, мини-апп или
     * /start) — лёгкий повод зайти "а вдруг выиграю", держит канал живым. Случайное число победителей
     * (3-5, не больше реального числа активных сегодня), по 1 билету каждому — билеты начисляются сразу
     * (WheelService.addTickets), победителям уходит личное сообщение (GamePlatformBot.onTicketRaffleDrawn);
     * пост с итогами в канал убран по решению владельца (2026-10-12).
     * Запрошено 2026-09-14 (аудит вовлечённости). */
    @Scheduled(cron = "0 5 20 * * *")
    public void drawDailyTicketRaffle() {
        try {
            LocalDate today = LocalDate.now();
            LocalDateTime todayStart = today.atStartOfDay();
            List<AppUser> activeToday = new java.util.ArrayList<>();
            for (AppUser user : userService.allRegisteredUsers()) {
                if (user.isBlocked()) continue;
                boolean active = today.equals(user.getLastActivityDate())
                        || (user.getLastBotActivityAt() != null && !user.getLastBotActivityAt().isBefore(todayStart))
                        || (user.getLastMiniAppOpenAt() != null && !user.getLastMiniAppOpenAt().isBefore(todayStart));
                if (active) activeToday.add(user);
            }
            if (activeToday.isEmpty()) return;

            int span = TICKET_RAFFLE_MAX_WINNERS - TICKET_RAFFLE_MIN_WINNERS + 1;
            int winnerCount = Math.min(activeToday.size(),
                    TICKET_RAFFLE_MIN_WINNERS + java.util.concurrent.ThreadLocalRandom.current().nextInt(span));
            java.util.Collections.shuffle(activeToday);
            List<AppUser> winners = new java.util.ArrayList<>(activeToday.subList(0, winnerCount));

            for (AppUser winner : winners) {
                wheelService.addTickets(winner, 1, "Ежедневный розыгрыш билетов");
            }
            eventPublisher.publishEvent(new ru.gamebot.platform.event.TicketRaffleDrawnEvent(this, winners));
        } catch (Exception e) {
            log.error("Daily ticket raffle failed", e);
        }
    }

    private static final int QUEST_NUDGE_ACTIVE_WITHIN_DAYS = 3;
    private static final int QUEST_NUDGE_QUEST_GAP_DAYS = 7;
    private static final int QUEST_NUDGE_RESEND_AFTER_DAYS = 7;

    /** "Заходишь, а квесты не берёшь" — отдельная от спячки (DormancyReengagementEvent, срабатывает
     * по общей неактивности) и от онбординга (только для тех, кто вообще не брал первый квест) ниша:
     * игрок реально пользуется ботом/мини-аппом (заходил за последние 3 дня), но квест не берёт уже
     * неделю. lastQuestTakenAt == null исключён намеренно — это тот, кто вообще не начинал, им уже
     * занимается онбординг. Повторно не слать чаще раза в неделю одному и тому же игроку
     * (lastQuestNudgeAt) — запрошено 2026-09-14, конкретный пункт из аудита вовлечённости. */
    @Scheduled(cron = "0 0 10 * * *")
    public void checkQuestGapNudge() {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime activeSince = now.minusDays(QUEST_NUDGE_ACTIVE_WITHIN_DAYS);
        LocalDateTime questGapCutoff = now.minusDays(QUEST_NUDGE_QUEST_GAP_DAYS);
        LocalDateTime resendCutoff = now.minusDays(QUEST_NUDGE_RESEND_AFTER_DAYS);
        for (AppUser user : userService.allRegisteredUsers()) {
            if (user.isBlocked()) continue;
            try {
                LocalDateTime lastQuest = user.getLastQuestTakenAt();
                if (lastQuest == null || lastQuest.isAfter(questGapCutoff)) continue;
                boolean activeRecently = (user.getLastBotActivityAt() != null && user.getLastBotActivityAt().isAfter(activeSince))
                        || (user.getLastMiniAppOpenAt() != null && user.getLastMiniAppOpenAt().isAfter(activeSince));
                if (!activeRecently) continue;
                if (user.getLastQuestNudgeAt() != null && user.getLastQuestNudgeAt().isAfter(resendCutoff)) continue;

                if (!notificationGate.tryAcquire(user, NudgeType.QUEST_GAP)) continue; // до отметки lastQuestNudgeAt - повтор завтра
                long daysSince = ChronoUnit.DAYS.between(lastQuest, now);
                user.setLastQuestNudgeAt(now);
                appUserRepository.save(user);
                eventPublisher.publishEvent(new ru.gamebot.platform.event.QuestGapNudgeEvent(this, user.getTelegramId(), daysSince));
            } catch (Exception e) {
                log.warn("Failed to process quest-gap nudge for user {}", user.getTelegramId(), e);
            }
        }
    }

    private static final int EGC_PASS_TEASER_MIN_QUESTS = 10;
    private static final int EGC_PASS_TEASER_MAX_PER_RUN = 50;

    /** Разовое сообщение про EGC Pass игроку, выполнившему 10+ квестов (решение владельца 2026-09-24): один раз на человека за всё
     * время, только активным недавно (заходил за последние 3 дня) и без пасса; вечером отдельным слотом, а не сразу после
     * сообщения о зачёте квеста (два сообщения подряд - спам). Через шлюз частоты (самый низкий приоритет), не больше 50 за прогон:
     * накопленная база игроков с 10+ квестами разойдётся по дням. */
    @Scheduled(cron = "0 0 15 * * *")
    public void checkEgcPassTeaser() {
        LocalDate today = LocalDate.now();
        List<AppUser> candidates = new java.util.ArrayList<>();
        for (AppUser user : userService.allRegisteredUsers()) {
            if (user.isBlocked() || user.getEgcPassTeaserSentAt() != null) continue;
            if (user.getCompletedQuests() < EGC_PASS_TEASER_MIN_QUESTS) continue;
            if (user.getLastActivityDate() == null || ChronoUnit.DAYS.between(user.getLastActivityDate(), today) > 3) continue;
            if (userService.isEgcPassActive(user)) continue;
            candidates.add(user);
        }
        candidates.sort(java.util.Comparator.comparing(AppUser::getLastActivityDate).reversed());
        int sent = 0;
        LocalDateTime now = LocalDateTime.now();
        for (AppUser user : candidates) {
            if (sent >= EGC_PASS_TEASER_MAX_PER_RUN) break;
            try {
                if (!notificationGate.tryAcquire(user, NudgeType.EGC_PASS_TEASER)) continue;
                user.setEgcPassTeaserSentAt(now);
                appUserRepository.save(user);
                eventPublisher.publishEvent(new ru.gamebot.platform.event.EgcPassTeaserEvent(this, user.getTelegramId(), user.getCompletedQuests()));
                sent++;
            } catch (Exception e) {
                log.warn("Failed to process EGC Pass teaser for user {}", user.getTelegramId(), e);
            }
        }
        if (sent > 0) log.info("EGC Pass teasers sent: {} (candidates: {})", sent, candidates.size());
    }

    private static final int SILENT_GAP_MIN_DAYS = 4;
    private static final int SILENT_GAP_MAX_DAYS = 13;
    /** Не больше стольких сообщений за прогон: при первом запуске накопленная база затихших (сотни игроков) разойдётся по дням,
     * а не уйдёт залпом; самые «свежие» (недавно ушедшие) получают первыми - у них больше шансов вернуться. */
    private static final int SILENT_GAP_MAX_PER_RUN = 100;

    /** Затихшим на 4-13 дней (дыра между «квесты не берёшь» и возвращением через 14 дн.): ОДНО сообщение на человека за всё время,
     * без EXC, и только если за это время реально появились новые квесты. Решение владельца 2026-09-24; идёт через шлюз частоты
     * (NotificationGateService), поэтому не накладывается на другие напоминания дня. */
    @Scheduled(cron = "0 0 12 * * *")
    public void checkSilentGap() {
        LocalDate today = LocalDate.now();
        List<AppUser> candidates = new java.util.ArrayList<>();
        for (AppUser user : userService.allRegisteredUsers()) {
            if (user.isBlocked() || user.getSilentGapNudgeSentAt() != null || user.getLastActivityDate() == null) continue;
            long daysSince = ChronoUnit.DAYS.between(user.getLastActivityDate(), today);
            if (daysSince >= SILENT_GAP_MIN_DAYS && daysSince <= SILENT_GAP_MAX_DAYS) candidates.add(user);
        }
        candidates.sort(java.util.Comparator.comparing(AppUser::getLastActivityDate).reversed());
        int sent = 0;
        LocalDateTime now = LocalDateTime.now();
        for (AppUser user : candidates) {
            if (sent >= SILENT_GAP_MAX_PER_RUN) break;
            try {
                long newQuests = questRepository.countActiveCreatedBetween(user.getLastActivityDate().atStartOfDay(), now);
                if (newQuests <= 0) continue; // нечего сообщить - флаг не тратим, проверим завтра
                if (!notificationGate.tryAcquire(user, NudgeType.SILENT_GAP)) continue;
                long daysSince = ChronoUnit.DAYS.between(user.getLastActivityDate(), today);
                user.setSilentGapNudgeSentAt(now);
                appUserRepository.save(user);
                eventPublisher.publishEvent(new ru.gamebot.platform.event.SilentGapNudgeEvent(this, user.getTelegramId(), newQuests, daysSince));
                sent++;
            } catch (Exception e) {
                log.warn("Failed to process silent-gap nudge for user {}", user.getTelegramId(), e);
            }
        }
        if (sent > 0) log.info("Silent-gap nudges sent: {} (candidates: {})", sent, candidates.size());
    }

    private static final int SECOND_QUEST_NUDGE_MIN_DAYS = 2;
    private static final long SECOND_QUEST_NUDGE_EXC = 150;

    /** Точечный пуш через 2-3 дня после первого квеста (аудит вовлечённости, 2026-09-14) — отдельная
     * от checkQuestGapNudge ниша: тот пункт про игроков, которые уже проходили квесты и внезапно
     * остановились, этот — конкретно про самый первый разрыв "первый квест был, второго нет",
     * не привязан к активности в боте/мини-аппе (в отличие от checkQuestGapNudge) — если игрок вообще
     * не заходил после первого квеста, его тем более стоит подтолкнуть бонусом. Разовое напоминание
     * (secondQuestNudgeSentAt) — не троттлинг с повтором, как у checkQuestGapNudge. */
    @Scheduled(cron = "0 0 11 * * *")
    public void checkSecondQuestNudge() {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime approvedBefore = now.minusDays(SECOND_QUEST_NUDGE_MIN_DAYS);
        for (AppUser user : userService.allRegisteredUsers()) {
            if (user.isBlocked()) continue;
            try {
                if (user.getCompletedQuests() != 1 || user.getSecondQuestNudgeSentAt() != null) continue;
                var firstApproved = questSubmissionRepository.findFirstByUserAndStatusOrderByUpdatedAtAsc(
                        user, SubmissionStatus.APPROVED);
                if (firstApproved.isEmpty() || firstApproved.get().getUpdatedAt().isAfter(approvedBefore)) continue;
                if (!notificationGate.tryAcquire(user, NudgeType.SECOND_QUEST)) continue; // до флага и выдачи EXC - повтор завтра

                user.setSecondQuestNudgeSentAt(now);
                userService.addReward(user, 0, SECOND_QUEST_NUDGE_EXC, ExcTransactionService.SECOND_QUEST_NUDGE,
                        "Напоминание про второй квест");
                eventPublisher.publishEvent(new ru.gamebot.platform.event.SecondQuestNudgeEvent(
                        this, user.getTelegramId(), SECOND_QUEST_NUDGE_EXC));
            } catch (Exception e) {
                log.warn("Failed to process second-quest nudge for user {}", user.getTelegramId(), e);
            }
        }
    }

    private static final int REFERRAL_INACTIVITY_DAYS = 14;

    // Друг молчит 14+ дней без одобренного квеста — приостанавливаем комиссию рефереру, уведомляем один раз
    @Scheduled(cron = "0 20 8 * * *")
    public void checkReferralFriendActivity() {
        LocalDateTime cutoff = LocalDateTime.now().minusDays(REFERRAL_INACTIVITY_DAYS);
        for (AppUser invited : appUserRepository.findAllByReferredByTelegramIdIsNotNullAndReferralActiveTrue()) {
            try {
                if (questSubmissionRepository.existsApprovedByUserSince(invited, cutoff)) continue;
                invited.setReferralActive(false);
                appUserRepository.save(invited);
                // Комиссия приостанавливается всегда, а сообщение об этом - в пределах общего лимита напоминаний
                AppUser referrer = appUserRepository.findByTelegramId(invited.getReferredByTelegramId()).orElse(null);
                if (referrer != null && !referrer.isBlocked() && notificationGate.tryAcquire(referrer, NudgeType.REFERRAL)) {
                    eventPublisher.publishEvent(new ru.gamebot.platform.event.ReferralFriendInactiveEvent(
                            this, invited.getReferredByTelegramId(), invited.getNickname()));
                }
            } catch (Exception e) {
                log.warn("Failed to check referral activity for user {}", invited.getTelegramId(), e);
            }
        }
    }

    private void notifyExpired(List<Object[]> rows, int windowHours) {
        for (Object[] row : rows) {
            try {
                Long telegramId = (Long) row[0];
                String gameName = (String) row[1];
                String questTitle = (String) row[2];
                // Лимит частоты: окно проверки скользящее (5 минут), отклонённое «кулдаун снят» не повторяется - устареет
                AppUser target = appUserRepository.findByTelegramId(telegramId).orElse(null);
                if (target == null) continue;
                // Общий кулдаун игры от другого квеста мог ещё идти (заявка #240): тогда «кулдаун снят» - неправда, пропускаем
                // (до лимита частоты, чтобы не тратить окно); игрок получит повторное напоминание, когда квест действительно освободится
                Quest expiredQuest = questRepository.findFirstByTitleAndGameName(questTitle, gameName).orElse(null);
                // Окно этого прохода подходит только тем, у кого кулдаун на этот квест именно столько часов; квест не нашёлся - по старому правилу 24 ч
                // 19.11.2026 (жалоба игрока 7646226814): квест мог выйти из игры при смене пачки или быть выключен - «снова доступен» про него неправда
                if (expiredQuest == null || !expiredQuest.isActive()) continue;
                if (questService.cooldownHoursFor(target, expiredQuest) != windowHours) continue;
                if (expiredQuest != null && !questService.isCooldownFree(target, expiredQuest)) continue;
                if (!notificationGate.tryAcquire(target, NudgeType.COOLDOWN_EXPIRED)) continue;
                eventPublisher.publishEvent(new CooldownExpiredEvent(this, telegramId, gameName, questTitle));
            } catch (Exception e) {
                log.warn("Failed to send cooldown notification to user {}", row[0], e);
            }
        }
    }
}
