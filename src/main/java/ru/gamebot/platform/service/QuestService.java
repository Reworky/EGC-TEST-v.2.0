package ru.gamebot.platform.service;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.gamebot.platform.domain.enums.BrawlVerifyType;
import ru.gamebot.platform.domain.enums.RejectionReasonCode;
import ru.gamebot.platform.domain.enums.SubmissionStatus;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.model.Quest;
import ru.gamebot.platform.domain.model.QuestSubmission;
import ru.gamebot.platform.domain.model.Season;
import ru.gamebot.platform.domain.repository.AppUserRepository;
import ru.gamebot.platform.domain.repository.GameCatalogRepository;
import ru.gamebot.platform.domain.repository.QuestRepository;
import ru.gamebot.platform.domain.repository.QuestSubmissionRepository;

@Slf4j
@Service
@RequiredArgsConstructor
public class QuestService {

    private static final int WEEKLY_QUEST_TYPE_LIMIT = 3;
    private static final int COOLDOWN_HOURS = 24;

    // Новичковый темп (2026-09-09): жёсткие антифрод-лимиты рассчитаны против опытных
    // фермеров/мультиаккаунтов, но на практике сильнее всего бьют по новичку на 2-3-м квесте —
    // ровно там, где он должен "зацепиться" за проект (обратная связь от игроков: "долго
    // качаться", "долго ждать вторую выплату"). Пока у игрока меньше ONBOARDING_QUEST_THRESHOLD
    // одобренных квестов — лимиты смягчены; размер награды не трогаем, это только про темп.
    public static final int ONBOARDING_QUEST_THRESHOLD = 5;
    private static final int ONBOARDING_TAKE_COOLDOWN_MINUTES = 15;
    private static final int ONBOARDING_SAME_QUEST_COOLDOWN_HOURS = 4;
    private static final int ONBOARDING_WEEKLY_QUEST_TYPE_LIMIT = 5;

    private static boolean isOnboarding(AppUser user) {
        return user.getCompletedQuests() < ONBOARDING_QUEST_THRESHOLD;
    }

    /** Порог "квестов одного типа в неделю" до срабатывания diminishing returns (-50%) — единая
     * точка, используется и в computeReward (сам расчёт), и в GamePlatformBot (предупреждение
     * сразу после взятия квеста) — раньше расходились: там было зашито "3" безусловно. */
    public static int weeklyQuestTypeLimit(AppUser user) {
        return isOnboarding(user) ? ONBOARDING_WEEKLY_QUEST_TYPE_LIMIT : WEEKLY_QUEST_TYPE_LIMIT;
    }

    // UGC — короче обычного 24ч кулдауна на повтор одного и того же квеста (2026-09-11, по просьбе
    // пользователя): цель — максимально вовлечь в съёмку роликов про клуб, не открывая при этом лазейку
    // для фарма через накрутку просмотров (полное снятие кулдауна создавало бы именно такой риск).
    private static final int UGC_SAME_QUEST_COOLDOWN_HOURS = 12;

    /** 20.12.2026 (владелец): «фарм без стен» - без слотов, лимита «1 квест в час», кулдауна по игре и недельного снижения награды; на повтор того же квеста остаётся короткий кулдаун ({@link #FARM_SAME_QUEST_COOLDOWN_HOURS}).
     *  Выключатель: app_settings 'farm.nowalls' = false возвращает прежние лимиты. */
    public boolean farmNoWalls() {
        return !appSettingRepository.findById("farm.nowalls")
                .map(x -> "false".equalsIgnoreCase(String.valueOf(x.getValue()).trim()))
                .orElse(false);
    }

    private static final int FARM_SAME_QUEST_COOLDOWN_MINUTES = 30; // 21.12.2026 (владелец): повтор квеста с проверкой модератором в «фарме без стен» через 30 минут (было 2 ч); автопроверяемые - без паузы

    /** Множитель XP за игровые квесты в режиме «без стен» (20.12.2026, владелец): без пауз и слотов XP копится в разы быстрее,
     *  поэтому ранги замедляем. Настройка farm.xp.factor (0.01-1), по умолчанию 0.33; на спонсорские и UGC-квесты не действует,
     *  накопленный XP не пересчитывается. */
    public static final String XP_FACTOR_KEY = "farm.xp.factor";
    public static final double XP_FACTOR_DEFAULT = 0.33;

    public double farmXpFactor() {
        return appSettingRepository.findById(XP_FACTOR_KEY).map(x -> {
            try {
                double v = Double.parseDouble(String.valueOf(x.getValue()).trim().replace(',', '.'));
                return Math.min(1.0, Math.max(0.01, v));
            } catch (Exception e) {
                return XP_FACTOR_DEFAULT;
            }
        }).orElse(XP_FACTOR_DEFAULT);
    }

    /** XP за квест после множителя: то, что игрок реально получит (и видит в карточке). */
    public long scaledXp(Quest quest) {
        long base = quest.getRewardXp();
        if (base <= 0 || quest.isSponsored() || "UGC".equalsIgnoreCase(quest.getGameName()) || !farmNoWalls()) return base;
        return Math.max(1, Math.round(base * farmXpFactor()));
    }

    /** Кулдаун на повтор того же квеста в минутах: в «фарме без стен» 30, иначе часы * 60. */
    private int cooldownMinutes(Quest quest, AppUser user) {
        if (!"UGC".equalsIgnoreCase(quest.getGameName()) && farmNoWalls()) {
            return isStatsVerified(quest) ? 0 : FARM_SAME_QUEST_COOLDOWN_MINUTES;
        }
        return cooldownHours(quest, user) * 60;
    }

    /** Квест проверяется автоматически по статистике игры (Brawl/Clash/Royale/Dota/CS2/PUBG): засчитываются только новые матчи, повторить одно и то же нельзя. */
    private static boolean isStatsVerified(Quest quest) {
        return quest.getBrawlVerifyType() != null || quest.getClashVerifyType() != null || quest.getClashRoyaleVerifyType() != null
                || quest.getDotaVerifyType() != null || quest.getCs2VerifyType() != null || quest.getPubgVerifyType() != null;
    }

    private int cooldownHours(Quest quest, AppUser user) {
        if (isOnboarding(user)) {
            return ONBOARDING_SAME_QUEST_COOLDOWN_HOURS;
        }
        if ("UGC".equalsIgnoreCase(quest.getGameName())) {
            return UGC_SAME_QUEST_COOLDOWN_HOURS;
        }
        // Раньше "Сложные" квесты держали отдельный 336ч (14 дней) кулдаун — но категории
        // Лёгкие/Средние/Сложные нигде не отображаются игроку уже ни у одной игры (все переведены
        // на FLAT), так что это поле осталось только в БД как неотображаемый остаток. 336ч молча
        // всплывал у ~23 квестов по всем играм без единой видимой причины (жалоба игрока
        // 2026-09-17: "308 часов? Кулдаун корректный?"). Единый кулдаун для всех — как и для
        // остальных 90%+ квестов, которые давно на этой логике.
        return COOLDOWN_HOURS;
    }
    /** Реальный кулдаун на повтор квеста для игрока в часах (4 у новичка, 12 у UGC, иначе 24) - для уведомления «кулдаун снят» в нужный момент. */
    public int cooldownHoursFor(AppUser user, Quest quest) {
        return cooldownMinutes(quest, user) / 60;
    }

    private static final int REFERRAL_BONUS_PERCENT = 10;
    /** Подписчик EGC Pass получает с квестов приглашённых друзей 12% вместо 10% (04.10.2026). */
    public static final int REFERRAL_BONUS_PERCENT_PASS = 12;

    // Жёсткий кулдаун на отправку отчёта убран по решению пользователя (2026-07-11) — throughput и так
    // ограничен часовым кулдауном на взятие, лимитом слотов, 24ч на повтор того же квеста и diminishing returns.
    // Вместо блокировки — мягкий антифрод-флаг: отчёт отправлен быстрее этого порога после взятия квеста.
    private static final int SUBMIT_FLAG_THRESHOLD_MINUTES = 30;

    // Минимальный срок квеста в днях — гарантирует, что у игрока в принципе есть окно на выполнение,
    // а не квест с дедлайном в тот же день.
    private static final int DURATION_BUFFER_DAYS = 1;

    private final QuestRepository questRepository;
    private final QuestSubmissionRepository questSubmissionRepository;
    private final ru.gamebot.platform.domain.repository.PartnerHoldRepository partnerHoldRepository;
    private final AppUserRepository appUserRepository;
    private final GameCatalogRepository gameCatalogRepository;
    private final UserService userService;
    private final HealthRatioService healthRatioService;
    private final SinkShopService sinkShopService;
    private final QuestRewardBoostService questRewardBoostService;
    private final ru.gamebot.platform.domain.repository.AppSettingRepository appSettingRepository;
    private final WithdrawBudgetService withdrawBudgetService;
    private final SeasonService seasonService;
    private final SponsorService sponsorService;
    private final ApplicationEventPublisher eventPublisher;
    private final WheelService wheelService;
    private final SeasonalEventService seasonalEventService;
    private final SponsorBalanceService sponsorBalanceService;
    private final ExcTransactionService sponsorExcTx;
    private final UgcPilotService ugcPilotService;

    public List<Quest> findActiveQuests() {
        return questRepository.findAllByActiveTrueOrderByCreatedAtDesc().stream()
                .filter(seasonalEventService::isQuestAvailable)
                .filter(quest -> !ForeignGames.isForeign(quest))   // показываются только отдельно, игрокам из разрешённых стран
                .toList();
    }

    public List<Quest> findActiveSponsored() {
        return findActiveQuests().stream().filter(q -> q.isSponsored() || q.isExternalAutoApprove()).toList();
    }

    public List<Quest> findActiveUgc() {
        return findActiveQuests().stream()
                .filter(q -> !q.isSponsored() && "UGC".equalsIgnoreCase(q.getGameName()))
                .toList();
    }

    public List<Quest> findActiveSponsoredAndUgc() {
        return findActiveQuests().stream()
                .filter(q -> q.isSponsored() || "UGC".equalsIgnoreCase(q.getGameName()))
                .toList();
    }

    public List<Quest> findActiveQuestsForUser(boolean isCouncilMember, boolean hasSeasonPass) {
        return findActiveQuests().stream()
                .filter(q -> !q.isCouncilOnly() || isCouncilMember)
                .filter(q -> !q.isSeasonOnly() || hasSeasonPass)
                .toList();
    }

    public List<Quest> findActiveCouncilQuests() {
        return findActiveQuests().stream()
                .filter(Quest::isCouncilOnly)
                .toList();
    }

    public List<String> findActiveGameNames() {
        return findActiveQuests().stream()
                .filter(q -> !q.isSponsored() && !q.isExternalAutoApprove() && q.getSponsorId() == null && !"UGC".equalsIgnoreCase(q.getGameName()))
                .map(Quest::getGameName)
                .filter(name -> name != null && !name.isBlank() && isValidGameName(name))
                .distinct()
                .sorted(String.CASE_INSENSITIVE_ORDER)
                .toList();
    }

    /** Игра с самым частым выполнением квестов за 7 дней среди тех, где сейчас есть активные квесты (для напоминаний новичку:
     * «сейчас чаще всего берут»). Пусто, если по активным играм за неделю нет ни одного зачёта. */
    public Optional<String> mostPopularActiveGame() {
        List<String> active = findActiveGameNames();
        if (active.isEmpty()) return Optional.empty();
        LocalDateTime now = LocalDateTime.now();
        String best = null;
        long bestCount = 0;
        for (Object[] row : questSubmissionRepository.countApprovedByGameBetween(now.minusDays(7), now)) {
            String game = (String) row[0];
            long count = ((Number) row[1]).longValue();
            if (count > bestCount && active.stream().anyMatch(g -> g.equalsIgnoreCase(game))) {
                best = active.stream().filter(g -> g.equalsIgnoreCase(game)).findFirst().orElse(null);
                bestCount = count;
            }
        }
        return Optional.ofNullable(best);
    }

    /** Жанр игры — статическая карта: в проекте нет отдельного поля жанра у Quest/игры, а сами жанры
     *  общеизвестны и меняются редко, заводить под это поле в БД избыточно. Используется только для
     *  сортировки списка игр по интересам профиля (см. sortGamesByInterest) — на выдачу квестов и
     *  награды не влияет. Ключи — те же display-значения, что в GamePlatformBot.INTEREST_OPTIONS/
     *  interestsCsv. Перенесено сюда из GamePlatformBot 2026-09-14, чтобы Mini App API (QuestController)
     *  мог применять ту же сортировку, что и бот, а не дублировать карту в двух местах. */
    private static final java.util.Map<String, String> GAME_GENRE = new java.util.LinkedHashMap<>();
    static {
        GAME_GENRE.put("CS2", "FPS");
        GAME_GENRE.put("PUBG PC", "FPS");
        GAME_GENRE.put("PUBG Mobile", "FPS");
        GAME_GENRE.put("Dota 2", "Стратегии");
        GAME_GENRE.put("Mobile Legends: Bang Bang", "Стратегии");
        GAME_GENRE.put("Clash Royale", "Стратегии");
        GAME_GENRE.put("Clash of Clans", "Стратегии");
        GAME_GENRE.put("World of Warships", "Стратегии");
        GAME_GENRE.put("Brawl Stars", "Казуальные");
        GAME_GENRE.put("EA FC 26", "Спорт");
        GAME_GENRE.put("Grim Soul: Dark Survival RPG", "RPG");
    }

    /** Сегментация по интересам (аудит вовлечённости, 2026-09-14): игры, чей жанр входит в интересы
     *  игрока (профиль → жанры, user.interestsCsv), поднимаются в начало списка. Сортировка стабильна —
     *  относительный порядок внутри "подходит"/"не подходит" не меняется. Без интересов в профиле —
     *  порядок как был. Общая для бота (sendGamingQuestGames) и Mini App API (QuestController.games). */
    /** 20.12.2026 (владелец): в общем списке игр первыми идут CS2, Dota 2, PUBG PC, PUBG Mobile, Brawl Stars (именно в таком порядке), остальные ниже. */
    private static final List<String> GAME_PRIORITY = List.of("CS2", "Dota 2", "PUBG PC", "PUBG Mobile", "Brawl Stars");

    public List<String> applyGamePriority(List<String> games) {
        return games.stream().sorted(Comparator.comparingInt(g -> {
            for (int i = 0; i < GAME_PRIORITY.size(); i++) if (GAME_PRIORITY.get(i).equalsIgnoreCase(g)) return i;
            return GAME_PRIORITY.size();
        })).toList();
    }

    public List<String> sortGamesByInterest(AppUser user, List<String> games) {
        return applyGamePriority(sortGamesByInterestOnly(user, games));
    }

    private List<String> sortGamesByInterestOnly(AppUser user, List<String> games) {
        String csv = user.getInterestsCsv();
        if (csv == null || csv.isBlank()) {
            return games;
        }
        java.util.Set<String> interests = java.util.Arrays.stream(csv.split(","))
                .map(String::trim)
                .filter(s -> !s.isBlank())
                .collect(java.util.stream.Collectors.toSet());
        return games.stream()
                .sorted(Comparator.comparingInt(g -> interests.contains(GAME_GENRE.get(g)) ? 0 : 1))
                .toList();
    }

    public List<String> findAllGameNames() {
        return questRepository.findAll().stream()
                .filter(q -> !q.isSponsored() && q.getSponsorId() == null && !"UGC".equalsIgnoreCase(q.getGameName()))
                .map(Quest::getGameName)
                .filter(name -> name != null && !name.isBlank() && isValidGameName(name))
                .distinct()
                .sorted(String.CASE_INSENSITIVE_ORDER)
                .toList();
    }

    private static boolean isValidGameName(String name) {
        // "/" вплотную к символам - похоже на ссылку (site.com/x); "NFT / THE SOPRANOS" с пробелами вокруг - обычное название
        return !name.contains("://") && !name.contains("t.me") && !name.matches(".*\\S/\\S.*");
    }

    public long countActiveByGameName(String gameName) {
        return questRepository.countByGameNameIgnoreCaseAndActiveTrue(gameName);
    }

    public List<Quest> findByCategory(String category) {
        return findActiveQuests().stream()
                .filter(quest -> sameCategory(quest.getCategory(), category))
                .toList();
    }

    public List<Quest> findActiveByGameNameAndCategory(String gameName, String category) {
        return findActiveByGameName(gameName).stream()
                .filter(quest -> sameCategory(quest.getCategory(), category))
                .toList();
    }

    /** Активные квесты игры, включая спонсорские (банковские квесты помечены sponsored): для экрана «Выбрать банк». */
    public List<Quest> findActiveByGameNameAnySponsor(String gameName) {
        return findActiveQuests().stream()
                .filter(quest -> sameGame(quest.getGameName(), gameName))
                .sorted(Comparator.comparing(Quest::getCreatedAt, Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
    }

    public List<Quest> findActiveByGameName(String gameName) {
        return findActiveQuests().stream()
                .filter(quest -> sameGame(quest.getGameName(), gameName))
                .filter(q -> !q.isSponsored() && q.getSponsorId() == null)
                .sorted(Comparator.comparing(Quest::getCreatedAt, Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
    }

    /** Подбирает 1 квест "для тебя" — по игре последнего взятого квеста (любой статус, самый свежий
     * отчёт), либо из всего активного пула, если истории ещё нет. Исключает то, что сейчас нельзя
     * реально взять: уже открытый отчёт (DRAFT/PENDING) или активный кулдаун после одобрения.
     * Предпочитает сложность "Средние", если такие есть среди подходящих — не самое лёгкое (мало
     * ценности) и не самое сложное (отпугнёт при случайном заходе). Введено 2026-09-14 (аудит
     * вовлечённости, "персонализированный показ квестов при заходе"). interestsCsv не используется —
     * там жанры (FPS/RPG/...), а не названия игр, без отдельного маппинга сопоставить их с Quest.gameName
     * нельзя. */
    public Optional<Quest> findByTitleAndGameName(String title, String gameName) {
        return questRepository.findFirstByTitleAndGameName(title, gameName);
    }

    /** Стартовый квест для первого входа (онбординг v2, 2026-10-10): первое название из списка по приоритету,
     *  которое СЕЙЧАС можно взять. Квесты ротируются сезонами (Сезон А/Б), поэтому в настройке лежит список
     *  названий обоих сезонов, а не один квест. Не берём спонсорские/внешние и закрытые для совета/сезонного
     *  пропуска - стартовый квест должен быть доступен любому новичку. Пусто - стартового квеста нет
     *  (вызывающий код показывает обычный список). */
    public Optional<Quest> findStarterQuest(String gameName, List<String> titlesByPriority) {
        for (String title : titlesByPriority) {
            Optional<Quest> found = questRepository.findFirstByTitleAndGameName(title.trim(), gameName)
                    .filter(Quest::isActive)
                    .filter(q -> !q.isSponsored() && !q.isExternalAutoApprove() && q.getSponsorId() == null)
                    .filter(q -> !q.isCouncilOnly() && !q.isSeasonOnly());
            if (found.isPresent()) {
                return found;
            }
        }
        return Optional.empty();
    }

    /** Запасной стартовый квест, когда ни одного из списка onboarding.starter.* нет среди активных (смена пачки/сезона):
     *  самый «дешёвый» по награде (награды у нас выставлены по усилию) активный квест игры с автопроверкой, без партнёра/спонсора/внешних офферов. */
    public Optional<Quest> findStarterFallback(String gameName) {
        return findActiveByGameName(gameName).stream()
                .filter(q -> !q.isExternalAutoApprove() && !q.isCouncilOnly() && !q.isSeasonOnly() && !q.isBrawlRequireTeam() && q.getEventCode() == null)
                .filter(q -> q.getBrawlVerifyType() != null || q.getClashVerifyType() != null || q.getClashRoyaleVerifyType() != null
                        || q.getDotaVerifyType() != null || q.getCs2VerifyType() != null || q.getPubgVerifyType() != null)
                .min(Comparator.comparingLong(Quest::getRewardCoins).thenComparing(Quest::getId));
    }

    public Optional<Quest> recommendQuest(AppUser user) {
        List<QuestSubmission> history = questSubmissionRepository.findAllByUserOrderByCreatedAtDesc(user);
        String preferredGame = history.isEmpty() ? null : history.get(0).getQuest().getGameName();

        List<Quest> eligible = preferredGame != null ? eligibleForRecommendation(user, findActiveByGameName(preferredGame)) : List.of();
        if (eligible.isEmpty()) {
            eligible = eligibleForRecommendation(user, findActiveQuests());
        }
        if (eligible.isEmpty()) return Optional.empty();

        List<Quest> medium = eligible.stream().filter(q -> "Средние".equals(q.getCategory())).toList();
        List<Quest> pool = medium.isEmpty() ? eligible : medium;
        return Optional.of(pool.get(java.util.concurrent.ThreadLocalRandom.current().nextInt(pool.size())));
    }

    private List<Quest> eligibleForRecommendation(AppUser user, List<Quest> candidates) {
        return candidates.stream()
                .filter(q -> !q.isSponsored() && !q.isExternalAutoApprove())
                .filter(q -> {
                    QuestSubmission latest = getLatestSubmission(user, q);
                    boolean inProgress = latest != null
                            && (latest.getStatus() == SubmissionStatus.DRAFT || latest.getStatus() == SubmissionStatus.PENDING);
                    return !inProgress && !isSameQuestCooldownActive(user, q);
                })
                .toList();
    }

    public List<Quest> findAllByGameName(String gameName) {
        return questRepository.findAll().stream()
                .filter(quest -> sameGame(quest.getGameName(), gameName))
                .filter(q -> !q.isSponsored() && q.getSponsorId() == null && !"UGC".equalsIgnoreCase(q.getGameName()))
                .sorted(Comparator.comparing(Quest::getCreatedAt, Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
    }

    public List<Quest> findAllByGameNameAndCategory(String gameName, String category) {
        return findAllByGameName(gameName).stream()
                .filter(quest -> sameCategory(quest.getCategory(), category))
                .toList();
    }

    public List<Quest> findAllSponsored() {
        return questRepository.findAll().stream()
                .filter(q -> q.isSponsored() || q.isExternalAutoApprove())
                .sorted(Comparator.comparing(Quest::getCreatedAt, Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
    }

    public List<Quest> findAllUgc() {
        return questRepository.findAll().stream()
                .filter(q -> !q.isSponsored() && "UGC".equalsIgnoreCase(q.getGameName()))
                .sorted(Comparator.comparing(Quest::getCreatedAt, Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
    }

    public List<Quest> findAll() {
        return questRepository.findAll();
    }

    public long countActive() {
        return findActiveQuests().size();
    }

    public Quest getQuest(Long questId) {
        return questRepository.findById(questId)
                .orElseThrow(() -> new IllegalArgumentException("Квест не найден."));
    }

    @Transactional
    public Quest createQuest(Quest quest) {
        quest.setCreatedAt(LocalDateTime.now());
        quest.setActive(true);
        if (quest.getSponsorId() != null) {
            quest.setSponsored(true);
        }
        // Safety net: срок должен покрывать минимальный кулдаун сдачи отчёта для категории,
        // иначе дедлайн наступит раньше, чем откроется возможность отправить отчёт.
        int minDays = minDurationDaysForCategory(quest.getCategory());
        if (quest.getDurationDays() < minDays) {
            quest.setDurationDays(minDays);
            quest.setDurationText(minDays + (minDays == 1 ? " день" : minDays < 5 ? " дня" : " дней"));
        }
        return questRepository.save(quest);
    }

    @Transactional
    public Quest save(Quest quest) {
        return questRepository.save(quest);
    }

    @Transactional
    public int applyFlatRewardsToGame(String gameName, long xp, long exc) {
        List<Quest> quests = questRepository.findAllByGameNameIgnoreCase(gameName);
        for (Quest q : quests) {
            q.setRewardXp(xp);
            q.setRewardCoins(exc);
        }
        questRepository.saveAll(quests);
        return quests.size();
    }

    /**
     * Минимальный срок квеста в днях. Раньше зависел от категории (кулдаун сдачи отчёта в часах),
     * но с переходом на мягкий антифрод-флаг вместо блокировки стал единым для всех категорий.
     */
    public int minDurationDaysForCategory(String category) {
        return DURATION_BUFFER_DAYS;
    }

    /**
     * При смене категории квеста продлевает срок (и все активные заявки по нему) так,
     * чтобы дедлайн не наступал раньше минимального кулдауна сдачи отчёта новой категории.
     * Возвращает новый срок в днях, если было продление, иначе 0.
     */
    @Transactional
    public int ensureDurationCoversCategory(Quest quest, String newCategory) {
        int minDays = minDurationDaysForCategory(newCategory);
        if (quest.getDurationDays() >= minDays) {
            return 0;
        }
        int extraDays = minDays - quest.getDurationDays();
        quest.setDurationDays(minDays);
        quest.setDurationText(minDays + (minDays == 1 ? " день" : minDays < 5 ? " дня" : " дней"));
        questRepository.save(quest);

        for (QuestSubmission submission : questSubmissionRepository.findActiveByQuest(quest)) {
            if (submission.getExpiresAt() != null) {
                submission.setExpiresAt(submission.getExpiresAt().plusDays(extraDays));
                questSubmissionRepository.save(submission);
            }
        }
        return minDays;
    }

    public QuestSubmission getLatestSubmission(AppUser user, Quest quest) {
        return questSubmissionRepository.findTopByUserAndQuestOrderByCreatedAtDesc(user, quest).orElse(null);
    }

    /** Последняя заявка игрока по каждому квесту из списка - одним запросом вместо запроса на каждый квест. Ключ - id квеста; квестов без заявок в карте нет. */
    public java.util.Map<Long, QuestSubmission> getLatestSubmissions(AppUser user, java.util.Collection<Quest> quests) {
        java.util.Map<Long, QuestSubmission> latest = new java.util.HashMap<>();
        if (user == null || quests == null || quests.isEmpty()) return latest;
        for (QuestSubmission s : questSubmissionRepository.findByUserAndQuestInOrderByCreatedAtDesc(user, quests)) {
            latest.putIfAbsent(s.getQuest().getId(), s);
        }
        return latest;
    }

    public boolean isSameQuestCooldownActive(AppUser user, Quest quest) {
        Optional<LocalDateTime> lastApproved = questSubmissionRepository
                .findLastApprovedDateByUserAndQuest(user, quest);
        if (lastApproved.isPresent() && LocalDateTime.now().isBefore(lastApproved.get().plusMinutes(cooldownMinutes(quest, user)))) {
            return true;
        }
        if (farmNoWalls() && isStatsVerified(quest)) return false; // 21.12.2026: у автопроверяемых квестов в фарме лимитов нет совсем
        // Fix 5: cancelled submissions also block retake for 1h to prevent cancel-retake abuse
        Optional<QuestSubmission> lastCancelled = questSubmissionRepository
                .findTopByUserAndQuestOrderByCreatedAtDesc(user, quest);
        if (lastCancelled.isPresent() && lastCancelled.get().getStatus() == SubmissionStatus.CANCELLED) {
            LocalDateTime cancelledAt = lastCancelled.get().getUpdatedAt();
            if (cancelledAt != null && LocalDateTime.now().isBefore(cancelledAt.plusHours(1))) {
                return true;
            }
        }
        return false;
    }

    public boolean isCooldownActive(AppUser user, Quest quest) {
        // UGC-квесты (Stories/TikTok/Shorts/Reels) намеренно не делят общий кулдаун между собой —
        // публикация в нескольких соцсетях в один день это нормальное поведение реального создателя
        // контента, не фарм (2026-09-11). Ограничение остаётся только на повтор ТОГО ЖЕ квеста
        // (см. isSameQuestCooldownActive/cooldownHours).
        if ("UGC".equalsIgnoreCase(quest.getGameName()) || farmNoWalls()) {
            return false;
        }
        Optional<LocalDateTime> lastApproved = questSubmissionRepository
                .findLastApprovedDateByUserAndGameAndCategory(user, quest.getGameName(), quest.getCategory());
        return lastApproved.isPresent()
                && LocalDateTime.now().isBefore(lastApproved.get().plusMinutes(cooldownMinutes(quest, user)));
    }

    /** Есть ли у игрока сейчас хоть один квест с активным кулдауном (повтор того же квеста или общий кулдаун игры). Квесты «без стен»,
     *  спонсорские и внешние кулдаунов не имеют. Нужен, чтобы не продавать снятие кулдауна, которое нечему снимать. */
    @Transactional(readOnly = true)
    public boolean hasAnyActiveCooldown(AppUser user) {
        LocalDateTime since = LocalDateTime.now().minusDays(15);
        java.util.Set<Long> seen = new java.util.HashSet<>();
        int checked = 0;
        for (QuestSubmission s : questSubmissionRepository.findAllByUserOrderByCreatedAtDesc(user)) {
            if (checked++ > 120 || (s.getCreatedAt() != null && s.getCreatedAt().isBefore(since))) break;
            if (s.getStatus() != SubmissionStatus.APPROVED) continue;
            Quest q = s.getQuest();
            if (q == null || q.isSponsored() || q.isExternalAutoApprove() || q.isRepeatableNoCooldownEligible()) continue;
            if (!seen.add(q.getId())) continue;
            if (isSameQuestCooldownActive(user, q) || isCooldownActive(user, q)) return true;
        }
        return false;
    }

    /** Покупка снятия кулдауна с проверкой, что снимать есть что (жалоба игрока 05.10.2026: купил, а применять было не к чему, и кнопка осталась серой). */
    @Transactional
    public void purchaseCooldownRemoval(AppUser user) {
        if (user.getCooldownBypassGame() == null && !hasAnyActiveCooldown(user)) {
            throw new IllegalArgumentException("Сейчас ни на одном вашем квесте нет кулдауна, снимать нечего. "
                    + "Купите снятие, когда увидите кулдаун на карточке квеста (у квестов «без стен» кулдауна нет).");
        }
        sinkShopService.purchaseCooldownRemoval(user);
    }

    /** Свободен ли квест от кулдаунов прямо сейчас: и повтор ТОГО ЖЕ квеста, и общий кулдаун игры (последний одобренный квест этой
     *  игры, любой). Нужен уведомлениям «кулдаун снят»: они считают срок по одному квесту, а игровой кулдаун от другого квеста той же
     *  игры мог ещё идти (заявка поддержки #240: пришло «кулдаун давно снят», а в списке «ещё 14 часов»). Не учитывает часовой лимит
     *  «1 квест в час», занятые слоты и купленное снятие кулдауна. */
    public boolean isCooldownFree(AppUser user, Quest quest) {
        return !isSameQuestCooldownActive(user, quest) && !isCooldownActive(user, quest);
    }

    /** Точный остаток кулдауна в минутах, округлённый вверх (0 = нет кулдауна): берётся более поздний из кулдауна ЭТОГО квеста и общего кулдауна игры,
     *  чтобы игрок увидел время, когда квест реально станет доступен (заявка поддержки #242: «сделайте точное время до снятия кулдауна»). */
    public long getCooldownMinutesLeft(AppUser user, Quest quest) {
        int cd = cooldownMinutes(quest, user);
        LocalDateTime now = LocalDateTime.now();
        long best = 0;
        Optional<LocalDateTime> lastApproved = questSubmissionRepository.findLastApprovedDateByUserAndQuest(user, quest);
        if (lastApproved.isPresent() && now.isBefore(lastApproved.get().plusMinutes(cd))) {
            best = Math.max(best, (java.time.temporal.ChronoUnit.SECONDS.between(now, lastApproved.get().plusMinutes(cd)) + 59) / 60);
        }
        Optional<LocalDateTime> lastGame = farmNoWalls() ? Optional.empty() : questSubmissionRepository
                .findLastApprovedDateByUserAndGameAndCategory(user, quest.getGameName(), quest.getCategory());
        if (lastGame.isPresent() && now.isBefore(lastGame.get().plusMinutes(cd))) {
            best = Math.max(best, (java.time.temporal.ChronoUnit.SECONDS.between(now, lastGame.get().plusMinutes(cd)) + 59) / 60);
        }
        return best;
    }

    /** Возвращает сколько часов осталось до снятия кулдауна (0 = нет кулдауна) */
    public long getCooldownHoursLeft(AppUser user, Quest quest) {
        Optional<LocalDateTime> lastApproved = questSubmissionRepository
                .findLastApprovedDateByUserAndQuest(user, quest);
        int cd = cooldownMinutes(quest, user);
        if (lastApproved.isPresent()) {
            LocalDateTime until = lastApproved.get().plusMinutes(cd);
            if (LocalDateTime.now().isBefore(until)) {
                // Округляем ВВЕРХ (не ChronoUnit.HOURS.between — оно отбрасывает остаток часа и
                // может занизить показанное время ожидания, особенно заметно на коротких окнах
                // новичкового темпа). Игрок не должен вернуться раньше, чем кулдаун реально снят.
                long minutesUntil = java.time.temporal.ChronoUnit.MINUTES.between(LocalDateTime.now(), until);
                return Math.max(1, (minutesUntil + 59) / 60);
            }
        }
        Optional<LocalDateTime> lastGame = questSubmissionRepository
                .findLastApprovedDateByUserAndGameAndCategory(user, quest.getGameName(), quest.getCategory());
        if (lastGame.isPresent()) {
            LocalDateTime until = lastGame.get().plusMinutes(cd);
            if (LocalDateTime.now().isBefore(until)) {
                // Округляем ВВЕРХ (не ChronoUnit.HOURS.between — оно отбрасывает остаток часа и
                // может занизить показанное время ожидания, особенно заметно на коротких окнах
                // новичкового темпа). Игрок не должен вернуться раньше, чем кулдаун реально снят.
                long minutesUntil = java.time.temporal.ChronoUnit.MINUTES.between(LocalDateTime.now(), until);
                return Math.max(1, (minutesUntil + 59) / 60);
            }
        }
        return 0;
    }

    /** Статус квеста для списка (см. sendQuestList в GamePlatformBot) — read-only, не выполняет никаких
     *  действий (в отличие от takeQuestChecked). До этого игрок мог узнать, что квест сейчас нельзя
     *  взять (и почему), только открыв карточку каждого квеста по одному — жалоба игрока 2026-09-17:
     *  после перехода игры на FLAT-режим все квесты в куче, непонятно, какие сейчас недоступны и от
     *  чего это зависит (раньше категории Лёгкие/Средние/Сложные визуально это показывали). */
    public enum QuestListState { AVAILABLE, IN_PROGRESS, BLOCKED }

    public QuestListState previewListState(AppUser user, Quest quest, long activeSlots, long maxSlots) {
        QuestSubmission latest = getLatestSubmission(user, quest);
        boolean latestExpired = latest != null && isExpired(latest);
        boolean hasActiveSubmission = latest != null
                && latest.getStatus() != SubmissionStatus.CANCELLED
                && latest.getStatus() != SubmissionStatus.APPROVED
                && !latestExpired;
        if (hasActiveSubmission) {
            return QuestListState.IN_PROGRESS;
        }
        // Спонсорские/внешние авто-квесты/repeatableNoCooldownEligible не участвуют в слотах и
        // кулдаунах (см. takeQuestChecked) — для них статус всегда "доступен".
        if (quest.isSponsored() || quest.isExternalAutoApprove() || quest.isRepeatableNoCooldownEligible() || isUgcQuest(quest)) {
            return QuestListState.AVAILABLE;
        }
        // Купленное снятие кулдауна открывает квест с кулдауном: оно списывается на самом взятии (takeQuestChecked).
        boolean cooldownBlocks = getCooldownHoursLeft(user, quest) > 0 && !sinkShopService.hasCooldownBypass(user, quest.getGameName());
        if ((!farmNoWalls() && activeSlots >= maxSlots && !isSlotFreeQuest(quest)) || cooldownBlocks) {
            return QuestListState.BLOCKED;
        }
        if (getTakeCooldownMinutesLeft(user) > 0) {
            return QuestListState.BLOCKED;
        }
        return QuestListState.AVAILABLE;
    }

    /** Сколько минут осталось до общего лимита «1 квест в час» (для новичка 15 минут, см. isOnboarding) -
     *  0, если лимит не действует. Тот же расчёт, что в takeQuestChecked, вынесен, чтобы карточка квеста
     *  в боте могла показать причину блокировки вместо активной кнопки «Взять» (жалоба игрока 2026-10-03:
     *  «замочки на других квестах, а кнопка Взять есть, но не берётся»). */
    public long getTakeCooldownMinutesLeft(AppUser user) {
        if (user.getLastQuestTakenAt() == null || farmNoWalls()) {
            return 0;
        }
        int takeCooldownMinutes = isOnboarding(user) ? ONBOARDING_TAKE_COOLDOWN_MINUTES : 60;
        long minutesSince = java.time.temporal.ChronoUnit.MINUTES.between(user.getLastQuestTakenAt(), LocalDateTime.now());
        return Math.max(0, takeCooldownMinutes - minutesSince);
    }

    public long getWeeklyCompletionsOfType(AppUser user, Quest quest) {
        return questSubmissionRepository.countApprovedByUserAndGameAndCategorySince(
                user, quest.getGameName(), quest.getCategory(), LocalDateTime.now().minusWeeks(1));
    }

    @Transactional
    public QuestSubmission resetToDraft(QuestSubmission submission) {
        submission.setStatus(SubmissionStatus.DRAFT);
        submission.setMediaType(null);
        submission.setMediaFileId(null);
        submission.setExternalLink(null);
        submission.setUserComment(null);
        submission.setModeratorComment(null);
        submission.setUpdatedAt(LocalDateTime.now());
        return questSubmissionRepository.save(submission);
    }

    @Transactional
    public QuestSubmission createDraftSubmission(AppUser user, Quest quest) {
        // Fix 1: enforce participant limit
        if (quest.getParticipantLimit() != null && quest.getParticipantLimit() > 0) {
            long approved = countOccupiedByQuest(quest);
            if (approved >= quest.getParticipantLimit()) {
                throw new IllegalArgumentException("Квест закрыт — набор участников завершён (" + quest.getParticipantLimit() + "/" + quest.getParticipantLimit() + ").");
            }
        }
        QuestSubmission submission = new QuestSubmission();
        submission.setUser(user);
        submission.setQuest(quest);
        submission.setStatus(SubmissionStatus.DRAFT);
        submission.setCreatedAt(LocalDateTime.now());
        submission.setUpdatedAt(LocalDateTime.now());
        submission.setDisplayId(questSubmissionRepository.findMaxDisplayId() + 1);
        if (quest.getDurationDays() > 0) {
            submission.setExpiresAt(LocalDateTime.now().plusDays(quest.getDurationDays()));
        }
        return questSubmissionRepository.save(submission);
    }

    /** Модератор вернул или отклонил отчёт, а срок уже вышел или вот-вот выйдет: даём сутки на исправление. */
    private void giveReworkTime(QuestSubmission submission) {
        LocalDateTime minimum = LocalDateTime.now().plusHours(24);
        if (submission.getStatus() == SubmissionStatus.PENDING && submission.getExpiresAt() != null && submission.getExpiresAt().isBefore(minimum)) {
            submission.setExpiresAt(minimum);
        }
    }

    public boolean isExpired(QuestSubmission submission) {
        // Отчёт на проверке не сгорает: игрок всё сделал в срок, дальше ждём модератора (24.12.2026)
        return submission.getStatus() != SubmissionStatus.PENDING && submission.getExpiresAt() != null
                && LocalDateTime.now().isAfter(submission.getExpiresAt());
    }

    /** Ранний доступ EGC Pass (04.10.2026): после смены набора квестов (Quest.packActivatedAt) в течение EARLY_ACCESS_HOURS часов два самых
     *  ценных по награде квеста нового набора берут только подписчики. Остальные квесты набора доступны всем сразу, чтобы у игроков
     *  без подписки каталог игры не оказался пустым. */
    public static final int EARLY_ACCESS_HOURS = 24;
    /** 13.11.2026 (владелец): ранний доступ отключён - у Pass почти нет владельцев, а два лучших квеста нового набора на сутки закрывались для остальных (жалоба игрока «квест не берётся без подписки»).
     *  Код оставлен под флагом false (включить обратно можно только вместе с возвратом строки про ранний доступ в экране Pass, инвойсе, мини-аппе и автопосте канала). */
    public static final boolean EARLY_ACCESS_ENABLED = false;
    public static final int EARLY_ACCESS_TOP_QUESTS = 2;

    /** Сколько часов (округление вверх) у этого квеста ещё действует ранний доступ для игрока без EGC Pass; 0 = квест доступен. */
    public long earlyAccessHoursLeft(AppUser user, Quest quest) {
        if (!EARLY_ACCESS_ENABLED) return 0;
        if (quest.getPackId() == null || quest.getPackActivatedAt() == null) return 0;
        LocalDateTime until = quest.getPackActivatedAt().plusHours(EARLY_ACCESS_HOURS);
        LocalDateTime now = LocalDateTime.now();
        if (!now.isBefore(until)) return 0;
        if (userService.isEgcPassActive(user)) return 0;
        List<Quest> top = questRepository.findAllByPackId(quest.getPackId()).stream()
                .filter(Quest::isActive)
                .sorted(Comparator.comparingLong(Quest::getRewardCoins).reversed().thenComparing(Quest::getId))
                .limit(EARLY_ACCESS_TOP_QUESTS)
                .toList();
        if (top.stream().noneMatch(q -> q.getId().equals(quest.getId()))) return 0;
        long minutes = ChronoUnit.MINUTES.between(now, until);
        return Math.max(1, (minutes + 59) / 60);
    }

    public record QuestActionResult(QuestActionStatus status, long minutesLeft, QuestSubmission submission) {
        public static QuestActionResult ok(QuestSubmission s) {
            return new QuestActionResult(QuestActionStatus.OK, 0, s);
        }
        public static QuestActionResult of(QuestActionStatus status, long minutesLeft) {
            return new QuestActionResult(status, minutesLeft, null);
        }
    }

    /**
     * Единая точка входа для взятия квеста — используется и ботом, и API Mini App.
     * Переиспользует те же правила: слот-лимит, кулдаун между взятием (1ч), кулдаун по игре/категории (24ч), 24ч на повтор того же квеста.
     *
     * Строка пользователя блокируется на всё время проверок ({@link AppUserRepository#findByIdForUpdate}) —
     * без этого два конкурентных запроса (двойное нажатие «Взять квест», гонка между ботом и Mini App)
     * могли пройти проверку лимитов одновременно, до того как первый из них успеет записать результат.
     * Реальный случай: игрок взял 4 квеста за 29 минут при лимите «1 квест в час, 1 слот».
     */
    @Transactional
    public QuestActionResult takeQuestChecked(AppUser user, Quest quest) {
        return takeQuestChecked(user, quest, null);
    }

    /** brawlPartnerTag — только для BrawlVerifyType.PARTNER_BATTLES: тег партнёра, выбранного игроком
     * перед взятием (см. GamePlatformBot — там сначала показывается список рефералов/отрядников
     * с привязанным тегом, и уже с выбранным партнёром вызывается этот метод). Mini App пока не умеет
     * выбирать партнёра — вызывает двухаргументную версию выше, получает NEEDS_BRAWL_PARTNER и не может
     * взять этот конкретный квест до появления такого же UI там. */
    @Transactional
    public QuestActionResult takeQuestChecked(AppUser user, Quest quest, String brawlPartnerTag) {
        if (!quest.isActive()) {
            return QuestActionResult.of(QuestActionStatus.QUEST_INACTIVE, 0);
        }
        // Сезонный квест вне окна, при выключенном событии или после выбранного потолка затрат события новым игрокам не выдаётся.
        if (!seasonalEventService.isQuestAvailable(quest)) {
            return QuestActionResult.of(QuestActionStatus.QUEST_INACTIVE, 0);
        }
        if (!ForeignGames.allowed(user, quest)) {
            return QuestActionResult.of(QuestActionStatus.QUEST_INACTIVE, 0);
        }
        long earlyAccessHours = earlyAccessHoursLeft(user, quest);
        if (earlyAccessHours > 0) {
            return QuestActionResult.of(QuestActionStatus.EARLY_ACCESS_LOCKED, earlyAccessHours * 60);
        }
        // Проверяем лимит участников здесь, а не только внутри createDraftSubmission (которая на
        // переполнении бросает IllegalArgumentException) — иначе исключение улетает необработанным
        // до глобального обработчика бота ("Что-то пошло не так"), а часовой кулдаун на взятие уже
        // успевает списаться ниже до самого создания заявки, так что игрок ещё и терял час впустую
        // на каждую попытку (реальный кейс: тикет поддержки #176, 2026-09-15).
        if (quest.getParticipantLimit() != null && quest.getParticipantLimit() > 0
                && countOccupiedByQuest(quest) >= quest.getParticipantLimit()) {
            return QuestActionResult.of(QuestActionStatus.PARTICIPANT_LIMIT_REACHED, 0);
        }
        if (quest.getBrawlVerifyType() != null && user.getBrawlStarsTag() == null) {
            return QuestActionResult.of(QuestActionStatus.NEEDS_BRAWL_TAG, 0);
        }
        if (quest.getBrawlVerifyType() == BrawlVerifyType.PARTNER_BATTLES && brawlPartnerTag == null) {
            return QuestActionResult.of(QuestActionStatus.NEEDS_BRAWL_PARTNER, 0);
        }
        if (quest.getClashVerifyType() != null && user.getClashOfClansTag() == null) {
            return QuestActionResult.of(QuestActionStatus.NEEDS_CLASH_TAG, 0);
        }
        if (quest.getClashRoyaleVerifyType() != null && user.getClashRoyaleTag() == null) {
            return QuestActionResult.of(QuestActionStatus.NEEDS_CLASH_ROYALE_TAG, 0);
        }
        if (quest.getDotaVerifyType() != null && user.getDotaAccountId() == null) {
            return QuestActionResult.of(QuestActionStatus.NEEDS_DOTA_LINK, 0);
        }
        if (quest.getCs2VerifyType() != null && user.getCs2SteamId64() == null) {
            return QuestActionResult.of(QuestActionStatus.NEEDS_CS2_LINK, 0);
        }
        if (quest.getPubgVerifyType() != null && user.getPubgAccountId() == null) {
            return QuestActionResult.of(QuestActionStatus.NEEDS_PUBG_LINK, 0);
        }

        AppUser lockedUser = appUserRepository.findByIdForUpdate(user.getId())
                .orElseThrow(() -> new IllegalArgumentException("Пользователь не найден."));

        QuestSubmission latest = getLatestSubmission(lockedUser, quest);
        if (latest != null) {
            if (latest.getStatus() == SubmissionStatus.DRAFT && !isExpired(latest)) {
                return QuestActionResult.of(QuestActionStatus.ALREADY_DRAFT, 0);
            }
            if (latest.getStatus() == SubmissionStatus.PENDING) {
                return QuestActionResult.of(QuestActionStatus.ALREADY_PENDING, 0);
            }
            // Внешние (auto-approve) квесты одноразовые: пересдать после одобрения нельзя —
            // иначе повторный постбек (ретрай сети) на новый DRAFT начислит EXC второй раз.
            // oneTimePerAccount — та же блокировка для квестов, где скриншот подтверждает текущее
            // состояние аккаунта (баланс/ранг/лига), а не свежее действие: без неё квест фармится
            // повторно каждый кулдаун без усилий, т.к. состояние не сбрасывается между попытками.
            if (latest.getStatus() == SubmissionStatus.APPROVED
                    && (quest.isExternalAutoApprove() || quest.isOneTimePerAccount())) {
                return QuestActionResult.of(QuestActionStatus.ALREADY_APPROVED, 0);
            }
            // Остальные APPROVED-квесты можно пройти повторно после кулдауна — не блокируем здесь,
            // isSameQuestCooldownActive ниже покажет корректный статус пока кулдаун активен.
            if (latest.getStatus() == SubmissionStatus.REJECTED || latest.getStatus() == SubmissionStatus.NEEDS_INFO) {
                return QuestActionResult.of(QuestActionStatus.HAS_REJECTED_REPORT, 0);
            }
        }

        // Спонсорские, внешние (auto-approve через постбек) и repeatableNoCooldownEligible-квесты
        // (пилот "квесты без стен" — вместо кулдауна цену сдерживает кривая убывания в computeReward):
        // никаких кулдаунов и ограничений по слотам
        if (!quest.isSponsored() && !quest.isExternalAutoApprove() && !quest.isRepeatableNoCooldownEligible() && !isUgcQuest(quest)) {
            long activeSlots = countActiveDrafts(lockedUser);
            long maxSlots = sinkShopService.getMaxQuestSlots(lockedUser);
            if (!farmNoWalls() && activeSlots >= maxSlots && !isSlotFreeQuest(quest)) {
                return QuestActionResult.of(QuestActionStatus.SLOTS_FULL, 0);
            }

            // Общий лимит "1 квест в час" проверяется ДО игрового кулдауна и до расхода купленного
            // бонуса "Снятие кулдауна" — иначе бонус мог списаться впустую: игровой кулдаун снят,
            // а взять квест всё равно нельзя из-за этого отдельного, не связанного с бонусом лимита.
            // Для новичка (см. isOnboarding) порог короче — 15 мин вместо часа.
            if (lockedUser.getLastQuestTakenAt() != null && !farmNoWalls()) {
                int takeCooldownMinutes = isOnboarding(lockedUser) ? ONBOARDING_TAKE_COOLDOWN_MINUTES : 60;
                long minutesSince = ChronoUnit.MINUTES.between(lockedUser.getLastQuestTakenAt(), LocalDateTime.now());
                if (minutesSince < takeCooldownMinutes) {
                    return QuestActionResult.of(QuestActionStatus.TAKE_COOLDOWN, takeCooldownMinutes - minutesSince);
                }
            }

            if (isSameQuestCooldownActive(lockedUser, quest)) {
                if (sinkShopService.hasCooldownBypass(lockedUser, quest.getGameName())) {
                    sinkShopService.consumeCooldownBypass(lockedUser, quest.getGameName());
                } else {
                    return QuestActionResult.of(QuestActionStatus.SAME_QUEST_COOLDOWN, cooldownMinutes(quest, lockedUser));
                }
            } else if (isCooldownActive(lockedUser, quest)) {
                if (sinkShopService.hasCooldownBypass(lockedUser, quest.getGameName())) {
                    sinkShopService.consumeCooldownBypass(lockedUser, quest.getGameName());
                } else {
                    long minutesLeft = Math.max(getCooldownMinutesLeft(lockedUser, quest), getCooldownHoursLeft(lockedUser, quest) > 0 ? 1 : 0);
                    return QuestActionResult.of(QuestActionStatus.GAME_COOLDOWN, minutesLeft);
                }
            }

            lockedUser.setLastQuestTakenAt(LocalDateTime.now());
            appUserRepository.save(lockedUser);
        }

        QuestSubmission created = createDraftSubmission(lockedUser, quest);
        if (brawlPartnerTag != null) {
            created.setBrawlPartnerTag(brawlPartnerTag);
            questSubmissionRepository.save(created);
        }
        return QuestActionResult.ok(created);
    }

    /**
     * Единая точка входа для отправки отчёта — используется и ботом, и API Mini App.
     * Переиспользует те же правила: кулдаун после отклонения (1ч), дедлайн квеста, не более одного
     * отчёта на проверке одновременно (по всем квестам сразу, не только по этому). Отчёт можно
     * отправить сразу после взятия квеста — слишком быстрая отправка не блокируется, а помечается
     * антифрод-флагом в {@link #submitReport}.
     *
     * Строка пользователя блокируется на всё время проверок ({@link AppUserRepository#findByIdForUpdate}) —
     * та же защита от гонки состояний, что и в {@link #takeQuestChecked}.
     */
    @Transactional
    public QuestActionResult submitReportChecked(AppUser user, Quest quest, String mediaType, String fileId,
                                                  String photoUniqueIds, String externalLink, String comment) {
        if (quest.isExternalAutoApprove() || quest.getChannelCheckChatId() != null || quest.getBrawlVerifyType() != null
                || quest.getClashVerifyType() != null || quest.getClashRoyaleVerifyType() != null
                || quest.getDotaVerifyType() != null || quest.getCs2VerifyType() != null
                || quest.getPubgVerifyType() != null) {
            return QuestActionResult.of(QuestActionStatus.AUTO_VERIFIED_NO_REPORT, 0);
        }
        AppUser lockedUser = appUserRepository.findByIdForUpdate(user.getId())
                .orElseThrow(() -> new IllegalArgumentException("Пользователь не найден."));

        QuestSubmission latest = getLatestSubmission(lockedUser, quest);
        if (latest == null || latest.getStatus() == SubmissionStatus.CANCELLED) {
            return QuestActionResult.of(QuestActionStatus.NOT_TAKEN, 0);
        }
        if (latest.getStatus() == SubmissionStatus.PENDING) {
            return QuestActionResult.of(QuestActionStatus.ALREADY_PENDING, 0);
        }
        if (latest.getStatus() == SubmissionStatus.APPROVED) {
            return QuestActionResult.of(QuestActionStatus.ALREADY_APPROVED, 0);
        }
        if (latest.getStatus() == SubmissionStatus.REJECTED || latest.getStatus() == SubmissionStatus.NEEDS_INFO) {
            if (!quest.isSponsored() && !quest.isExternalAutoApprove()) {
                LocalDateTime rejectedAt = latest.getUpdatedAt();
                if (rejectedAt != null && LocalDateTime.now().isBefore(rejectedAt.plusHours(1))) {
                    if (lockedUser.isRetryInsuranceActive()) {
                        sinkShopService.consumeInsurance(lockedUser);
                    } else {
                        long minutesLeft = ChronoUnit.MINUTES.between(LocalDateTime.now(), rejectedAt.plusHours(1));
                        return QuestActionResult.of(QuestActionStatus.REJECT_COOLDOWN, Math.max(1, minutesLeft));
                    }
                }
            }
            latest = resetToDraft(latest);
        }

        if (isExpired(latest)) {
            return QuestActionResult.of(QuestActionStatus.EXPIRED, 0);
        }

        if (!quest.isSponsored() && !quest.isExternalAutoApprove() && hasOtherPendingSubmission(lockedUser, quest)) {
            return QuestActionResult.of(QuestActionStatus.HAS_PENDING_REPORT, 0);
        }

        QuestSubmission submitted = submitReport(latest, mediaType, fileId, photoUniqueIds, externalLink, comment);
        // Уведомление модераторов — только этот путь (submitReportChecked) используется Mini App;
        // сам бот сдаёт отчёт через submitReport() напрямую и уведомляет модераторов сам, отдельно от этого события.
        eventPublisher.publishEvent(new ru.gamebot.platform.event.QuestReportSubmittedEvent(this, submitted.getId()));
        return QuestActionResult.ok(submitted);
    }

    /** true, если у пользователя уже есть ДРУГОЙ отчёт на проверке (статус PENDING) по любому квесту. */
    public boolean hasOtherPendingSubmission(AppUser user, Quest excludeQuest) {
        // Лимит «2 отчёта на проверке» - защита очереди модерации обычных квестов; спонсорские в нём не участвуют ни как сдаваемые, ни как ожидающие
        if (ignoresQuestLimits(excludeQuest)) return false;
        long pendingCount = questSubmissionRepository.findAllByUserOrderByCreatedAtDesc(user).stream()
                .filter(s -> s.getStatus() == SubmissionStatus.PENDING
                        && !s.getQuest().getId().equals(excludeQuest.getId())
                        && !ignoresQuestLimits(s.getQuest()))
                .count();
        return pendingCount >= 2;
    }

    @Transactional
    public QuestSubmission submitReport(QuestSubmission submission, String mediaType, String fileId,
                                        String externalLink, String comment) {
        return submitReport(submission, mediaType, fileId, null, externalLink, comment);
    }

    @Transactional
    public QuestSubmission submitReport(QuestSubmission submission, String mediaType, String fileId,
                                        String photoUniqueIds, String externalLink, String comment) {
        if (submission.getStatus() == SubmissionStatus.APPROVED) {
            throw new IllegalStateException("Этот квест уже одобрен и оплачен — повторная сдача отчёта невозможна.");
        }
        Quest reportQuest = submission.getQuest();
        if (reportQuest.isExternalAutoApprove() || reportQuest.getBrawlVerifyType() != null
                || reportQuest.getClashVerifyType() != null || reportQuest.getClashRoyaleVerifyType() != null
                || reportQuest.getDotaVerifyType() != null || reportQuest.getCs2VerifyType() != null
                || reportQuest.getPubgVerifyType() != null) {
            throw new IllegalStateException("Этот квест подтверждается автоматически — ручной отчёт не принимается.");
        }
        // Защита от гонки/обхода: те же правила, что и в submitReportChecked, продублированы здесь,
        // т.к. бот исторически вызывал submitReport напрямую в некоторых местах, минуя проверки.
        if (hasOtherPendingSubmission(submission.getUser(), submission.getQuest())) {
            throw new IllegalStateException("pending_report_exists");
        }

        boolean dupFound = false;
        if (photoUniqueIds != null && !photoUniqueIds.isBlank()) {
            Long submissionId = submission.getId() != null ? submission.getId() : -1L;
            for (String uid : photoUniqueIds.split("\\|\\|")) {
                if (uid.isBlank()) {
                    continue;
                }
                if (questSubmissionRepository.existsByPhotoUniqueIdFromOtherUser(uid, submission.getUser().getId())) {
                    dupFound = true;
                    log.warn("[AntiDupe] Photo {} already used in another user's submission. Reporter: {}", uid, submission.getUser().getTelegramId());
                    break;
                }
                if (questSubmissionRepository.existsByPhotoUniqueIdFromSameUser(uid, submission.getUser().getId(), submissionId)) {
                    dupFound = true;
                    log.warn("[AntiDupe] Photo {} reused by the same user across submissions. Reporter: {}", uid, submission.getUser().getTelegramId());
                    break;
                }
            }
        }

        submission.setMediaType(mediaType);
        submission.setMediaFileId(fileId);
        submission.setPhotoUniqueIds(photoUniqueIds);
        submission.setDuplicatePhotoDetected(dupFound);
        submission.setExternalLink(externalLink);
        submission.setUserComment(comment);
        submission.setStatus(SubmissionStatus.PENDING);
        submission.setUpdatedAt(LocalDateTime.now());
        questSubmissionRepository.save(submission);

        if (dupFound) {
            AppUser u = submission.getUser();
            u.setFraudSuspect(true);
            appUserRepository.save(u);
        }

        flagIfFastSubmit(submission);
        checkFraudSuspect(submission.getUser());

        return submission;
    }

    /** Мягкий антифрод-сигнал вместо блокировки: отчёт отправлен подозрительно быстро после взятия квеста. */
    private void flagIfFastSubmit(QuestSubmission submission) {
        AppUser user = submission.getUser();
        if (user.isFraudSuspect()) {
            return;
        }
        long minutesSinceTaken = ChronoUnit.MINUTES.between(submission.getCreatedAt(), LocalDateTime.now());
        if (minutesSinceTaken < SUBMIT_FLAG_THRESHOLD_MINUTES) {
            user.setFraudSuspect(true);
            appUserRepository.save(user);
            log.warn("Fraud suspect flagged: userId={} submitted report {} min after taking quest {}",
                    user.getTelegramId(), minutesSinceTaken, submission.getQuest().getId());
        }
    }

    private void checkFraudSuspect(AppUser user) {
        if (user.isFraudSuspect()) {
            return;
        }

        // Check success rate > 90%
        long totalReviewed = questSubmissionRepository.countReviewedByUser(user);
        if (totalReviewed >= 5) {
            long totalApproved = questSubmissionRepository.countApprovedByUser(user);
            double successRate = (double) totalApproved / totalReviewed;
            if (successRate > 0.9) {
                // Check interval < 10 seconds between recent pending submissions
                List<LocalDateTime> recentTimes = questSubmissionRepository.findRecentPendingSubmissionTimes(user);
                if (recentTimes.size() >= 2) {
                    long secondsBetween = java.time.temporal.ChronoUnit.SECONDS.between(
                            recentTimes.get(1), recentTimes.get(0));
                    if (secondsBetween < 60) {
                        user.setFraudSuspect(true);
                        appUserRepository.save(user);
                        log.warn("Fraud suspect flagged: userId={} successRate={} interval={}s",
                                user.getTelegramId(), successRate, secondsBetween);
                    }
                }
            }
        }
    }

    /** Шаг «миссии» вперёд (кнопка «Готово»): только с шага fromStep, на котором игрок сейчас (защита от двойного нажатия), и не дальше третьего. */
    @Transactional
    public QuestSubmission advanceMissionStep(Long submissionId, Long telegramId, int fromStep) {
        QuestSubmission sub = getSubmission(submissionId);
        if (sub.getUser() == null || !sub.getUser().getTelegramId().equals(telegramId)) {
            throw new IllegalArgumentException("Это не ваш квест.");
        }
        int effective = Math.max(1, sub.getMissionStep());
        if (sub.getStatus() == SubmissionStatus.DRAFT && effective == fromStep && effective < 3) {
            sub.setMissionStep(effective + 1);
            questSubmissionRepository.save(sub);
        }
        return sub;
    }

    /** Партнёрская миссия: игрок указал, когда активировал карту (сегодня минус daysAgo). Ставится один раз (повторное нажатие срок не продлевает), ведёт на этап 2. */
    @Transactional
    public QuestSubmission setMissionCardActivated(Long submissionId, Long telegramId, int daysAgo) {
        QuestSubmission sub = getSubmission(submissionId);
        if (sub.getUser() == null || !sub.getUser().getTelegramId().equals(telegramId)) {
            throw new IllegalArgumentException("Это не ваш квест.");
        }
        if (sub.getStatus() == SubmissionStatus.DRAFT && sub.getCardActivatedOn() == null) {
            sub.setCardActivatedOn(java.time.LocalDate.now().minusDays(Math.max(0, Math.min(60, daysAgo))));
            if (sub.getMissionStep() < 2) sub.setMissionStep(2);
            questSubmissionRepository.save(sub);
        }
        return sub;
    }

    /** Партнёрская миссия: «Я заплатил(а)» - с этапа 2 на этап 3 (отчёт), запоминаем дату для расчёта выплаты банка. */
    @Transactional
    public QuestSubmission confirmMissionPayment(Long submissionId, Long telegramId) {
        QuestSubmission sub = getSubmission(submissionId);
        if (sub.getUser() == null || !sub.getUser().getTelegramId().equals(telegramId)) {
            throw new IllegalArgumentException("Это не ваш квест.");
        }
        if (sub.getStatus() == SubmissionStatus.DRAFT && Math.max(1, sub.getMissionStep()) == 2) {
            sub.setMissionStep(3);
            sub.setPurchaseReportedOn(java.time.LocalDate.now());
            questSubmissionRepository.save(sub);
        }
        return sub;
    }

    public QuestSubmission getSubmission(Long submissionId) {
        return questSubmissionRepository.findWithUserAndQuestById(submissionId)
                .orElseThrow(() -> new IllegalArgumentException("Заявка не найдена."));
    }

    /** Подставляет реальный telegramId вместо макроса {TG_ID} в тексте инструкции внешнего квеста. */
    public String personalizeInstruction(String instruction, Long telegramId) {
        if (instruction == null) return null;
        String text = ugcPilotInstruction(instruction);
        // 03.12.2026 (владелец): в ссылках, которые уходят в Admitad (афиша игр и прямая ссылка Puzzle Movies), вместо Telegram ID - код игрока
        // (RefCode), чтобы по SubID нельзя было понять, что трафик из Telegram. Остальные сети - по-прежнему с ID.
        String code = telegramId == null ? null : RefCode.encode(telegramId);
        if (code != null) {
            text = text.replace("igro-afisha.pages.dev/?tg={TG_ID}", "igro-afisha.pages.dev/?r=" + code)
                    .replace("igro-afisha.online/?tg={TG_ID}", "igro-afisha.online/?r=" + code)
                    .replace("&subid={TG_ID}", "&subid=" + code);
        }
        return text.replace("{TG_ID}", String.valueOf(telegramId));
    }

    private static final String UGC_LADDER_EXC = "до 500 просмотров - 3 000 EXC, от 500 - 5 000, от 2 000 - 8 000, от 10 000 - 15 000, от 50 000 - 25 000.";
    private static final String UGC_STEP5_OLD = "5️⃣ Награда: " + UGC_LADDER_EXC + " ";
    /** Все ступени UGC по строкам (цифры владельца 27.11.2026): от 500 просмотров в рублях, до 500 - EXC. Строки короткие, чтобы карточка влезала в подпись фото. */
    public static final String UGC_LADDER_RUB = "До 500 просмотров: 3 000 EXC\nОт 500: 30 ₽\nОт 2 000: 50 ₽\nОт 10 000: 150 ₽\nОт 50 000: 750 ₽\nОт 100 000: 1 500 ₽";
    /** Те же ступени в EXC: показываются, только если выплаты в EXCASH остановлены (/ugcpilot stop). */
    public static final String UGC_LADDER_EXC_NOW = "До 500: 3 000 EXC\nОт 500 до 2 000: 3 000 EXC\nОт 2 000 до 10 000: 5 000 EXC\nОт 10 000: 15 000 EXC\nОт 50 000: 75 000 EXC\nОт 100 000: 150 000 EXC";
    public static final String UGC_STEP5_HEAD = "5️⃣ Награда за просмотры:";
    public static final String UGC_STEP5_RUB = UGC_STEP5_HEAD + "\n" + UGC_LADDER_RUB;

    /** Шаг «Награда» карточки UGC-квеста всегда показывается с действующими ступенями: в рублях, а при остановке выплат в EXCASH - в EXC (в базе лежит прежний текст-маркер, он не меняется). */
    public String ugcPilotInstruction(String instruction) {
        if (instruction == null || !instruction.contains(UGC_STEP5_OLD)) return instruction;
        String step = ugcPilotService.isActive() ? UGC_STEP5_RUB : UGC_STEP5_HEAD + "\n" + UGC_LADDER_EXC_NOW;
        return instruction.replace(UGC_STEP5_OLD, step + "\n\n");
    }

    /** Платим ли сейчас за UGC в EXCASH (пилот идёт): для подписи награды на карточках и в мини-аппе. */
    public boolean ugcExcashActive(Quest quest) {
        return isUgcQuest(quest) && !quest.isSponsored() && ugcPilotService.isActive();
    }

    public List<QuestSubmission> getPendingSubmissions() {
        return questSubmissionRepository.findAllByStatusOrderByCreatedAtAsc(SubmissionStatus.PENDING);
    }

    public List<QuestSubmission> getUserSubmissions(AppUser user) {
        return questSubmissionRepository.findAllByUserOrderByCreatedAtDesc(user).stream()
                .filter(s -> s.getStatus() == SubmissionStatus.DRAFT
                        || s.getStatus() == SubmissionStatus.PENDING
                        || s.getStatus() == SubmissionStatus.NEEDS_INFO)
                // Завершённая спонсорская кампания (квест выключен) пропадает и из «Мои квесты» (решение владельца 23.10.2026)
                .filter(s -> s.getQuest() == null || s.getQuest().isActive() || !(s.getQuest().isSponsored() || s.getQuest().isExternalAutoApprove()))
                .toList();
    }

    /** boostBonusCoins — сколько EXC добавили EXC-бусты (личный + глобальный), egcPassBonusCoins/egcPassXpBonus —
     *  бонусы подписки EGC Pass. Все три уже включены в coins/xp; нужны отдельно, чтобы показать игроку
     *  бонус подписки и не списывать со спонсорского бюджета то, что клуб платит из своего кармана. */
    public record RewardPreview(long xp, long coins, boolean diminished, boolean xpBoosted,
                                long egcPassBonusCoins, long egcPassXpBonus, long boostBonusCoins) {
    }

    /** Состояние недельного лимита (правило 3.4): сколько квестов этой игры+категории игрок одобрил за
     *  последние 7 дней, каков порог полной награды и сработало ли уже снижение EXC вдвое. */
    public record WeeklyLimitStatus(long completed, int limit, boolean reached) {
    }

    /** Единый источник истины для правила 3.4 — им пользуются и computeReward (реальное начисление),
     *  и показ награды игроку до взятия квеста (бот/Mini App): цифра на карточке не должна расходиться
     *  с тем, что реально придёт. Для repeatableNoCooldown-квестов с потолком окна недельное деление
     *  не применяется вообще — там своя кривая убывания. */
    public WeeklyLimitStatus weeklyLimitStatus(AppUser user, Quest quest) {
        int limit = weeklyQuestTypeLimit(user);
        // UGC: награда и так растёт по просмотрам (ступени), недельного снижения вдвое нет
        if (isUgcQuest(quest) && !quest.isSponsored()) {
            return new WeeklyLimitStatus(0, limit, false);
        }
        if (quest.isRepeatableNoCooldownEligible() && quest.getTargetPeriodCeiling() != null) {
            return new WeeklyLimitStatus(0, limit, false);
        }
        if (farmNoWalls()) {
            return new WeeklyLimitStatus(0, limit, false);
        }
        long completed = getWeeklyCompletionsOfType(user, quest);
        return new WeeklyLimitStatus(completed, limit, completed >= limit);
    }

    /** Награда EXC после недельного снижения (тот же расчёт, что и в computeReward, до бустов). */
    public static long diminishedCoins(long baseCoins) {
        return baseCoins / 2;
    }

    /** Ступени награды UGC-квеста по просмотрам (27.10.2026): модератор смотрит счётчик ролика и выбирает ступень при одобрении.
     *  Ступень 0 - базовая награда самого квеста (порог квеста .. 499 просмотров), остальные фиксированные; потолок 150 000 (1 500 ₽). */
    public static final long[] UGC_VIEW_TIER_COINS = {0, 3_000, 5_000, 15_000, 75_000, 150_000};
    /** Подписи ступеней для кнопок модератора и текстов игроку (по числу просмотров). */
    public static final String[] UGC_VIEW_TIER_LABELS = {"до 500", "500+", "2 000+", "10 000+", "50 000+", "100 000+"};

    public static boolean isUgcQuest(Quest quest) {
        return quest != null && "UGC".equalsIgnoreCase(quest.getGameName());
    }

    /** UGC-квест, который сдаётся ссылкой на опубликованный ролик (Instagram / TikTok / YouTube), а не скриншотом. */
    public static boolean isUgcLinkQuest(Quest quest) {
        if (!isUgcQuest(quest) || quest.isSponsored() || quest.getPlatform() == null) return false;
        String p = quest.getPlatform().toLowerCase(java.util.Locale.ROOT);
        return p.contains("instagram") || p.contains("tiktok") || p.contains("youtube");
    }

    /** Горизонтальный UGC-квест (обычное видео YouTube 16:9): ему нужен горизонтальный баннер, остальным (Reels, TikTok, Shorts) - вертикальный. */
    public static boolean isUgcHorizontalQuest(Quest quest) {
        if (!isUgcLinkQuest(quest)) return false;
        String title = quest.getTitle() == null ? "" : quest.getTitle().toLowerCase(java.util.Locale.ROOT);
        return quest.getPlatform().toLowerCase(java.util.Locale.ROOT).contains("youtube") && !title.contains("shorts");
    }

    private static final java.util.regex.Pattern UGC_INSTAGRAM = java.util.regex.Pattern.compile(
            "^https?://(?:www\\.)?instagram\\.com/(?:[A-Za-z0-9_.]+/)?(?:reels?|p|tv)/([A-Za-z0-9_-]{5,})", java.util.regex.Pattern.CASE_INSENSITIVE);
    private static final java.util.regex.Pattern UGC_TIKTOK_FULL = java.util.regex.Pattern.compile(
            "^https?://(?:www\\.|m\\.)?tiktok\\.com/.+/video/(\\d{8,})", java.util.regex.Pattern.CASE_INSENSITIVE);
    private static final java.util.regex.Pattern UGC_TIKTOK_SHORT = java.util.regex.Pattern.compile(
            "^https?://(?:(?:vm|vt)\\.tiktok\\.com|(?:www\\.)?tiktok\\.com/t)/([A-Za-z0-9]{5,})", java.util.regex.Pattern.CASE_INSENSITIVE);
    private static final java.util.regex.Pattern UGC_YT_SHORTS = java.util.regex.Pattern.compile(
            "^https?://(?:www\\.|m\\.)?youtube\\.com/shorts/([A-Za-z0-9_-]{6,})", java.util.regex.Pattern.CASE_INSENSITIVE);
    private static final java.util.regex.Pattern UGC_YT_WATCH = java.util.regex.Pattern.compile(
            "^https?://(?:www\\.|m\\.)?youtube\\.com/watch\\?(?:[^\\s#]*&)?v=([A-Za-z0-9_-]{6,})", java.util.regex.Pattern.CASE_INSENSITIVE);
    private static final java.util.regex.Pattern UGC_YT_SHORT_URL = java.util.regex.Pattern.compile(
            "^https?://youtu\\.be/([A-Za-z0-9_-]{6,})", java.util.regex.Pattern.CASE_INSENSITIVE);

    /** Проверка ссылки UGC-квеста до модератора (без захода на сами площадки - парсить соцсети рискованно по их правилам).
     *  Возвращает текст для игрока, если ссылка не подходит (не та площадка, формат, уже сдавалась), иначе null. */
    public String ugcLinkProblem(Quest quest, String link) {
        if (!isUgcLinkQuest(quest)) return null;
        if (link == null || link.isBlank()) {
            return "Пришли ссылку на опубликованный ролик одним сообщением. Скриншот для этого квеста не подойдёт.";
        }
        String url = link.trim();
        String platform = quest.getPlatform().toLowerCase(java.util.Locale.ROOT);
        boolean shortsQuest = quest.getTitle() != null && quest.getTitle().toLowerCase(java.util.Locale.ROOT).contains("shorts");
        String key = null;
        String expected;
        if (platform.contains("instagram")) {
            expected = "ссылку на Reels вида instagram.com/reel/…";
            java.util.regex.Matcher m = UGC_INSTAGRAM.matcher(url);
            if (m.find()) key = m.group(1);
        } else if (platform.contains("tiktok")) {
            expected = "ссылку на видео TikTok вида tiktok.com/@ник/video/… или vm.tiktok.com/…";
            java.util.regex.Matcher m = UGC_TIKTOK_FULL.matcher(url);
            if (m.find()) {
                key = m.group(1);
            } else {
                m = UGC_TIKTOK_SHORT.matcher(url);
                if (m.find()) key = m.group(1);
            }
        } else if (shortsQuest) {
            expected = "ссылку на YouTube Shorts вида youtube.com/shorts/…";
            java.util.regex.Matcher m = UGC_YT_SHORTS.matcher(url);
            if (m.find()) key = m.group(1);
        } else {
            expected = "ссылку на обычное (горизонтальное) видео YouTube вида youtube.com/watch?v=… или youtu.be/…";
            if (UGC_YT_SHORTS.matcher(url).find()) {
                return "Это ссылка на Shorts. Для горизонтального видео пришли обычную ссылку на видео (youtube.com/watch?v=… или youtu.be/…), а Shorts сдаётся в квесте «Shorts на YouTube».";
            }
            java.util.regex.Matcher m = UGC_YT_WATCH.matcher(url);
            if (m.find()) {
                key = m.group(1);
            } else {
                m = UGC_YT_SHORT_URL.matcher(url);
                if (m.find()) key = m.group(1);
            }
        }
        if (key == null) {
            return "Не похоже на " + expected + ". Пришли ссылку на опубликованный ролик.";
        }
        if (questSubmissionRepository.countUgcWithLinkKey(key) > 0) {
            return "Этот ролик уже отправлен на проверку. Один ролик можно сдать только один раз.";
        }
        return null;
    }

    private volatile long ugcPaidCount;
    private volatile long ugcPaidCoins;
    private volatile long ugcPaidLoadedAt;

    /** Сколько UGC-роликов уже оплачено и на какую сумму EXC (кэш 10 минут): {количество, сумма}. */
    public long[] ugcPaidTotals() {
        long now = System.currentTimeMillis();
        if (now - ugcPaidLoadedAt > 10 * 60 * 1000L) {
            try {
                ugcPaidCount = questSubmissionRepository.countPaidUgc();
                ugcPaidCoins = questSubmissionRepository.sumPaidUgcCoins();
                ugcPaidLoadedAt = now;
            } catch (Exception e) {
                log.warn("ugcPaidTotals failed", e);
            }
        }
        return new long[] {ugcPaidCount, ugcPaidCoins};
    }

    /** Все заявки игрока, включая одобренные (getUserSubmissions отдаёт только незакрытые). */
    public List<QuestSubmission> getAllUserSubmissions(AppUser user) {
        return questSubmissionRepository.findAllByUserOrderByCreatedAtDesc(user);
    }

    /** Базовая награда за ступень: для не-UGC квеста, пустой или неизвестной ступени - обычная награда квеста; для UGC не ниже неё. */
    public static long ugcTierCoins(Quest quest, Integer tier) {
        if (!isUgcQuest(quest) || tier == null || tier <= 0 || tier >= UGC_VIEW_TIER_COINS.length) {
            return quest.getRewardCoins();
        }
        return Math.max(quest.getRewardCoins(), UGC_VIEW_TIER_COINS[tier]);
    }

    public RewardPreview computeReward(AppUser user, Quest quest) {
        return computeReward(user, quest, quest.getRewardCoins());
    }

    /** То же, но с подменой базовой награды (ступень просмотров UGC-квеста); все надбавки и недельное снижение считаются от неё. */
    public RewardPreview computeReward(AppUser user, Quest quest, long baseCoins) {
        long adjustedCoins = baseCoins;

        // repeatableNoCooldownEligible-квесты (пилот "квесты без стен"): кулдауна нет, цену вместо
        // недельного деления пополам сдерживает кривая геометрического убывания внутри скользящего
        // окна — первое прохождение в окне почти полной ценой, сумма всех прохождений асимптотически
        // стремится к targetPeriodCeiling и практически никогда его не превышает.
        boolean diminished;
        // Множитель убывания XP за это прохождение — 1.0, если кривая не применяется (обычный квест,
        // либо repeatableNoCooldown без диминишинга на первом прохождении в окне). Прежде здесь всегда
        // стояла 1.0 даже для монет — из-за этого игрок с repeatableNoCooldown-квестом фармил XP
        // (и уровень) без ограничений, пока монеты уже сходились к потолку окна (замечание
        // пользователя 2026-09-23 разбирая жалобу на игрока FEQAN).
        double xpDecayFactor = 1.0;
        if (quest.isRepeatableNoCooldownEligible() && quest.getTargetPeriodCeiling() != null) {
            LocalDateTime windowStart = quest.getRewardDecayWindow() == ru.gamebot.platform.domain.enums.RewardDecayWindow.WEEKLY
                    ? LocalDateTime.now().minusWeeks(1) : LocalDateTime.now().minusHours(24);
            long completionsInWindow = questSubmissionRepository.countApprovedByUserAndQuestSince(user, quest, windowStart);
            double decayBase = 1.0 - (double) baseCoins / quest.getTargetPeriodCeiling();
            xpDecayFactor = Math.pow(decayBase, completionsInWindow);
            adjustedCoins = Math.max(1, Math.round(baseCoins * xpDecayFactor));
            diminished = completionsInWindow > 0;
        } else {
            // 3.4 Antifaud: diminishing returns after 3 completions of same type per week
            // (для новичка порог мягче — 5 вместо 3, см. isOnboarding). Сама проверка — в
            // weeklyLimitStatus, чтобы показ награды игроку до взятия квеста считал ровно так же.
            diminished = weeklyLimitStatus(user, quest).reached();
            if (diminished) {
                adjustedCoins = diminishedCoins(adjustedCoins);
            }
        }

        adjustedCoins = noviceStartBoost(user, quest, adjustedCoins);

        // Apply EXC boost — личный купленный (SinkShop) складывается с глобальным временным
        // (см. QuestRewardBoostEvent, например буст выходных) аддитивно, не заменяет один другой.
        int excBoostPct = sinkShopService.getBoostPercent(user) + questRewardBoostService.currentBoostPercentFor(user);
        long boostBonusCoins = adjustedCoins * excBoostPct / 100;
        adjustedCoins = adjustedCoins + boostBonusCoins;

        // EGC Pass: +10% к награде отдельно от прочих бустов, с помесячным потолком (см. UserService.
        // egcPassBoostRemainingThisMonth) — иначе активный фармер получает от процента в разы больше
        // EXC, чем редкий игрок, за одну и ту же подписку (обсуждение 2026-09-16).
        long egcPassBonusCoins = 0;
        if (userService.isEgcPassActive(user)) {
            long proposedBonus = Math.round(adjustedCoins * UserService.EGC_PASS_BOOST_PCT / 100.0);
            long remaining = userService.egcPassBoostRemainingThisMonth(user);
            egcPassBonusCoins = Math.min(proposedBonus, Math.max(0, remaining));
            adjustedCoins += egcPassBonusCoins;
        }

        // Apply XP boost
        long baseXp = scaledXp(quest);
        int xpBoostPct = sinkShopService.getXpBoostPercent(user);
        // Season Pass adds extra XP boost
        if (seasonService.hasActivePass(user)) {
            int seasonBoost = seasonService.findCurrentSeason()
                    .map(Season -> Season.getXpBoostPercent()).orElse(0);
            xpBoostPct += seasonBoost;
        }
        // EGC Pass: небольшой XP-буст для подписчиков (аддитивно к остальным), см. UserService.EGC_PASS_XP_BOOST_PCT.
        int egcXpPct = userService.isEgcPassActive(user) ? UserService.EGC_PASS_XP_BOOST_PCT : 0;
        xpBoostPct += egcXpPct;
        // Порядок как у монет выше: сначала кривая убывания (repeatableNoCooldown-квесты), потом
        // проценты буста уже от осевшего значения — не от номинала.
        long decayedXp = Math.max(1, Math.round(baseXp * xpDecayFactor));
        long adjustedXp = decayedXp + (decayedXp * xpBoostPct / 100);
        // Доля именно подписки — разность с расчётом без неё (у обоих целочисленное деление, так что сумма сходится).
        long egcPassXpBonus = egcXpPct > 0
                ? (decayedXp * xpBoostPct / 100) - (decayedXp * (xpBoostPct - egcXpPct) / 100)
                : 0;

        return new RewardPreview(adjustedXp, adjustedCoins, diminished, xpBoostPct > 0,
                egcPassBonusCoins, egcPassXpBonus, boostBonusCoins);
    }

    /** Стартовый буст новичка (17.12.2026, владелец): игровые квесты в первые 5 дней после регистрации платят в 6 раз больше,
     *  но не более 15 000 EXC за всё время буста. Партнёрские, UGC и квесты на подписку не затрагиваются. Выключатель: app_settings 'novice.boost.off' = true. */
    static final int NOVICE_BOOST_DAYS = 5;
    static final int NOVICE_BOOST_FACTOR = 6;
    static final long NOVICE_BOOST_CAP_EXC = 15_000;

    private long noviceStartBoost(AppUser user, Quest quest, long coins) {
        try {
            if (user == null || user.getCreatedAt() == null || coins <= 0) {
                return coins;
            }
            if (quest.isSponsored() || quest.isExternalAutoApprove() || quest.getExternalOfferId() != null
                    || quest.getChannelCheckChatId() != null
                    || !ru.gamebot.platform.config.GameRewardCut.isGame(quest.getGameName())) {
                return coins;
            }
            if (!user.getCreatedAt().plusDays(NOVICE_BOOST_DAYS).isAfter(LocalDateTime.now())) {
                return coins;
            }
            if (appSettingRepository.findById("novice.boost.off").map(x -> "true".equalsIgnoreCase(x.getValue())).orElse(false)) {
                return coins;
            }
            long earned = questSubmissionRepository.sumApprovedGameCoinsSince(user, user.getCreatedAt());
            long room = NOVICE_BOOST_CAP_EXC - earned;
            if (room <= coins) {
                return coins;
            }
            return Math.min(coins * NOVICE_BOOST_FACTOR, room);
        } catch (Exception e) {
            log.warn("noviceStartBoost failed for quest {}", quest == null ? null : quest.getId(), e);
            return coins;
        }
    }

    public record XpOverpayEntry(AppUser user, long overpayXp, int affectedSubmissions) {}

    /** Аудит/коррекция переплаты XP на repeatableNoCooldownEligible-квесте за период ДО фикса
     *  2026-09-23 (см. implementation_log), когда кривая убывания сдерживала только EXC, а XP
     *  всегда начислялся полным номиналом. Восстанавливает историческую позицию n каждой заявки
     *  внутри её собственного скользящего окна ПО ВРЕМЕНИ (updatedAt = момент одобрения, тот же
     *  якорь, что использовал живой countApprovedByUserAndQuestSince на момент расчёта) — то есть
     *  какой decayFactor реально должен был применяться к XP этой заявки, если бы фикс уже
     *  действовал тогда. EXC не трогается — та часть считалась верно всегда.
     *
     *  Ключевой трюк: не нужно знать, какой буст (SinkShop/Battle Pass) действовал в момент
     *  одобрения — сохранённый awardedXp УЖЕ включает его (awardedXp = baseXp × (1+boost%), т.к.
     *  decayFactor тогда ошибочно был 1.0). Верная величина = awardedXp × decayFactor(n) — буст
     *  сокращается, коррекция становится чисто пропорциональной, без реконструкции истории бустов.
     *
     *  apply=false — только считает и возвращает отчёт, ничего не пишет в БД (для предпросмотра
     *  перед реальным применением, см. admin:squads-стиль confirm-флоу в GamePlatformBot).
     *  apply=true — @Transactional, списывает переплату с AppUser.xp (не трогает weeklyXp — тот
     *  сбрасывается штатно по расписанию, отдельно корректировать не стали, см. implementation_log). */
    @Transactional
    public List<XpOverpayEntry> auditNoCooldownXpOverpay(Quest quest, boolean apply) {
        if (quest.getTargetPeriodCeiling() == null || quest.getTargetPeriodCeiling() <= 0) {
            return List.of();
        }
        double decayBase = 1.0 - (double) quest.getRewardCoins() / quest.getTargetPeriodCeiling();
        boolean weekly = quest.getRewardDecayWindow() == ru.gamebot.platform.domain.enums.RewardDecayWindow.WEEKLY;

        List<QuestSubmission> approved = questSubmissionRepository
                .findAllByQuestAndStatusOrderByUpdatedAtAsc(quest, SubmissionStatus.APPROVED);

        java.util.Map<Long, List<QuestSubmission>> byUserId = new java.util.LinkedHashMap<>();
        for (QuestSubmission s : approved) {
            byUserId.computeIfAbsent(s.getUser().getTelegramId(), k -> new java.util.ArrayList<>()).add(s);
        }

        List<XpOverpayEntry> result = new java.util.ArrayList<>();
        for (List<QuestSubmission> subs : byUserId.values()) {
            long totalOverpay = 0;
            int affected = 0;
            for (int i = 0; i < subs.size(); i++) {
                QuestSubmission s = subs.get(i);
                LocalDateTime windowStart = weekly ? s.getUpdatedAt().minusWeeks(1) : s.getUpdatedAt().minusHours(24);
                long n = 0;
                for (int j = 0; j < i; j++) {
                    if (!subs.get(j).getUpdatedAt().isBefore(windowStart)) n++;
                }
                double decayFactor = Math.pow(decayBase, n);
                long storedXp = s.getAwardedXp() != null ? s.getAwardedXp() : quest.getRewardXp();
                long correctXp = Math.max(1, Math.round(storedXp * decayFactor));
                long overpay = storedXp - correctXp;
                if (overpay > 0) {
                    totalOverpay += overpay;
                    affected++;
                    if (apply) {
                        s.setAwardedXp(correctXp);
                        questSubmissionRepository.save(s);
                    }
                }
            }
            if (totalOverpay > 0) {
                AppUser user = subs.get(0).getUser();
                if (apply) {
                    AppUser locked = appUserRepository.findByIdForUpdate(user.getId()).orElse(user);
                    locked.setXp(Math.max(0, locked.getXp() - totalOverpay));
                    appUserRepository.save(locked);
                }
                result.add(new XpOverpayEntry(user, totalOverpay, affected));
            }
        }
        result.sort((a, b) -> Long.compare(b.overpayXp(), a.overpayXp()));
        return result;
    }

    public record WeeklyXpOverpayEntry(AppUser user, long weeklyOverpayXp, int affectedSubmissions) {}

    /** Догоняющая коррекция weeklyXp ПОСЛЕ того, как auditNoCooldownXpOverpay уже применён (apply=true) —
     *  тот метод сознательно не трогал weeklyXp (см. его javadoc), но пользователь 2026-09-23 попросил
     *  откатить и его — влияет на «Зал славы» и недельный рейтинг отрядов (squadWeeklyXp суммирует
     *  weeklyXp участников живьём, отдельно ничего чинить не нужно).
     *
     *  НЕ дублирует логику auditNoCooldownXpOverpay напрямую — после первого apply=true поле
     *  s.getAwardedXp() уже содержит ИСПРАВЛЕННОЕ значение (correctXp), не исходную переплату.
     *  Повторный вызов старого метода задвоил бы decay. Вместо этого здесь используется обратный
     *  пересчёт: originalXp = round(текущий correctXp / decayFactor) — decayFactor восстанавливается
     *  из тех же временных меток (не зависит от того, что записано в awardedXp), так что переплата
     *  вычисляется заново без потери точности, даже после того как xp/awardedXp уже поправлены.
     *
     *  Затрагивает только заявки, одобренные ПОСЛЕ последнего недельного сброса (понедельник 00:00) —
     *  более ранние уже давно попали в прошлый сброс, их weeklyXp с тех пор не при делах. */
    @Transactional
    public List<WeeklyXpOverpayEntry> auditNoCooldownWeeklyXpOverpay(Quest quest, boolean apply) {
        if (quest.getTargetPeriodCeiling() == null || quest.getTargetPeriodCeiling() <= 0) {
            return List.of();
        }
        double decayBase = 1.0 - (double) quest.getRewardCoins() / quest.getTargetPeriodCeiling();
        boolean weekly = quest.getRewardDecayWindow() == ru.gamebot.platform.domain.enums.RewardDecayWindow.WEEKLY;
        LocalDateTime resetBoundary = LocalDateTime.now().toLocalDate()
                .with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY))
                .atStartOfDay();

        List<QuestSubmission> approved = questSubmissionRepository
                .findAllByQuestAndStatusOrderByUpdatedAtAsc(quest, SubmissionStatus.APPROVED);

        java.util.Map<Long, List<QuestSubmission>> byUserId = new java.util.LinkedHashMap<>();
        for (QuestSubmission s : approved) {
            byUserId.computeIfAbsent(s.getUser().getTelegramId(), k -> new java.util.ArrayList<>()).add(s);
        }

        List<WeeklyXpOverpayEntry> result = new java.util.ArrayList<>();
        for (List<QuestSubmission> subs : byUserId.values()) {
            long totalWeeklyOverpay = 0;
            int affected = 0;
            for (int i = 0; i < subs.size(); i++) {
                QuestSubmission s = subs.get(i);
                if (s.getUpdatedAt().isBefore(resetBoundary)) {
                    continue; // до последнего сброса — weeklyXp этой заявки уже не в игре
                }
                LocalDateTime windowStart = weekly ? s.getUpdatedAt().minusWeeks(1) : s.getUpdatedAt().minusHours(24);
                long n = 0;
                for (int j = 0; j < i; j++) {
                    if (!subs.get(j).getUpdatedAt().isBefore(windowStart)) n++;
                }
                double decayFactor = Math.pow(decayBase, n);
                long currentAwarded = s.getAwardedXp() != null ? s.getAwardedXp() : quest.getRewardXp();
                if (decayFactor <= 0) {
                    continue;
                }
                long originalXp = Math.round(currentAwarded / decayFactor);
                long weeklyOverpay = originalXp - currentAwarded;
                if (weeklyOverpay > 0) {
                    totalWeeklyOverpay += weeklyOverpay;
                    affected++;
                }
            }
            if (totalWeeklyOverpay > 0) {
                AppUser user = subs.get(0).getUser();
                if (apply) {
                    AppUser locked = appUserRepository.findByIdForUpdate(user.getId()).orElse(user);
                    locked.setWeeklyXp(Math.max(0, locked.getWeeklyXp() - totalWeeklyOverpay));
                    appUserRepository.save(locked);
                }
                result.add(new WeeklyXpOverpayEntry(user, totalWeeklyOverpay, affected));
            }
        }
        result.sort((a, b) -> Long.compare(b.weeklyOverpayXp(), a.weeklyOverpayXp()));
        return result;
    }

    /**
     * Перегрузка для квестов типа PURCHASE (externalTargetType) — например, покупка в магазине ключей/донат-сервисе.
     * Сумма из постбека сверяется с externalMinPaymentRub квеста; если меньше порога — конверсия игнорируется,
     * возвращается null. Для REGISTRATION-квестов сумма не проверяется, вызывается обычное одобрение.
     */
    @Transactional
    public QuestSubmission approveExternalConversion(AppUser user, Quest quest, Long paymentRub) {
        if ("PURCHASE".equals(quest.getExternalTargetType())) {
            Long minPayment = quest.getExternalMinPaymentRub();
            if (minPayment != null && (paymentRub == null || paymentRub < minPayment)) {
                return null;
            }
        }
        return approveExternalConversion(user, quest);
    }

    /**
     * Одобрение внешнего (auto-approve) квеста по постбеку от партнёрской сети.
     * Идемпотентно: если у пользователя уже есть APPROVED-заявка по этому квесту — просто возвращает её,
     * повторный постбек (ретрай сети) EXC повторно не начислит. Если пользователь квест не брал —
     * заявка создаётся автоматически, подтверждение партнёра важнее локального шага "Взять квест".
     */
    @Transactional
    public QuestSubmission approveExternalConversion(AppUser user, Quest quest) {
        QuestSubmission latest = getLatestSubmission(user, quest);
        if (latest == null) {
            latest = createDraftSubmission(user, quest);
        }
        if (latest.getStatus() == SubmissionStatus.APPROVED) {
            return latest;
        }
        return approveSubmission(latest.getId());
    }

    @Transactional
    public QuestSubmission approveSubmission(Long submissionId) {
        return approveSubmission(submissionId, null);
    }

    /** Квест с отдельной оплатой каждого шага («Родина РП»): последний шаг закрывает квест обычным одобрением, но начисляет только свою сумму,
     *  а не всю награду квеста (прошлые шаги уже оплачены по отдельности). */
    @Transactional
    public QuestSubmission approveStagedSubmission(Long submissionId, long lastStageCoins) {
        return approve(submissionId, null, lastStageCoins);
    }

    /** viewsTier - ступень просмотров UGC-квеста (см. UGC_VIEW_TIER_COINS); null = обычная награда квеста. */
    @Transactional
    public QuestSubmission approveSubmission(Long submissionId, Integer viewsTier) {
        return approve(submissionId, viewsTier, null);
    }

    private QuestSubmission approve(Long submissionId, Integer viewsTier, Long baseOverride) {
        QuestSubmission submission = getSubmission(submissionId);
        if (submission.getStatus() == SubmissionStatus.APPROVED) {
            return submission;
        }

        AppUser user = submission.getUser();
        Quest quest = submission.getQuest();

        // Считаем награду ДО смены статуса на APPROVED, чтобы Hibernate-flush не включил
        // текущую заявку в COUNT-запрос и не сбил счётчик недельного лимита
        // War Thunder, Enlisted, Crossout: сумма зависит от страны игрока
        Long override = baseOverride != null || !ForeignGames.isForeign(quest) ? baseOverride : Long.valueOf(ForeignGames.units(user, quest.getExternalOfferId()));
        RewardPreview reward = computeReward(user, quest, override != null ? override : ugcTierCoins(quest, viewsTier));
        long adjustedCoins = reward.coins();
        long adjustedXp = reward.xp();
        // аванс за регистрацию уже отдан по «ожидающей» конверсии - здесь только остаток
        if ("landing".equals(quest.getExternalNetwork())) {
            long advance = appSettingRepository.findById(GameStageRewardService.advanceKey(quest.getExternalOfferId(), user.getId()))
                    .map(x -> Long.parseLong(x.getValue())).orElse(0L);
            adjustedCoins = Math.max(0, adjustedCoins - Math.min(advance, (long) quest.getRewardCoins()));
        }
        // Подписка на канал спонсора: часть EXC удерживается до проверки «остался в канале» (см. releaseHeldReward / forfeitHeldReward).
        // Спонсорский бюджет резервируется целиком сразу; на выплату сейчас идёт adjustedCoins, в бюджете учитывается grossCoins.
        long grossCoins = adjustedCoins;
        long heldCoins = 0;
        int holdPercent = quest.getChannelCheckChatId() != null && quest.getChannelHoldPercent() != null
                ? Math.max(0, Math.min(90, quest.getChannelHoldPercent())) : 0;
        if (holdPercent > 0 && grossCoins > 1) {
            heldCoins = Math.max(1, grossCoins * holdPercent / 100);
            adjustedCoins = grossCoins - heldCoins;
        }
        // Фиксируем против месячного потолка ровно здесь — в момент фактического начисления,
        // не в превью (computeReward вызывается и для модераторского превью, и для уведомлений,
        // это бы задвоило счётчик).
        userService.recordEgcPassBoost(user, reward.egcPassBonusCoins());

        // Пилот «UGC в EXCASH» (21.11.2026): от 500 просмотров часть награды, оплачиваемую клубом, уходит в EXCASH с удержанием 3 дня; ошибка пилота не должна ломать начисление
        long ugcExcash = 0;
        if (heldCoins == 0 && isUgcQuest(quest) && !quest.isSponsored() && viewsTier != null) {
            try {
                ugcExcash = ugcPilotService.planExcash(user, quest, viewsTier,
                        Math.max(0, grossCoins - reward.egcPassBonusCoins() - reward.boostBonusCoins()));
            } catch (Exception e) {
                log.warn("UGC pilot planExcash failed for submission {}, paying in EXC", submissionId, e);
                ugcExcash = 0;
            }
        }
        if (isUgcQuest(quest) && viewsTier != null) {
            submission.setViewsTier(viewsTier);
        }
        submission.setStatus(SubmissionStatus.APPROVED);
        submission.setModeratorComment("Принято. Отличная работа!");
        submission.setUpdatedAt(LocalDateTime.now());
        submission.setCompletionDisplayId(questSubmissionRepository.findMaxCompletionDisplayId() + 1);

        // Фиксируем рублёвый эквивалент по HR на момент одобрения
        double currentHR = healthRatioService.getCurrentRatio();
        long fixedRub = Math.round((adjustedCoins - ugcExcash) * currentHR / 100.0);
        submission.setFixedRubValue(fixedRub);
        submission.setAwardedCoins(adjustedCoins);
        submission.setApprovedAt(LocalDateTime.now());
        submission.setAwardedXp(adjustedXp);
        submission.setAwardedEgcPassBonusCoins(reward.egcPassBonusCoins());
        submission.setAwardedEgcPassBonusXp(reward.egcPassXpBonus());
        long sponsorShare = Math.max(0, grossCoins - reward.egcPassBonusCoins() - reward.boostBonusCoins());
        if (heldCoins > 0) {
            submission.setHeldCoins(heldCoins);
            submission.setHeldSponsorExc(grossCoins == 0 ? 0 : sponsorShare * heldCoins / grossCoins);
            submission.setHeldStatus("PENDING");
            int holdDays = quest.getChannelHoldDays() != null && quest.getChannelHoldDays() > 0 ? quest.getChannelHoldDays() : 7;
            submission.setHeldReleaseAt(LocalDateTime.now().plusDays(holdDays));
        }

        if (ugcExcash > 0) {
            submission.setHeldCoins(ugcExcash);
            submission.setHeldSponsorExc(0L);
            submission.setHeldStatus(UgcPilotService.HELD);
            submission.setHeldReleaseAt(LocalDateTime.now().plusDays(UgcPilotService.HOLD_DAYS));
        }

        // 3.5 3000 EXC bonus on first quest (before completedQuests increment)
        userService.grantFirstQuestReferralBonus(user);

        // Спонсорский баланс (18.11.2026, за выключателем): награда банковской миссии и внешнего партнёрского квеста, оплаченная спонсором, идёт на спонсорский баланс
        // без бонуса уровня; бонусы EGC Pass и бусты (платит клуб) - на игровой баланс, как раньше. Квесты с удержанием части награды (подписки на каналы) сюда не относятся.
        long sponsorCredit = (heldCoins == 0 && sponsorBalanceService.applies(quest)) ? Math.max(0, Math.min(adjustedCoins, sponsorShare)) : 0;
        userService.addReward(user, adjustedXp, adjustedCoins - sponsorCredit - ugcExcash, ExcTransactionService.QUEST,
                quest.getTitle() + " (" + quest.getGameName() + ")");
        if (sponsorCredit > 0 && withdrawBudgetService.limitOnly(quest)) {
            // только лимит (25.12.2026, владелец); без try: если лимит не записался, одобрение откатывается и постбек придёт ещё раз
            withdrawBudgetService.grantForSponsorQuest(user.getId(), quest.getGameName(), sponsorCredit, submission.getId());
        } else if (sponsorCredit > 0) {
            sponsorExcTx.creditSponsor(user, sponsorCredit, ExcTransactionService.QUEST, quest.getTitle() + " (" + quest.getGameName() + ")");
            try {
                withdrawBudgetService.grantForSponsorQuest(user.getId(), quest.getGameName(), sponsorCredit, submission.getId()); // рубли за спонсорский квест - и в лимит вывода (22.12.2026)
            } catch (Exception e) {
                log.warn("Sponsor quest withdraw budget grant failed for user {}", user.getId(), e);
            }
        }

        // Колесо фортуны: берём ticketReward из квеста, если задан; иначе по категории
        int tickets = quest.getTicketReward() > 0 ? quest.getTicketReward()
                : switch (quest.getCategory() == null ? "" : quest.getCategory()) {
                    case "Лёгкие" -> 1;
                    case "Средние" -> 2;
                    case "Сложные" -> 3;
                    default -> 1;
                };
        wheelService.addTickets(user, tickets, "Квест: " + quest.getTitle());
        // Обещанный сообщением «вернись и выполни квест» бонус за возвращение - выдаём здесь, на реальном возврате
        userService.claimDormancyReturnBonus(user);
        user.setCompletedQuests(user.getCompletedQuests() + 1);
        // Первый одобренный квест: предлагаем анкету (возраст и страна из номера) за награду (10.11.2026; без возраста нельзя понять, кому показывать партнёрство)
        if (user.getCompletedQuests() == 1 && user.getAboutPromptedAt() == null
                && (user.getAge() == null || !RewardService.hasPhoneCountry(user))) {
            user.setAboutPromptedAt(LocalDateTime.now());
            eventPublisher.publishEvent(new ru.gamebot.platform.event.AboutPromptEvent(this, user.getTelegramId(), false));
        }
        userService.markDailyTask(user, UserService.DAILY_TASK_QUEST);
        user.setFixedRubBalance(user.getFixedRubBalance() + fixedRub);
        submission.setUser(user);
        questSubmissionRepository.save(submission);

        // Track sponsored quest spend
        if (quest.isSponsored() && quest.getSponsorId() != null) {
            // Спонсору засчитываем только награду за квест (после недельного снижения): бонус подписки EGC Pass
            // и EXC-бусты клуб платит из своего кармана (уровневый бонус сюда и раньше не входил) — иначе бюджет
            // спонсора тратился бы на привилегии, которых он не покупал.
            sponsorService.recordSpend(quest.getSponsorId(), sponsorShare);
            // Оплаченное число подписчиков набрано (спонсор платит за подписчика): закрываем кампанию, не дожидаясь исчерпания бюджета.
            // Текущая заявка уже сохранена как APPROVED выше, поэтому COUNT её включает - «+1» не нужен.
            // Ручные спонсорские квесты (без автопроверки) с реальным оплаченным лимитом (меньше 10 000, как «заглушка» старых квестов) закрываются так же
            boolean paidLimit = quest.getChannelCheckChatId() != null || (quest.getParticipantLimit() != null && quest.getParticipantLimit() < 10_000);
            if (paidLimit && quest.getParticipantLimit() != null && quest.getParticipantLimit() > 0
                    && questSubmissionRepository.countApprovedByQuest(quest) >= quest.getParticipantLimit()) {
                sponsorService.finishCampaign(quest.getSponsorId(), "набрано " + quest.getParticipantLimit() + " подписчиков");
            }
        }

        // 3.5 Referral bonus: 10% of EXC earned by referred in first 30 days
        grantReferralBonus(user, adjustedCoins - ugcExcash);
        notifyReferrerSecondQuestSignal(user);

        // Квест сезонного события: проверка порогов 80%/100% потолка затрат (ошибка здесь не должна ломать начисление).
        seasonalEventService.onQuestApproved(quest);
        // Предложения после наград (RewardOfferService): уходят после коммита и с задержкой, чтобы не обгонять «Квест засчитан»
        eventPublisher.publishEvent(new ru.gamebot.platform.event.QuestRewardedEvent(this, user.getId(), submission.getId()));

        return submission;
    }

    /** Чисто информационный сигнал рефереру на ВТОРОМ одобренном квесте приглашённого — без начисления,
     *  разовый бонус уже выплачен на первом (grantFirstQuestReferralBonus). См.
     *  ReferralSecondQuestSignalEvent — усиливает видимость уже существующей механики отчислений. */
    private void notifyReferrerSecondQuestSignal(AppUser invitedUser) {
        if (invitedUser.getCompletedQuests() != 2) {
            return;
        }
        Long referrerTelegramId = invitedUser.getReferredByTelegramId();
        if (referrerTelegramId == null || referrerTelegramId.equals(invitedUser.getTelegramId())) {
            return;
        }
        eventPublisher.publishEvent(new ru.gamebot.platform.event.ReferralSecondQuestSignalEvent(
                this, referrerTelegramId, invitedUser.getNickname()));
    }

    private void grantReferralBonus(AppUser invitedUser, long earnedCoins) {
        Long referrerTelegramId = invitedUser.getReferredByTelegramId();
        if (referrerTelegramId == null) {
            return;
        }
        // Fix 3: prevent self-referral (multi-account farming)
        if (referrerTelegramId.equals(invitedUser.getTelegramId())) {
            return;
        }
        // Первый квест без подписки на канал (2026-10-10): процент с заработка идёт только за активированных
        // (подписанных) игроков - иначе фарм через рефералку без подписки.
        if (!invitedUser.isRegistrationCompleted()) {
            return;
        }
        AppUser referrer = appUserRepository.findByTelegramId(referrerTelegramId).orElse(null);
        if (referrer == null) {
            return;
        }
        // Одобренный квест сам по себе доказывает текущую активность — жёсткого дедлайна от даты
        // регистрации больше нет (комиссия платится, пока приглашённый активен, без ограничения по
        // числу дней). Молча возобновляем флаг, если до этого он считался "пропавшим" — без события,
        // повторное уведомление о возобновлении сознательно не шлём.
        if (!invitedUser.isReferralActive()) {
            invitedUser.setReferralActive(true);
        }
        int referralPercent = userService.isEgcPassActive(referrer) ? REFERRAL_BONUS_PERCENT_PASS : REFERRAL_BONUS_PERCENT;
        long bonus = Math.max(1, earnedCoins * referralPercent / 100);
        UserService.RewardGrant grant = userService.addReward(referrer, 0, bonus, ExcTransactionService.REFERRAL,
                referralPercent + "% с квеста реферала " + invitedUser.getNickname());
        referrer.setReferralEarnedExc(referrer.getReferralEarnedExc() + grant.totalExc());
        appUserRepository.save(referrer);
    }

    /** Срок удержания вышел, игрок остался в канале: выплачиваем удержанную часть (идемпотентно по heldStatus). */
    @Transactional
    public QuestSubmission releaseHeldReward(Long submissionId) {
        QuestSubmission submission = getSubmission(submissionId);
        if (!"PENDING".equals(submission.getHeldStatus()) || submission.getHeldCoins() == null) {
            return submission;
        }
        AppUser user = submission.getUser();
        Quest quest = submission.getQuest();
        long held = submission.getHeldCoins();
        UserService.RewardGrant grant = userService.addReward(user, 0, held, ExcTransactionService.QUEST,
                "Остался в канале: " + quest.getTitle() + " (" + quest.getGameName() + ")");
        long fixedRub = Math.round(held * healthRatioService.getCurrentRatio() / 100.0);
        user.setFixedRubBalance(user.getFixedRubBalance() + fixedRub);
        submission.setUser(user);
        submission.setFixedRubValue((submission.getFixedRubValue() == null ? 0 : submission.getFixedRubValue()) + fixedRub);
        submission.setAwardedCoins((submission.getAwardedCoins() == null ? 0 : submission.getAwardedCoins()) + held);
        submission.setHeldStatus("RELEASED");
        submission.setUpdatedAt(LocalDateTime.now());
        questSubmissionRepository.save(submission);
        grantReferralBonus(user, held);
        return submission;
    }

    /** Игрок не удержался в канале к сроку: удержанная часть не выплачивается, оплаченная спонсором доля возвращается в его бюджет. */
    @Transactional
    public QuestSubmission forfeitHeldReward(Long submissionId) {
        QuestSubmission submission = getSubmission(submissionId);
        if (!"PENDING".equals(submission.getHeldStatus())) {
            return submission;
        }
        submission.setHeldStatus("FORFEITED");
        submission.setUpdatedAt(LocalDateTime.now());
        questSubmissionRepository.save(submission);
        Quest quest = submission.getQuest();
        if (quest.getSponsorId() != null && submission.getHeldSponsorExc() != null) {
            sponsorService.refundSpend(quest.getSponsorId(), submission.getHeldSponsorExc());
        }
        return submission;
    }

    /** Спонсорская кампания квеста «подпишись на канал» действительно закрыта: завершена (sponsors.active = false: вручную, по бюджету или по лимиту)
     *  либо одобрено оплаченное число подписчиков. Одного лишь quests.active = false недостаточно: этот флаг мог погаснуть по постороннему поводу
     *  (так сидер гасил квест при каждом рестарте), а игрок, уже взявший квест, ни при чём - ему честно проверяем подписку. */
    public boolean isChannelCampaignClosed(Quest quest) {
        if (quest.getChannelCheckChatId() == null) {
            return !quest.isActive();
        }
        if (quest.getSponsorId() != null) {
            var sponsor = sponsorService.findById(quest.getSponsorId());
            if (sponsor.isPresent() && !sponsor.get().isActive()) {
                return true;
            }
        }
        return quest.getParticipantLimit() != null && quest.getParticipantLimit() > 0
                && countOccupiedByQuest(quest) >= quest.getParticipantLimit();
    }

    /** Квесты «подпишись на канал» по этому чату (для событий chat_member). */
    public List<Quest> findChannelCheckQuests(String chatId) {
        return questRepository.findAllByChannelCheckChatId(chatId);
    }

    /** Бот увидел выход игрока из канала спонсора. Возвращает true, если это первый выход по заявке (повторно не уведомляем). */
    @Transactional
    public boolean markChannelLeft(Long submissionId) {
        QuestSubmission submission = getSubmission(submissionId);
        if (submission.getChannelLeftAt() != null) {
            return false;
        }
        submission.setChannelLeftAt(LocalDateTime.now());
        questSubmissionRepository.save(submission);
        return true;
    }

    @Transactional
    public void markChannelRejoined(Long submissionId) {
        QuestSubmission submission = getSubmission(submissionId);
        if (submission.getChannelLeftAt() != null) {
            submission.setChannelLeftAt(null);
            questSubmissionRepository.save(submission);
        }
    }

    @Transactional
    public QuestSubmission rejectSubmission(Long submissionId, String moderatorComment) {
        return rejectSubmission(submissionId, moderatorComment, null, null);
    }

    /**
     * Отклонение с фиксацией причины и модератора — для быстрых кнопок отклонения и ручного ввода причины.
     * reasonCode/moderatorTelegramId остаются null для AI-автоотклонения (двухпараметровый вызов выше) —
     * там причина уже зафиксирована в aiReason/reviewedBy.
     */
    @Transactional
    public QuestSubmission rejectSubmission(Long submissionId, String moderatorComment,
                                             RejectionReasonCode reasonCode, Long moderatorTelegramId) {
        QuestSubmission submission = getSubmission(submissionId);
        giveReworkTime(submission);
        submission.setStatus(SubmissionStatus.REJECTED);
        submission.setModeratorComment(moderatorComment);
        submission.setRejectionReasonCode(reasonCode);
        submission.setModeratorTelegramId(moderatorTelegramId);
        submission.setUpdatedAt(LocalDateTime.now());
        return questSubmissionRepository.save(submission);
    }

    @Transactional
    public QuestSubmission requestClarification(Long submissionId) {
        QuestSubmission submission = getSubmission(submissionId);
        giveReworkTime(submission);
        submission.setStatus(SubmissionStatus.NEEDS_INFO);
        submission.setModeratorComment("Нужны уточнения. Пожалуйста, отправьте более понятный отчёт.");
        submission.setUpdatedAt(LocalDateTime.now());
        return questSubmissionRepository.save(submission);
    }

    /** У игрока есть одобренный партнёрский квест (ОТП, Т-Банк Black, Т-Мобайл SIM): открывает рублёвый вывод сверх порога без карты. */
    public boolean hasApprovedPartnerQuest(Long userId) {
        for (WithdrawalPartners.Bank bank : WithdrawalPartners.ALL) {
            if (hasApprovedPartnerQuest(userId, bank.mission().gameName())) return true;
        }
        return false;
    }

    /** Одобренный партнёрский квест игрока по конкретной миссии (игра gameName): он реферал именно этого банка. */
    public boolean hasApprovedPartnerQuest(Long userId, String gameName) {
        // С 10.11.2026 (владелец): партнёр - игрок, у которого квест одобрен И банк выплатил бонус (начислен /otpbonus или кнопкой «Банк выплатил»); до выплаты банка курс 100% не включается (защита фонда)
        return questSubmissionRepository.countBonusPaid(userId, gameName) > 0;
    }

    /** Последняя одобренная заявка игрока по партнёрской миссии игры gameName (для суммы бонуса по условиям на момент взятия квеста); null - нет. */
    public QuestSubmission latestApprovedPartnerSubmission(Long userId, String gameName) {
        return questSubmissionRepository.findApprovedByUserAndGame(userId, gameName).stream().findFirst().orElse(null);
    }

    /** Отказ банка (19.11.2026): отмечает последнюю одобренную (иначе последнюю неотменённую) заявку игрока по миссии игры gameName как «банк не подтвердил». false - заявки нет. */
    @Transactional
    public boolean markBankDeclined(Long userId, String gameName) {
        closeLeadgidHolds(userId, gameName, ru.gamebot.platform.domain.model.PartnerHold.REVOKED);
        List<QuestSubmission> list = questSubmissionRepository.findApprovedByUserAndGame(userId, gameName);
        if (list.isEmpty()) list = questSubmissionRepository.findNotCancelledByUserAndGame(userId, gameName);
        if (list.isEmpty()) return false;
        QuestSubmission sub = list.get(0);
        sub.setBankDeclinedAt(LocalDateTime.now());
        questSubmissionRepository.save(sub);
        return true;
    }

    /** Сколько EXCASH игрок получит после подтверждения партнёра (банка или игрового партнёра): заявки банковских миссий с клубной наградой в EXCASH, где менеджер уже проверил первую часть (APPROVED),
     *  а выплата ещё не отмечена и отказа банка нет. По одной заявке на квест (последняя). Строка «⏳ Ждёт подтверждения банка» на экране «Баланс». */
    public long heldGameUnits(AppUser user) {
        if (!withdrawBudgetService.sponsorLimitShown()) return 0;
        return partnerHoldRepository.findByTelegramIdAndHoldStateOrderByCreatedAtDesc(user.getTelegramId(), ru.gamebot.platform.domain.model.PartnerHold.HELD)
                .stream().filter(h -> !LEADGID_NETWORK.equals(h.getNetwork())).mapToLong(h -> h.getAmountUnits()).sum();
    }

    public long pendingClubExcash(AppUser user) {
        long sum = 0;
        java.util.Set<Long> seen = new java.util.HashSet<>();
        for (QuestSubmission sb : questSubmissionRepository.findAllByUserOrderByCreatedAtDesc(user)) {
            Quest q = sb.getQuest();
            if (q == null || !seen.add(q.getId())) continue;
            PartnerMission pm = PartnerMissions.forQuest(q);
            if (pm == null || !pm.clubExcash() || pm.clubRewardRub() <= 0) continue;
            if (sb.getStatus() != SubmissionStatus.APPROVED || sb.getBonusPaidAt() != null || sb.getBankDeclinedAt() != null) continue;
            // по этой заявке уже есть запись от постбека банка: сумма (если ещё ждёт) считается ниже в sumHeld, второй раз не прибавляем
            if (partnerHoldRepository.findByNetworkAndActionId(LEADGID_NETWORK, leadgidHoldKey(sb.getId())).isPresent()) continue;
            sum += pm.clubRewardRub() * 100L + Math.max(0, pm.compensationExc());
        }
        // игровые партнёры (09.12.2026): засчитанные квесты, которые партнёр ещё не подтвердил
        sum += partnerHoldRepository.sumHeld(user.getTelegramId());
        sum -= heldGameUnits(user); // игровые партнёры «только лимит» показываются у лимита, не у баланса
        return sum;
    }

    private static final String LEADGID_NETWORK = "leadgid";

    private static String leadgidHoldKey(Long submissionId) {
        return "sub-" + submissionId;
    }

    /** Постбек банка (LeadGid) по заявке: «ожидает» или «подтверждено» - сумма клуба появляется в «Скоро придёт», «отклонено» - убирается.
     *  Ничего не начисляет: награду по-прежнему выдаёт админ кнопкой, тогда запись закрывается (см. closeLeadgidHolds). Одна запись на заявку. */
    @Transactional
    public void syncLeadgidHold(Long submissionId, String statusNorm) {
        if (submissionId == null) return;
        QuestSubmission sb = questSubmissionRepository.findById(submissionId).orElse(null);
        if (sb == null || sb.getUser() == null || sb.getQuest() == null) return;
        PartnerMission pm = PartnerMissions.forQuest(sb.getQuest());
        if (pm == null || !pm.clubExcash() || pm.clubRewardRub() <= 0) return;
        if (sb.getBonusPaidAt() != null || sb.getBankDeclinedAt() != null) return;
        boolean rejected = ru.gamebot.platform.domain.model.LeadgidConversion.REJECTED.equals(statusNorm);
        boolean waiting = ru.gamebot.platform.domain.model.LeadgidConversion.PENDING.equals(statusNorm)
                || ru.gamebot.platform.domain.model.LeadgidConversion.APPROVED.equals(statusNorm);
        if (!rejected && !waiting) return;
        ru.gamebot.platform.domain.model.PartnerHold hold = partnerHoldRepository
                .findByNetworkAndActionId(LEADGID_NETWORK, leadgidHoldKey(submissionId)).orElse(null);
        if (hold == null) {
            hold = new ru.gamebot.platform.domain.model.PartnerHold();
            hold.setTelegramId(sb.getUser().getTelegramId());
            hold.setNetwork(LEADGID_NETWORK);
            hold.setActionId(leadgidHoldKey(submissionId));
            String title = pm.shortTitle();
            hold.setTitle(title.length() <= 120 ? title : title.substring(0, 120));
            hold.setAmountUnits(pm.clubRewardRub() * 100L + Math.max(0, pm.compensationExc()));
        }
        hold.setHoldState(rejected ? ru.gamebot.platform.domain.model.PartnerHold.REVOKED : ru.gamebot.platform.domain.model.PartnerHold.HELD);
        hold.setResolvedAt(rejected ? LocalDateTime.now() : null);
        partnerHoldRepository.save(hold);
    }

    /** Награда начислена или банк отказал: убираем «Скоро придёт» по заявкам этой игры. */
    private void closeLeadgidHolds(Long userId, String gameName, String state) {
        for (QuestSubmission sb : questSubmissionRepository.findNotCancelledByUserAndGame(userId, gameName)) {
            partnerHoldRepository.findByNetworkAndActionId(LEADGID_NETWORK, leadgidHoldKey(sb.getId())).ifPresent(h -> {
                if (ru.gamebot.platform.domain.model.PartnerHold.HELD.equals(h.getHoldState())) {
                    h.setHoldState(state);
                    h.setResolvedAt(LocalDateTime.now());
                    partnerHoldRepository.save(h);
                }
            });
        }
    }

    /** Бонус по партнёрской миссии игры gameName этому игроку уже начислялся (бейдж, защита от двойной выплаты). */
    public boolean isPartnerBonusPaid(Long userId, String gameName) {
        return questSubmissionRepository.countBonusPaid(userId, gameName) > 0;
    }

    /** Последняя неотменённая заявка игрока по партнёрской миссии игры gameName (для скина-награды по команде админа) или null. */
    public QuestSubmission findLatestPartnerSubmission(Long userId, String gameName) {
        List<QuestSubmission> list = questSubmissionRepository.findNotCancelledByUserAndGame(userId, gameName);
        return list.isEmpty() ? null : list.get(0);
    }

    /** Отмечает «бонус выплачен» на последней одобренной заявке игрока по миссии игры gameName. false - одобренной заявки нет (бонус начислен вручную без миссии). */
    @Transactional
    public boolean markPartnerBonusPaid(Long userId, String gameName) {
        // Схема «фарм + карта партнёра» (20.12.2026): первая подтверждённая банком карта этого банка открывает бюджет вывода (повторная отметка - нет)
        if (questSubmissionRepository.countBonusPaid(userId, gameName) == 0) {
            try {
                withdrawBudgetService.grantForMission(userId, gameName);
            } catch (Exception e) {
                log.warn("Withdraw budget grant failed for {} / {}", userId, gameName, e);
            }
        }
        closeLeadgidHolds(userId, gameName, ru.gamebot.platform.domain.model.PartnerHold.RELEASED);
        List<QuestSubmission> approved = questSubmissionRepository.findApprovedByUserAndGame(userId, gameName);
        if (approved.isEmpty()) {
            // С 09.11.2026 банковские квесты ведёт менеджер в личке, одобренной заявки может не быть. Выплату всё равно фиксируем на последней неотменённой заявке
            // (17.11.2026): иначе от неё не остаётся следа ни в воронке, ни в защите от повторной выплаты (hasBonusPaid). Возвращаем false: «одобренной заявки нет» (бейдж не отмечен).
            List<QuestSubmission> any = questSubmissionRepository.findNotCancelledByUserAndGame(userId, gameName);
            if (!any.isEmpty()) {
                QuestSubmission last = any.get(0);
                last.setBonusPaidAt(LocalDateTime.now());
                // 30.12.2026: у банковских карт отчётов нет - взятая заявка закрывается подтверждением банка
                PartnerMission card = PartnerMissions.forQuest(last.getQuest());
                if (last.getStatus() == SubmissionStatus.DRAFT && card != null && withdrawBudgetService.lockOn() && withdrawBudgetService.missionBudgetRub(card) > 0) {
                    last.setStatus(SubmissionStatus.APPROVED);
                }
                questSubmissionRepository.save(last);
            }
            return false;
        }
        QuestSubmission sub = approved.get(0);
        sub.setBonusPaidAt(LocalDateTime.now());
        questSubmissionRepository.save(sub);
        return true;
    }

    /** Состояние заказа карты банка-партнёра для экрана «Вывод» (20.12.2026): NONE - заявок нет, ORDERED - есть заявка, банк ещё не подтвердил и не отказал. */
    public enum CardOrderState { NONE, ORDERED }

    /** Статус банка для экрана «Выбрать банк»: PAID - карта подтверждена, ORDERED - ждёт банка, DECLINED - банк отказал, иначе "". */
    @Transactional(readOnly = true)
    public String bankStatus(AppUser user, PartnerMission pm) {
        boolean ordered = false;
        boolean declined = false;
        for (QuestSubmission s : questSubmissionRepository.findNotCancelledByUserAndGame(user.getId(), pm.gameName())) {
            if (s.getBonusPaidAt() != null) return "PAID";
            if (s.getStatus() == SubmissionStatus.DRAFT) continue;
            if (s.getBankDeclinedAt() != null) declined = true; else ordered = true;
        }
        return ordered ? "ORDERED" : declined ? "DECLINED" : "";
    }

    /** Статус заявки на карту для блока «Мои карты»: PAID / ORDERED / DRAFT (взято, но не оформлено) / DECLINED / "" (заявки нет). */
    @Transactional(readOnly = true)
    public String bankStatusFull(AppUser user, PartnerMission pm) {
        boolean draft = false, ordered = false, declined = false;
        for (QuestSubmission s : questSubmissionRepository.findNotCancelledByUserAndGame(user.getId(), pm.gameName())) {
            if (s.getBonusPaidAt() != null) return "PAID";
            if (s.getStatus() == SubmissionStatus.DRAFT) { draft = true; continue; }
            if (s.getBankDeclinedAt() != null) declined = true; else ordered = true;
        }
        return ordered ? "ORDERED" : draft ? "DRAFT" : declined ? "DECLINED" : "";
    }

    public record BankApplication(String status, java.time.LocalDateTime since) {}

    /** Статус и дата заявки на карту банка для экрана «Мои карты» (с самой ранней незакрытой заявки; PAID - с даты подтверждения, если известна). */
    @Transactional(readOnly = true)
    public BankApplication bankApplication(AppUser user, PartnerMission pm) {
        String status = bankStatusFull(user, pm);
        if (status.isEmpty()) return new BankApplication("", null);
        java.time.LocalDateTime since = null;
        for (QuestSubmission s : questSubmissionRepository.findNotCancelledByUserAndGame(user.getId(), pm.gameName())) {
            java.time.LocalDateTime t = "PAID".equals(status) && s.getBonusPaidAt() != null ? s.getBonusPaidAt() : s.getCreatedAt();
            if (t != null && (since == null || ("PAID".equals(status) ? t.isAfter(since) : t.isBefore(since)))) since = t;
        }
        return new BankApplication(status, since);
    }

    /** Банки, по которым у игрока есть заявка без подтверждения и без отказа (для экрана «Вывод»). */
    @Transactional(readOnly = true)
    public List<PartnerMission> cardOrderedMissions(AppUser user) {
        List<PartnerMission> result = new java.util.ArrayList<>();
        for (PartnerMission pm : PartnerMissions.ALL) {
            for (QuestSubmission s : questSubmissionRepository.findNotCancelledByUserAndGame(user.getId(), pm.gameName())) {
                if (s.getStatus() != SubmissionStatus.DRAFT && s.getBonusPaidAt() == null && s.getBankDeclinedAt() == null) {
                    result.add(pm);
                    break;
                }
            }
        }
        return result;
    }

    @Transactional(readOnly = true)
    public CardOrderState cardOrderState(AppUser user) {
        for (PartnerMission pm : PartnerMissions.ALL) {
            for (QuestSubmission s : questSubmissionRepository.findNotCancelledByUserAndGame(user.getId(), pm.gameName())) {
                if (s.getStatus() != SubmissionStatus.DRAFT && s.getBonusPaidAt() == null && s.getBankDeclinedAt() == null) {
                    return CardOrderState.ORDERED;
                }
            }
        }
        return CardOrderState.NONE;
    }

    /** Заявки по партнёрской миссии игры gameName, которые одобрены, но бонус ещё не начислен (кто ждёт выплаты банка), старые первыми. */
    public List<QuestSubmission> findAwaitingPartnerBonus(String gameName) {
        return questSubmissionRepository.findPartnerMissionOpen(gameName, LocalDateTime.now().minusDays(180)).stream()
                .filter(s -> s.getStatus() == SubmissionStatus.APPROVED && s.getBonusPaidAt() == null)
                .sorted(Comparator.comparing(s -> s.getUpdatedAt() == null ? LocalDateTime.MIN : s.getUpdatedAt()))
                .toList();
    }

    /** Партнёрская миссия: игрок нажал «Банк отправил мне 1 000 ₽» (ОТП). true - отметили первый раз (админам шлём уведомление), false - уже нажимал или заявка не одобрена. */
    @Transactional
    public boolean markBankPaidClaimed(Long submissionId, Long telegramId) {
        QuestSubmission sub = getSubmission(submissionId);
        if (sub.getUser() == null || !sub.getUser().getTelegramId().equals(telegramId)) {
            throw new IllegalArgumentException("Это не ваш квест.");
        }
        int mask = sub.getMissionRemindersSent();
        if (sub.getStatus() != SubmissionStatus.APPROVED || (mask & OtpMissionReminderService.BIT_BANK_CLAIMED) != 0) {
            return false;
        }
        sub.setMissionRemindersSent(mask | OtpMissionReminderService.BIT_BANK_CLAIMED);
        questSubmissionRepository.save(sub);
        return true;
    }

    /** «Вернуть на доработку» с конкретной причиной (миссия «ОТП Карта»): статус NEEDS_INFO, комментарий модератора - готовая или своя причина. */
    @Transactional
    public QuestSubmission requestClarification(Long submissionId, String comment) {
        QuestSubmission submission = getSubmission(submissionId);
        giveReworkTime(submission);
        submission.setStatus(SubmissionStatus.NEEDS_INFO);
        submission.setModeratorComment(comment);
        submission.setUpdatedAt(LocalDateTime.now());
        return questSubmissionRepository.save(submission);
    }

    @Transactional
    public QuestSubmission cancelSubmission(Long submissionId, AppUser user) {
        QuestSubmission submission = getSubmission(submissionId);
        if (!submission.getUser().getId().equals(user.getId())) {
            throw new IllegalArgumentException("Нет доступа.");
        }
        if (submission.getStatus() == SubmissionStatus.APPROVED) {
            throw new IllegalArgumentException("Одобренный квест нельзя отменить.");
        }
        if (submission.getStatus() == SubmissionStatus.CANCELLED) {
            throw new IllegalArgumentException("Квест уже отменён.");
        }
        // Отмена квеста, по которому ещё не отправлен отчёт (DRAFT) — значит игрок просто передумал
        // сразу после взятия, реальной работы/слота модерации это не потратило. Снимаем общий часовой
        // лимит "1 квест в час" (см. QuestService.java:467-473), иначе ошибочный выбор квеста надолго
        // блокирует взятие любого другого — пожаловался реальный игрок (2026-09-10).
        if (submission.getStatus() == SubmissionStatus.DRAFT) {
            user.setLastQuestTakenAt(null);
            appUserRepository.save(user);
        }
        submission.setStatus(SubmissionStatus.CANCELLED);
        submission.setUpdatedAt(LocalDateTime.now());
        return questSubmissionRepository.save(submission);
    }

    @Transactional
    public int resetActiveSubmissions(AppUser user) {
        List<QuestSubmission> active = questSubmissionRepository.findAllByUserOrderByCreatedAtDesc(user)
                .stream()
                .filter(s -> s.getStatus() == SubmissionStatus.DRAFT || s.getStatus() == SubmissionStatus.PENDING)
                .toList();
        for (QuestSubmission s : active) {
            s.setStatus(SubmissionStatus.CANCELLED);
            s.setUpdatedAt(LocalDateTime.now());
            questSubmissionRepository.save(s);
        }
        return active.size();
    }

    public long countReviewedByUser(AppUser user) {
        return questSubmissionRepository.countReviewedByUser(user);
    }

    public long countApprovedByUser(AppUser user) {
        return questSubmissionRepository.countApprovedByUser(user);
    }

    /** Сколько заявок взято на квест (для воронки спонсорского квеста: он одноразовый, заявка = игрок). */
    public long countTakenByQuest(Quest quest) {
        return questSubmissionRepository.countByQuest(quest);
    }

    public long countApprovedByQuest(Quest quest) {
        return questSubmissionRepository.countApprovedByQuest(quest);
    }

    /** Сколько мест занято: у заявок на карты банков (партнёрские миссии) - по взятым заявкам, у остальных квестов - по выполненным. */
    public long countOccupiedByQuest(Quest quest) {
        return PartnerMissions.forQuest(quest) != null
                ? questSubmissionRepository.countTakenByQuest(quest)
                : questSubmissionRepository.countApprovedByQuest(quest);
    }

    public long countApprovedSponsoredByUser(AppUser user) {
        return questSubmissionRepository.countApprovedSponsoredByUser(user);
    }

    public long sumEarnedCoinsByUser(AppUser user) {
        return questSubmissionRepository.sumIssuedCoinsByUser(user);
    }

    /** Сколько EXC игрок получил за одобренные квесты в окне (для расчёта «сколько добавил бы EGC Pass» на экране оффера). */
    public long approvedCoinsBetween(AppUser user, LocalDateTime from, LocalDateTime to) {
        return questSubmissionRepository.sumApprovedCoinsByUserBetween(user, from, to);
    }

    public List<QuestSubmission> findApprovedByUser(AppUser user) {
        return questSubmissionRepository.findAllApprovedByUserOrderByUpdatedAtDesc(user);
    }

    public List<QuestSubmission> findAllByUser(AppUser user) {
        return questSubmissionRepository.findAllByUserOrderByCreatedAtDesc(user);
    }

    public long countAllApproved() {
        return questSubmissionRepository.countAllApproved();
    }

    public long countApprovedSince(java.time.LocalDateTime since) {
        return questSubmissionRepository.countApprovedSince(since);
    }

    public long countModerated() {
        return questSubmissionRepository.countModerated();
    }

    public long sumAllIssuedCoins() {
        return questSubmissionRepository.sumAllIssuedCoins();
    }

    public String topGameName() {
        List<String> names = questSubmissionRepository.findTopGameNames();
        return names.isEmpty() ? "—" : names.get(0);
    }

    public long pendingCount() {
        return questSubmissionRepository.countByStatus(SubmissionStatus.PENDING);
    }

    /** Квесты, которые игроки прямо сейчас выполняют: взяты в работу или на проверке, срок ещё не истёк. */
    public long countActiveInProgress() {
        return questSubmissionRepository.countActiveInProgress();
    }

    /** Из квестов «в работе» - те, чьи игроки заходили в бота не раньше since; остальные считаем брошенными. */
    public long countActiveInProgressByUsersActiveSince(java.time.LocalDate since) {
        return questSubmissionRepository.countActiveInProgressByUsersActiveSince(since);
    }

    public List<Object[]> getTopQuestsByCompletions() {
        return questSubmissionRepository.findTopQuestsByCompletions();
    }

    public List<Object[]> getTopQuestsByCompletionsThisWeek() {
        return questSubmissionRepository.findTopQuestsByCompletionsSince(
                LocalDateTime.now().minusDays(7));
    }

    public List<Object[]> getOneTimeQuestRepeatOffenders() {
        return questSubmissionRepository.findOneTimeQuestRepeatOffenders();
    }

    public record QuestCompletionStat(Long questId, String title, long rewardCoins, int durationDays,
                                       long totalSubmissions, long approvedSubmissions) {}

    /** Срез "сколько раз реально выполнили" по всем активным квестам одной псевдо-игры (например
     *  "UGC") — для балансировки наград под фактическую сложность/популярность. Сортировка по
     *  числу одобренных заявок по убыванию (самый популярный/лёгкий — первый). */
    public List<QuestCompletionStat> getQuestCompletionStatsByGame(String gameName) {
        return questRepository.findAllByActiveTrueAndGameNameIgnoreCaseOrderByCreatedAtDesc(gameName).stream()
                .map(q -> new QuestCompletionStat(
                        q.getId(), q.getTitle(), q.getRewardCoins(), q.getDurationDays(),
                        questSubmissionRepository.countByQuest(q),
                        questSubmissionRepository.countApprovedByQuest(q)))
                .sorted(Comparator.comparingLong(QuestCompletionStat::approvedSubmissions).reversed())
                .toList();
    }

    private static final List<String> AUTO_QUEST_GAMES = List.of("Brawl Stars", "Clash of Clans", "Clash Royale");

    public record AutoQuestGameStat(String gameName, long activeUsers30d, long approvals30d) {}
    public record AutoQuestActivityReport(List<AutoQuestGameStat> games, long totalDebtExc, long totalUsers) {}

    /** Быстрый срез активности по автоматизированным (API-верифицируемым) играм — для админ-кнопки
     * "Активность автоквестов". Считает за последние 30 дней. */
    public AutoQuestActivityReport getAutoQuestActivityReport() {
        LocalDateTime since = LocalDateTime.now().minusDays(30);
        List<AutoQuestGameStat> games = AUTO_QUEST_GAMES.stream()
                .map(game -> new AutoQuestGameStat(
                        game,
                        questSubmissionRepository.countDistinctApprovedUsersByGameSince(game, since),
                        questSubmissionRepository.countApprovedByGameSince(game, since)))
                .toList();
        return new AutoQuestActivityReport(games, appUserRepository.sumAllCoins(), appUserRepository.count());
    }

    @Transactional
    public long deleteQuest(Long questId) {
        Quest quest = getQuest(questId);
        long submissions = questSubmissionRepository.countByQuest(quest);
        // Deactivate instead of physical delete — seeder checks existence (not active flag),
        // so a deactivated quest won't be re-created on next deploy.
        quest.setActive(false);
        questRepository.save(quest);
        // Спонсорский/партнёрский квест исчезает у игроков сразу: открытые (DRAFT) заявки закрываем, чтобы они не занимали слот невидимыми (см. getUserSubmissions)
        if (quest.isSponsored() || quest.isExternalAutoApprove()) cancelOpenDrafts(quest);
        return submissions;
    }

    /** Отменяет ещё не сданные (DRAFT) заявки по квесту: игрок не остаётся с невидимым занятым слотом. Статус PENDING (отчёт на проверке) не трогаем. */
    @Transactional
    public int cancelOpenDrafts(Quest quest) {
        List<QuestSubmission> drafts = questSubmissionRepository.findAllByQuestAndStatusOrderByUpdatedAtAsc(quest, SubmissionStatus.DRAFT);
        for (QuestSubmission d : drafts) {
            d.setStatus(SubmissionStatus.CANCELLED);
            d.setUpdatedAt(LocalDateTime.now());
            questSubmissionRepository.save(d);
            AppUser u = d.getUser();
            if (u != null && u.getLastQuestTakenAt() != null) { // снимаем часовой лимит «1 квест в час», как при ручной отмене
                u.setLastQuestTakenAt(null);
                appUserRepository.save(u);
            }
        }
        return drafts.size();
    }

    @Transactional
    public void saveAiResult(Long submissionId, AiVerificationResult result) {
        questSubmissionRepository.findById(submissionId).ifPresent(s -> {
            s.setAiDecision(result.decision());
            s.setAiConfidence(result.confidence());
            s.setAiReason(result.reason());
            s.setAiChecks(result.checksJson());
            s.setAiReviewedAt(LocalDateTime.now());
            s.setReviewedBy("AI");
            questSubmissionRepository.save(s);
        });
    }

    /** Партнёрский спонсорский квест (ручной, без кампании и без проверки канала, вроде «ОТП Карта»): выполняется неделями, поэтому слот квеста игрока не занимает. */
    public static boolean isPartnerSponsored(Quest quest) {
        return quest.isSponsored() && quest.getSponsorId() == null && quest.getChannelCheckChatId() == null && !quest.isExternalAutoApprove();
    }

    private java.util.stream.Stream<QuestSubmission> activeDraftSubmissions(AppUser user) {
        return questSubmissionRepository.findAllByUserOrderByCreatedAtDesc(user).stream()
                .filter(s -> (s.getStatus() == SubmissionStatus.DRAFT || s.getStatus() == SubmissionStatus.PENDING) && !isExpired(s))
                // Завершённый/удалённый спонсорский квест игрок уже не видит в «Мои квесты» (getUserSubmissions) - слот он тоже не занимает
                .filter(s -> s.getQuest() == null || s.getQuest().isActive() || !(s.getQuest().isSponsored() || s.getQuest().isExternalAutoApprove()));
    }

    /** Спонсорские и партнёрские (внешние) квесты слотов не занимают и в лимитах не участвуют (решение владельца 30.10.2026): берутся и выполняются в любом количестве. */
    public static boolean ignoresQuestLimits(Quest quest) {
        // UGC (19.11.2026, владелец): ролики без лимитов абсолютно - ни слотов, ни лимита отчётов на проверке
        return quest.isSponsored() || quest.isExternalAutoApprove() || isUgcQuest(quest);
    }

    /** Занятые слоты квестов: спонсорские и партнёрские квесты (ignoresQuestLimits) не считаются, иначе открытый на недели квест блокировал бы игроку обычные. */
    public long countActiveDrafts(AppUser user) {
        return activeDraftSubmissions(user)
                .filter(s -> s.getQuest() == null || (!ignoresQuestLimits(s.getQuest()) && !isSlotFreeQuest(s.getQuest())))
                .count();
    }

    /** Квест без слота: накопительные и UGC-квесты (19.11.2026, владелец: «у квестов UGC не должно быть слотов»). Паузу между взятиями и кулдауны они не отменяет. */
    public static boolean isSlotFreeQuest(Quest quest) {
        return quest != null && (isCumulativeQuest(quest) || (isUgcQuest(quest) && !quest.isSponsored()));
    }

    /** Накопительный квест (19.11.2026, владелец): прогресс копится днями по счётчику игры (дельта с момента взятия: убийства, победы, донаты, число боёв...) и проверяется автоматически.
     *  Слот он не занимает и для взятия свободный слот не нужен: иначе один такой квест на 5 дней оставлял игроку с единственным слотом без других квестов (жалоба игрока 7646226814).
     *  Кулдаун игры и пауза «1 квест в час» на него по-прежнему действуют. Квесты «за один матч» и «достигни уровня/ранга» сюда не входят. */
    public static boolean isCumulativeQuest(Quest quest) {
        if (quest == null) return false;
        if (quest.getCs2VerifyType() != null) {
            return switch (quest.getCs2VerifyType()) {
                case KILLS, WINS, MVPS, HEADSHOTS, BOMBS_PLANTED, BOMBS_DEFUSED, MATCHES_PLAYED, STAT_DELTA -> true;
                default -> false;
            };
        }
        if (quest.getClashRoyaleVerifyType() != null) {
            return switch (quest.getClashRoyaleVerifyType()) {
                case WINS, THREE_CROWN_WINS, WAR_DAY_WINS, DONATIONS, BATTLE_COUNT -> true;
                default -> false;
            };
        }
        if (quest.getClashVerifyType() != null) {
            return switch (quest.getClashVerifyType()) {
                case ATTACK_WINS, DEFENSE_WINS, WAR_STARS, DONATIONS -> true;
                default -> false;
            };
        }
        return quest.getBrawlVerifyType() == ru.gamebot.platform.domain.enums.BrawlVerifyType.BATTLES;
    }

    /** Все квесты игрока в работе (и партнёрские): для счётчика «Мои». */
    public long countAllActiveDrafts(AppUser user) {
        return activeDraftSubmissions(user).count();
    }

    private boolean sameGame(String left, String right) {
        if (left == null || right == null) {
            return false;
        }
        return left.trim().equalsIgnoreCase(right.trim());
    }

    private boolean sameCategory(String left, String right) {
        if (left == null || right == null) {
            return false;
        }
        return normalizeCategory(left).equalsIgnoreCase(normalizeCategory(right));
    }

    private String normalizeCategory(String value) {
        String normalized = value == null ? "" : value.trim();
        return switch (normalized.toLowerCase()) {
            case "быстрые", "легкие", "лёгкие", "лёгкие задания", "легкие задания" -> "Лёгкие";
            case "долгие", "сложные", "сложные задания" -> "Сложные";
            case "средние", "средние задания" -> "Средние";
            default -> normalized;
        };
    }
}
