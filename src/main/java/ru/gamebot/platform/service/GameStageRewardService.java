package ru.gamebot.platform.service;

import java.time.LocalDateTime;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.gamebot.platform.bot.GamePlatformBot;
import ru.gamebot.platform.domain.model.AppSetting;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.repository.AppSettingRepository;
import ru.gamebot.platform.domain.repository.AppUserRepository;
import ru.gamebot.platform.domain.repository.QuestRepository;

/**
 * Промежуточный этап игрового квеста (26.11.2026, владелец: у Sacralium две цели, регистрация без награды). Этап 1 «Активный игрок» - отдельное начисление, квест им не закрывается;
 * этап 2 «Активный игрок 2» закрывает квест обычным одобрением (награда квеста). Этап 1 выдаётся игроку один раз: отметка в app_settings пишется в той же транзакции,
 * что и начисление, под блокировкой строки игрока.
 */
@Slf4j
@Service
public class GameStageRewardService {

    /** Этап 1 Sacralium, по 30% выплаты: Россия 49,20 ₽ - игроку 14,76 ₽, остальные страны 24,60 ₽ - 7,38 ₽ (100 EXCASH = 1 ₽). */
    public static final long SACRALIUM_STAGE1_EXC = 738L;
    public static final long SACRALIUM_STAGE1_RU_EXC = 1_476L;

    /** Доплата за игрока из России: сеть платит за него больше. Награда квеста - 30% выплаты за другие страны, доплата доводит до 30% выплаты за Россию (100 EXCASH = 1 ₽). */
    public record RussiaExtra(String gameName, long exc) {}

    public static final java.util.Map<String, RussiaExtra> RUSSIA_EXTRAS = java.util.Map.ofEntries(
            java.util.Map.entry("sacralium", new RussiaExtra("Sacralium", 9_834L)),             // этап 2: 655,70 ₽ против 327,90 ₽: 196,71 ₽ и 98,37 ₽
            java.util.Map.entry("pathofdoom", new RussiaExtra("Путь Судьбы", 1_800L)),          // 120 ₽ против 60 ₽: 36 ₽ и 18 ₽
            java.util.Map.entry("pathofdoompc", new RussiaExtra("Путь Судьбы на ПК", 2_400L)),  // 160 ₽ против 80 ₽: 48 ₽ и 24 ₽
            java.util.Map.entry("eldenquest", new RussiaExtra("Вызов Древних", 720L)),         // 80 ₽ против 56 ₽: 24 ₽ и 16,80 ₽
            java.util.Map.entry("demonseal", new RussiaExtra("Печать демонов", 720L)),          // 72 ₽ против 48 ₽: 21,60 ₽ и 14,40 ₽
            java.util.Map.entry("demonslayer", new RussiaExtra("Охотник на Демонов", 960L)),    // 96 ₽ против 64 ₽: 28,80 ₽ и 19,20 ₽
            java.util.Map.entry("jade", new RussiaExtra("Нефритовое Царство", 720L)),           // 80 ₽ против 56 ₽: 24 ₽ и 16,80 ₽
            java.util.Map.entry("dragonegg", new RussiaExtra("Яйцо Дракона", 720L)),            // 72 ₽ против 48 ₽: 21,60 ₽ и 14,40 ₽
            java.util.Map.entry("gta5rp", new RussiaExtra("GTA5 RP", 700L)),                   // 70 ₽ против 46,67 ₽: 21 ₽ и 14 ₽
            java.util.Map.entry("darkgenesis2", new RussiaExtra("Тёмный Исток 2", 700L)),      // 72 ₽ против 48 ₽: 21 ₽ и 14 ₽
            java.util.Map.entry("demonsealandroid", new RussiaExtra("Печать демонов на Android", 1_800L)),  // 120 ₽ против 60 ₽: 36 ₽ и 18 ₽
            java.util.Map.entry("sigilflame", new RussiaExtra("Сигил пламени", 1_800L)),
            java.util.Map.entry("akmaira", new RussiaExtra("Акмайра", 1_800L)),
            java.util.Map.entry("zveromorf", new RussiaExtra("Звероморф", 1_800L)),
            java.util.Map.entry("nextrp", new RussiaExtra("Nextrp", 6_075L)),                      // 240 ₽ против 37,50 ₽: 72 ₽ и 11,25 ₽
            java.util.Map.entry("yandexplus", new RussiaExtra("Яндекс Плюс", 7_500L)),             // новый 500 ₽ против вернувшегося 250 ₽: 150 ₽ и 75 ₽ (30%)
            java.util.Map.entry("zveromorfweb", new RussiaExtra("Звероморф в браузере", 720L)),   // 72 ₽ против 48 ₽: 21,60 ₽ и 14,40 ₽
             // 120 ₽ против 60 ₽: 36 ₽ и 18 ₽
            java.util.Map.entry("demonslayerandroid", new RussiaExtra("Охотник на Демонов на Android", 1_800L)),
            java.util.Map.entry("sigilflamepc", new RussiaExtra("Сигил пламени на ПК", 1_800L)));          // 120 ₽ против 60 ₽: 36 ₽ и 18 ₽

    /** EXCASH в рубли с копейками: 1920 -> «19,20», 1800 -> «18». */
    public static String rubWithKopecks(long exc) {
        return exc % 100 == 0 ? String.valueOf(exc / 100) : exc / 100 + "," + String.format("%02d", exc % 100);
    }

    /** Шаг квеста с отдельной оплатой. */
    public record Stage(String label, long exc) {}

    /** «Родина РП» (26.11.2026, карточка одобрена владельцем): каждый шаг - 30% выплаты сети, начисляется один раз на игрока. */
    public static final java.util.Map<String, Stage> RODINA_STAGES = new java.util.LinkedHashMap<>();
    static {
        RODINA_STAGES.put("ticket", new Stage("военный билет", 540L));          // 18 ₽
        RODINA_STAGES.put("org", new Stage("вступление в организацию", 540L));  // 18 ₽
        RODINA_STAGES.put("active", new Stage("активный игрок", 720L));         // 24 ₽
        RODINA_STAGES.put("deposit", new Stage("первое пополнение", 3_600L));   // 120 ₽
    }
    private static final String RODINA_MARK = "gamestage.rodina.";

    /** «Амазинг Онлайн» (02.12.2026): четыре цели партнёра, всем странам одинаково, игроку 30% выплаты сети (100 EXCASH = 1 ₽). */
    public static final java.util.Map<String, Stage> AMAZING_STAGES = new java.util.LinkedHashMap<>();
    static {
        AMAZING_STAGES.put("quests", new Stage("игровые квесты", 10_577L));    // 352,56 ₽ -> 105,77 ₽
        AMAZING_STAGES.put("org", new Stage("вступление в организацию", 6_731L));   // 224,36 ₽ -> 67,31 ₽
        AMAZING_STAGES.put("novice", new Stage("цель «Новичок»", 6_731L));          // 224,36 ₽ -> 67,31 ₽
        AMAZING_STAGES.put("donat", new Stage("первый донат", 4_808L));        // 160,26 ₽ -> 48,08 ₽
    }

    /** «Аризона РП» (10.12.2026): четыре цели партнёра, только Россия, игроку 30% выплаты сети. Пополнение - по желанию игрока. */
    public static final java.util.Map<String, Stage> ARIZONA_STAGES = new java.util.LinkedHashMap<>();
    static {
        ARIZONA_STAGES.put("org", new Stage("вступление в организацию", 360L));   // 12 ₽ -> 3,60 ₽
        ARIZONA_STAGES.put("ticket", new Stage("военный билет", 1_800L));         // 60 ₽ -> 18 ₽
        ARIZONA_STAGES.put("active", new Stage("активный игрок", 960L));          // 32 ₽ -> 9,60 ₽
        ARIZONA_STAGES.put("deposit", new Stage("первое пополнение", 3_600L));    // 120 ₽ -> 36 ₽
    }

    /** Throne and Liberty (11.12.2026): две цели, всем странам одинаково, игроку 30%. */
    public static final java.util.Map<String, Stage> THRONE_STAGES = new java.util.LinkedHashMap<>();
    static {
        THRONE_STAGES.put("login", new Stage("первый вход в игру", 2_400L));   // 80 ₽ -> 24 ₽
        THRONE_STAGES.put("active", new Stage("активный игрок", 4_000L));      // 180 ₽ -> 40 ₽ (ещё 14 ₽ - дни в игре, GamePathService)
    }

    /** Lost Ark (12.12.2026): первый вход 48 ₽ -> 14,40 ₽, активный игрок 133,30 ₽ -> 40 ₽ (30%, округлено). Регистрация 0 ₽. */
    public static final java.util.Map<String, Stage> LOSTARK_STAGES = new java.util.LinkedHashMap<>();
    static {
        LOSTARK_STAGES.put("login", new Stage("первый вход в игру", 1_440L));
        LOSTARK_STAGES.put("active", new Stage("активный игрок", 3_000L));   // остальное до прежней доли - дни в игре, GamePathService
    }

    /** ArcheAge (12.12.2026): первый вход 40 ₽ -> 12 ₽, активный игрок 135,60 ₽ -> 40,68 ₽ (30%). Регистрация 0 ₽. */
    public static final java.util.Map<String, Stage> ARCHEAGE_STAGES = new java.util.LinkedHashMap<>();
    static {
        ARCHEAGE_STAGES.put("login", new Stage("первый вход в игру", 1_200L));
        ARCHEAGE_STAGES.put("active", new Stage("активный игрок", 3_068L));   // остальное до прежней доли - дни в игре, GamePathService
    }

    /** Аллоды Онлайн: первый вход 52,50 ₽ -> 15,75 ₽, активный игрок 262,50 ₽ -> 58,75 ₽ игроку (ещё 20 ₽ - дни в игре, GamePathService). Регистрация 0 ₽. */
    public static final java.util.Map<String, Stage> ALLODS_STAGES = new java.util.LinkedHashMap<>();
    static {
        ALLODS_STAGES.put("login", new Stage("первый вход в игру", 1_575L));
        ALLODS_STAGES.put("active", new Stage("активный игрок", 5_875L));
    }

    /** Atomic Heart (12.12.2026, платная игра, CPS): игроку 30% от выплаты партнёра. */
    public static final java.util.Map<String, Stage> ATOMICHEART_STAGES = new java.util.LinkedHashMap<>();
    static {
        ATOMICHEART_STAGES.put("copy", new Stage("покупка игры", 18_794L));
        ATOMICHEART_STAGES.put("full", new Stage("покупка полного издания", 27_067L));
        ATOMICHEART_STAGES.put("gold", new Stage("доплата за золотое издание", 24_058L));
        ATOMICHEART_STAGES.put("dlc1", new Stage("дополнение 1", 3_001L));
        ATOMICHEART_STAGES.put("dlc2", new Stage("дополнение 2", 3_001L));
        ATOMICHEART_STAGES.put("dlc3", new Stage("дополнение 3", 3_001L));
        ATOMICHEART_STAGES.put("dlc4", new Stage("дополнение 4", 3_001L));
    }

    /** Perfect World (12.12.2026): первый вход 40 ₽ -> 12 ₽, активный игрок 160 ₽ -> 48 ₽ (30%). Регистрация 0 ₽. */
    public static final java.util.Map<String, Stage> PERFECTWORLD_STAGES = new java.util.LinkedHashMap<>();
    static {
        PERFECTWORLD_STAGES.put("login", new Stage("первый вход в игру", 1_200L));
        PERFECTWORLD_STAGES.put("active", new Stage("активный игрок", 3_600L));   // остальное до прежней доли - дни в игре, GamePathService
    }

    /** Warface (02.01.2027): первый вход 60 ₽ -> 18 ₽, активный игрок 295 ₽ -> 66,50 ₽ игроку (ещё 22 ₽ - звания, GamePathService). Регистрация 0 ₽. */
    public static final java.util.Map<String, Stage> WARFACE_STAGES = new java.util.LinkedHashMap<>();
    static {
        WARFACE_STAGES.put("login", new Stage("первый вход в игру", 1_800L));
        WARFACE_STAGES.put("active", new Stage("активный игрок", 6_650L));
    }

    /** Игры с оплатой по шагам: ключ оффера -> шаги. */
    public static java.util.Map<String, Stage> stagesOf(String offer) {
        return "amazing".equals(offer) ? AMAZING_STAGES : "rodina".equals(offer) ? RODINA_STAGES : "arizona".equals(offer) ? ARIZONA_STAGES : "throne".equals(offer) ? THRONE_STAGES : "lostark".equals(offer) ? LOSTARK_STAGES : "archeage".equals(offer) ? ARCHEAGE_STAGES : "allods".equals(offer) ? ALLODS_STAGES : "atomicheart".equals(offer) ? ATOMICHEART_STAGES : "perfectworld".equals(offer) ? PERFECTWORLD_STAGES : "warface".equals(offer) ? WARFACE_STAGES : null;
    }

    private static String gameNameOf(String offer) {
        return "amazing".equals(offer) ? "Амазинг Онлайн" : "arizona".equals(offer) ? "Аризона РП" : "throne".equals(offer) ? "Throne and Liberty" : "lostark".equals(offer) ? "Lost Ark" : "archeage".equals(offer) ? "ArcheAge" : "allods".equals(offer) ? "Аллоды Онлайн" : "atomicheart".equals(offer) ? "Atomic Heart" : "perfectworld".equals(offer) ? "Perfect World" : "warface".equals(offer) ? "Warface" : "Родина РП";
    }

    /** Две цели с одинаковой выплатой, которые сеть может не назвать: занимаем свободную из двух. */
    private static String[] jobPairOf(String offer) {
        return "amazing".equals(offer) ? new String[] {"org", "novice"} : new String[] {"ticket", "org"};
    }

    private final QuestService questService;
    private final org.springframework.context.ApplicationEventPublisher eventPublisher;
    private final AppUserRepository appUserRepository;
    private final AppSettingRepository appSettingRepository;
    private final QuestRepository questRepository;
    private final ExcTransactionService excTransactionService;
    private final UserService userService;
    private final SponsorBalanceService sponsorBalanceService;
    private final GamePlatformBot bot;
    private final GamePlayNudgeService gamePlayNudgeService;
    private final TransactionTemplate tx;
    private final WithdrawBudgetService withdrawBudgetService;
    private final GamePathService gamePathService;

    public GameStageRewardService(AppUserRepository appUserRepository, AppSettingRepository appSettingRepository, QuestRepository questRepository,
                                  ExcTransactionService excTransactionService, UserService userService, SponsorBalanceService sponsorBalanceService,
                                  @Lazy GamePlatformBot bot, PlatformTransactionManager txManager,
                                  QuestService questService, org.springframework.context.ApplicationEventPublisher eventPublisher,
                                  WithdrawBudgetService withdrawBudgetService, GamePlayNudgeService gamePlayNudgeService,
                                  @Lazy GamePathService gamePathService) {
        this.gamePathService = gamePathService;
        this.gamePlayNudgeService = gamePlayNudgeService;
        this.withdrawBudgetService = withdrawBudgetService;
        this.questService = questService;
        this.eventPublisher = eventPublisher;
        this.appUserRepository = appUserRepository;
        this.appSettingRepository = appSettingRepository;
        this.questRepository = questRepository;
        this.excTransactionService = excTransactionService;
        this.userService = userService;
        this.sponsorBalanceService = sponsorBalanceService;
        this.bot = bot;
        this.tx = new TransactionTemplate(txManager);
    }

    /** Доплата за Россию к уже одобренному игровому квесту: один раз на игрока и игру. Ответ как у этапа: «ok» - начислено сейчас или раньше. */
    public String payRussiaExtra(String subid, String offerId) {
        RussiaExtra extra = RUSSIA_EXTRAS.get(offerId);
        if (extra == null) return "unknown offer";
        long telegramId;
        try {
            telegramId = Long.parseLong(String.valueOf(subid).trim());
        } catch (NumberFormatException e) {
            return "bad subaccount";
        }
        AppUser found = appUserRepository.findByTelegramId(telegramId).orElse(null);
        if (found == null) return "user not found";
        // аванс за регистрацию больше самой награды квеста (Nextrp): остаток аванса вычитаем из доплаты
        long advance = appSettingRepository.findById(advanceKey(offerId, found.getId())).map(x -> Long.parseLong(x.getValue())).orElse(0L);
        long base = questRepository.findFirstByExternalAutoApproveTrueAndActiveTrueAndExternalNetworkAndExternalOfferId("landing", offerId)
                .map(q -> (long) q.getRewardCoins()).orElse(0L);
        long pay = Math.max(0, extra.exc() - Math.max(0, advance - base));
        if (pay > 0 && payOnce(found.getId(), "gamestage." + offerId + ".ru." + found.getId(), pay, extra.gameName() + ": доплата за Россию")) {
            try {
                bot.caseAutoNotify(telegramId, "💰 <b>" + extra.gameName() + ": ещё +" + rubWithKopecks(pay) + " ₽</b>\n\nЭто доплата игрокам из России"
                        + (!sponsorBalanceService.enabled() ? ": доначислили " + pay + " EXC."
                            : withdrawBudgetService.sponsorLimitShown() ? ": лимит вывода вырос на " + RubleText.rub(pay) + "." : ": доначислили " + RubleText.rub(pay) + " на баланс."), null);
            } catch (Exception e) {
                log.warn("[GameStage] notice failed for {}", telegramId, e);
            }
        }
        return "ok";
    }

    private record StagePaid(String answer, String stageKey, int done, Long closedSubmissionId) {
        static StagePaid of(String answer) { return new StagePaid(answer, null, 0, null); }
    }

    /**
     * Шаг «Родины РП». stageKey: ticket, org, active, deposit или job (сеть не назвала цель: билет и организация стоят одинаково, занимаем свободный из двух).
     * conversionId - ID действия в сети, защищает от повтора. Квест остаётся взятым, пока не оплачены все четыре шага; последний закрывает его обычным одобрением.
     * Ответ «ok» - начислено сейчас или раньше; любой другой текст - не начислено, запись остаётся в списке конверсий.
     */
    public String payRodinaStage(String subid, String stageKey, String conversionId) {
        return payStage("rodina", subid, stageKey, conversionId);
    }

    /** Шаг игры с оплатой по шагам (rodina, amazing): то же, что payRodinaStage. */
    public String payStage(String offer, String subid, String stageKey, String conversionId) {
        java.util.Map<String, Stage> stages = stagesOf(offer);
        if (stages == null) return "unknown offer";
        final String mark = "gamestage." + offer + ".";
        final String game = gameNameOf(offer);
        final String[] pair = jobPairOf(offer);
        long telegramId;
        try {
            telegramId = Long.parseLong(String.valueOf(subid).trim());
        } catch (NumberFormatException e) {
            return "bad subaccount";
        }
        if (!"job".equals(stageKey) && !stages.containsKey(stageKey)) return "unknown stage";
        AppUser found = appUserRepository.findByTelegramId(telegramId).orElse(null);
        if (found == null) return "user not found";
        var quest = questRepository.findFirstByExternalAutoApproveTrueAndActiveTrueAndExternalNetworkAndExternalOfferId("landing", offer).orElse(null);
        if (quest == null) {
            log.warn("[GameStage] {} {}: no active quest, telegramId={}", offer, stageKey, telegramId);
            return "no active quest for this offer";
        }
        Long userId = found.getId();
        StagePaid paid = tx.execute(st -> {
            AppUser user = appUserRepository.findByIdForUpdate(userId).orElseThrow();
            // ключ настройки не длиннее 64 символов, поэтому ID действия сети храним свёрнутым в UUID (36 символов)
            String idKey = conversionId == null || conversionId.isBlank() ? null : mark + "id."
                    + java.util.UUID.nameUUIDFromBytes(conversionId.trim().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            if (idKey != null && appSettingRepository.findById(idKey).isPresent()) return StagePaid.of("ok");
            String key = stageKey;
            if ("job".equals(key)) {
                key = !paidStage(userId, offer, pair[0]) ? pair[0] : !paidStage(userId, offer, pair[1]) ? pair[1] : null;
                if (key == null) return StagePaid.of("both job steps already paid");
            }
            if (paidStage(userId, offer, key)) return StagePaid.of("ok");
            var submission = questService.getLatestSubmission(user, quest);
            boolean closed = submission != null && submission.getStatus() == ru.gamebot.platform.domain.enums.SubmissionStatus.APPROVED;
            // квест, одобренный по прежней схеме (одна награда за «активного игрока»): этот шаг уже оплачен
            if (closed && "rodina".equals(offer) && "active".equals(key)) return StagePaid.of("ok");
            if (submission == null) submission = questService.createDraftSubmission(user, quest);
            saveMark(mark + key + "." + userId);
            if (idKey != null) saveMark(idKey);
            int done = (int) stages.keySet().stream().filter(k -> paidStage(userId, offer, k)).count();
            long amount = stages.get(key).exc();
            if (done == stages.size() && !closed) {
                questService.approveStagedSubmission(submission.getId(), amount);
                return new StagePaid("ok", key, done, submission.getId());
            }
            credit(user, amount, game + ": " + stages.get(key).label());
            return new StagePaid("ok", key, done, null);
        });
        // «Путь бойца» (02.01.2027): вход открывает путь по званиям, «активный игрок» - его главная награда; своё сообщение шлёт сам путь
        boolean told = false;
        if (GamePathService.game(offer) != null && paid.stageKey() != null) {
            try {
                told = gamePathService.onStagePaid(telegramId, offer, paid.stageKey());
            } catch (Exception e) {
                log.error("[GameStage] path update failed for {}", telegramId, e);
            }
        }
        if (paid.closedSubmissionId() != null) {
            eventPublisher.publishEvent(new ru.gamebot.platform.event.ExternalQuestApprovedEvent(this, paid.closedSubmissionId()));
        } else if (paid.stageKey() != null) {
            Stage stage = stages.get(paid.stageKey());
            gamePlayNudgeService.counted(telegramId, offer);
            if (told) return paid.answer();
            try {
                bot.caseAutoNotify(telegramId, "✅ <b>" + game + ": шаг засчитан</b>\n\n" + Character.toUpperCase(stage.label().charAt(0)) + stage.label().substring(1)
                        + (sponsorBalanceService.enabled() ? (withdrawBudgetService.sponsorLimitShown() ? "\n💰 Лимит вывода вырос на <b>" + rubWithKopecks(stage.exc()) + " ₽</b>" : "\n💰 <b>+" + rubWithKopecks(stage.exc()) + " ₽</b> на баланс")
                                : "\nНачислили " + stage.exc() + " EXC.")
                        + "\n\nЗасчитано шагов: " + paid.done() + " из " + stages.size() + ".", null);
            } catch (Exception e) {
                log.warn("[GameStage] notice failed for {}", telegramId, e);
            }
        }
        return paid.answer();
    }

    /** Сумма и название для строки «Ждёт подтверждения партнёра» (09.12.2026): что получит игрок по ключу оффера из постбека (sacralium1_ru, rodina_active, amazing_donat, gta5rp_ru, gta5rp).
     *  Для игр с доплатой за Россию без суффикса _ru показывается награда квеста (минимум), точную сумму начислит подтверждение. null - такого оффера или активного квеста нет. */
    public record Preview(long units, String title) {}

    public Preview previewAmount(String offerKey) {
        if (offerKey == null || offerKey.isBlank()) return null;
        String offer = offerKey.trim();
        if (offer.startsWith("sacralium1")) {
            return new Preview(offer.endsWith("_ru") ? SACRALIUM_STAGE1_RU_EXC : SACRALIUM_STAGE1_EXC, "Sacralium");
        }
        for (String game : new String[] {"rodina", "amazing", "arizona", "throne", "lostark", "archeage", "allods", "atomicheart", "perfectworld", "warface"}) {
            if (offer.startsWith(game + "_")) {
                Stage stage = stagesOf(game).get(offer.substring(game.length() + 1));
                return stage == null ? null : new Preview(stage.exc(), gameNameOf(game) + ": " + stage.label());
            }
        }
        boolean ru = offer.endsWith("_ru");
        String base = ru ? offer.substring(0, offer.length() - 3) : offer;
        var quest = questRepository.findFirstByExternalAutoApproveTrueAndActiveTrueAndExternalNetworkAndExternalOfferId("landing", base).orElse(null);
        if (quest == null || ForeignGames.isForeign(quest)) return null;   // у зарубежных игр сумма зависит от страны
        long units = quest.getRewardCoins();
        RussiaExtra extra = ru ? RUSSIA_EXTRAS.get(base) : null;
        if (extra != null) units += extra.exc();
        return units > 0 ? new Preview(units, quest.getTitle()) : null;
    }

    /** Сколько начислено за этап; 0 - этап не оплачен. */
    public long paidStageAmount(Long userId, String offer, String stageKey) {
        Stage stage = stagesOf(offer).get(stageKey);
        return stage != null && paidStage(userId, offer, stageKey) ? stage.exc() : 0;
    }

    private boolean paidStage(Long userId, String offer, String stageKey) {
        return appSettingRepository.findById("gamestage." + offer + "." + stageKey + "." + userId).isPresent();
    }

    private void saveMark(String key) {
        AppSetting mark = new AppSetting();
        mark.setKey(key);
        mark.setValue(LocalDateTime.now().toString());
        appSettingRepository.save(mark);
    }

    private void credit(AppUser user, long amount, String reason) {
        if (sponsorBalanceService.enabled() && withdrawBudgetService.sponsorLimitShown()) {
            withdrawBudgetService.grantForSponsorQuest(user.getId(), null, amount); // этапы и доплаты партнёрских игр: только лимит (25.12.2026, владелец)
        } else if (sponsorBalanceService.enabled()) {
            excTransactionService.creditSponsor(user, amount, ExcTransactionService.BONUS, reason);
            withdrawBudgetService.grantForSponsorQuest(user.getId(), null, amount); // этап партнёрской игры тоже поднимает лимит (23.12.2026)
        } else {
            userService.addReward(user, 0, amount, ExcTransactionService.BONUS, reason);
        }
    }

    /** Сколько EXCASH игрок ещё может получить по партнёрскому квесту, для сумм «до N ₽»: максимум (для России, со всеми шагами) минус уже начисленные шаги.
     *  Награда квеста в базе - не весь максимум: за Россию идёт доплата, у Sacralium первый этап начисляется отдельно. userId == null - без вычета шагов. */
    public long remainingMaxExc(ru.gamebot.platform.domain.model.Quest quest, Long userId) {
        long total = quest.getRewardCoins();
        String offer = "landing".equals(quest.getExternalNetwork()) ? quest.getExternalOfferId() : null;
        if (offer == null) return total;
        if (ForeignGames.isForeign(quest) && userId != null) {   // сумма по стране игрока
            return appUserRepository.findById(userId).map(user -> ForeignGames.units(user, offer)).orElse(0L);
        }
        RussiaExtra extra = RUSSIA_EXTRAS.get(offer);
        if (extra != null) total += extra.exc();
        if (userId != null) total -= appSettingRepository.findById(advanceKey(offer, userId)).map(x -> Long.parseLong(x.getValue())).orElse(0L);
        if ("sacralium".equals(offer)) {
            if (userId == null || appSettingRepository.findById("gamestage.sacralium.1." + userId).isEmpty()) total += SACRALIUM_STAGE1_RU_EXC;
        } else if (stagesOf(offer) != null && userId != null) {
            // награда квеста «Родина РП» и «Амазинг Онлайн» - сумма всех шагов: убираем оплаченные
            for (var stage : stagesOf(offer).entrySet()) {
                if (paidStage(userId, offer, stage.getKey())) total -= stage.getValue().exc();
            }
            GamePathService.Game path = GamePathService.game(offer);
            if (path != null) {   // ступени «Моего пути» входят в награду квеста
                for (int i = 0; i < path.marks().length; i++) {
                    if (paidStage(userId, offer, (path.days() ? "day" : "rank") + path.marks()[i])) total -= path.exc()[i];
                }
            }
        }
        return Math.max(0, total);
    }

    /** Игры с одной оплатой за первый вход в игру - аванс тот же (02.01.2027, владелец). */
    private static final java.util.Set<String> LOGIN_ADVANCE_OFFERS = java.util.Set.of("demonslayerandroid", "pathofdoom", "pathofdoompc",
            "akmaira", "blackdesert", "bladesoul", "pointblank", "ragnarok", "lineage2", "lineage2essence");

    private static boolean hasAdvance(String offer) {
        return REG_ADVANCE_OFFERS.contains(offer) || LOGIN_ADVANCE_OFFERS.contains(offer);
    }

    private static String advanceStep(String offer) {
        return LOGIN_ADVANCE_OFFERS.contains(offer) ? "первого входа в игру" : "регистрации";
    }

    /** Игры, где партнёр платит один раз за регистрацию: четверть нашей награды отдаём сразу по «ожидающей» конверсии, остаток - после
     *  подтверждения (02.01.2027, владелец: без лимита на число игр). */
    private static final java.util.Set<String> REG_ADVANCE_OFFERS = java.util.Set.of("jade", "dragonegg", "demonslayer", "eldenquest", "demonseal",
            "darkgenesis2", "zveromorf", "zveromorfweb", "demonsealandroid", "sigilflame", "sigilflamepc", "nextrp", "evolve", "gta5rp");
    public static final int REG_ADVANCE_PERCENT = 25;

    public static String advanceKey(String offer, Long userId) {
        return "regadvance." + offer + "." + userId;
    }

    /** Выдаёт аванс за регистрацию (один раз на игрока и игру). rewardExc - вся награда игрока за эту конверсию (с доплатой за Россию).
     *  Возвращает, сколько уже отдано авансом; 0 - аванса нет. Сумма хранится в отметке, чтобы вычесть её из остатка. */
    public long payRegistrationAdvance(Long telegramId, String offerKey, long rewardExc) {
        if (offerKey == null) return 0;
        String offer = offerKey.trim();
        if (offer.endsWith("_ru")) offer = offer.substring(0, offer.length() - 3);
        if (!hasAdvance(offer)) return 0;
        AppUser user = appUserRepository.findByTelegramId(telegramId).orElse(null);
        var quest = questRepository.findFirstByExternalAutoApproveTrueAndActiveTrueAndExternalNetworkAndExternalOfferId("landing", offer).orElse(null);
        long advance = rewardExc * REG_ADVANCE_PERCENT / 100;
        if (user == null || quest == null || advance <= 0) return 0;
        var submission = questService.getLatestSubmission(user, quest);
        if (submission != null && submission.getStatus() == ru.gamebot.platform.domain.enums.SubmissionStatus.APPROVED) return 0;   // награда уже выдана целиком
        String key = advanceKey(offer, user.getId());
        String reason = quest.getTitle() + ": аванс после " + advanceStep(offer);
        Long userId = user.getId();
        return tx.execute(st -> {
            AppUser locked = appUserRepository.findByIdForUpdate(userId).orElseThrow();
            var paid = appSettingRepository.findById(key);
            if (paid.isPresent()) return Long.parseLong(paid.get().getValue());
            credit(locked, advance, reason);
            AppSetting mark = new AppSetting();
            mark.setKey(key);
            mark.setValue(String.valueOf(advance));
            appSettingRepository.save(mark);
            return advance;
        });
    }

    /** Сколько аванса ещё не выдано по конверсии (для разового начисления по висящим); 0 - не положен или уже выдан. Ничего не начисляет. */
    public long advanceDue(Long telegramId, String offerKey, long rewardExc) {
        if (offerKey == null) return 0;
        String offer = offerKey.trim();
        if (offer.endsWith("_ru")) offer = offer.substring(0, offer.length() - 3);
        if (!hasAdvance(offer)) return 0;
        AppUser user = appUserRepository.findByTelegramId(telegramId).orElse(null);
        var quest = questRepository.findFirstByExternalAutoApproveTrueAndActiveTrueAndExternalNetworkAndExternalOfferId("landing", offer).orElse(null);
        if (user == null || quest == null || appSettingRepository.findById(advanceKey(offer, user.getId())).isPresent()) return 0;
        var submission = questService.getLatestSubmission(user, quest);
        if (submission != null && submission.getStatus() == ru.gamebot.platform.domain.enums.SubmissionStatus.APPROVED) return 0;
        return rewardExc * REG_ADVANCE_PERCENT / 100;
    }

    /** Аванс и остаток для шагов карточки {аванс, остаток}; уже выданный аванс берётся из отметки. null - игра без аванса. */
    public long[] advanceSplit(AppUser user, ru.gamebot.platform.domain.model.Quest quest) {
        String offer = quest.getExternalOfferId();
        if (user == null || offer == null || !"landing".equals(quest.getExternalNetwork()) || !hasAdvance(offer) || !sponsorBalanceService.enabled()) return null;
        RussiaExtra extra = RUSSIA_EXTRAS.get(offer);
        long total = quest.getRewardCoins() + (extra != null && "Россия".equals(ru.gamebot.platform.service.GeoRules.country(user)) ? extra.exc() : 0);
        var paid = appSettingRepository.findById(advanceKey(offer, user.getId()));
        if (paid.isEmpty()) {
            var submission = questService.getLatestSubmission(user, quest);
            if (submission != null && submission.getStatus() == ru.gamebot.platform.domain.enums.SubmissionStatus.APPROVED) return null;   // выдано целиком без аванса
        }
        long advance = paid.map(x -> Long.parseLong(x.getValue())).orElse(total * REG_ADVANCE_PERCENT / 100);
        return advance <= 0 || advance >= total ? null : new long[] {advance, total - advance};
    }

    /** true - аванс даётся за первый вход, а не за регистрацию. */
    public static boolean advanceOnLogin(String offer) {
        return LOGIN_ADVANCE_OFFERS.contains(offer);
    }

    /** Строка карточки квеста про аванс; null - игра без аванса, он уже выдан или квест уже засчитан. */
    public String registrationAdvanceLine(AppUser user, ru.gamebot.platform.domain.model.Quest quest) {
        String offer = quest.getExternalOfferId();
        if (user == null || offer == null || !"landing".equals(quest.getExternalNetwork()) || !hasAdvance(offer)) return null;
        if (!sponsorBalanceService.enabled() || appSettingRepository.findById(advanceKey(offer, user.getId())).isPresent()) return null;
        var submission = questService.getLatestSubmission(user, quest);
        if (submission != null && submission.getStatus() == ru.gamebot.platform.domain.enums.SubmissionStatus.APPROVED) return null;
        RussiaExtra extra = RUSSIA_EXTRAS.get(offer);
        long total = quest.getRewardCoins() + (extra != null && "Россия".equals(ru.gamebot.platform.service.GeoRules.country(user)) ? extra.exc() : 0);
        long advance = total * REG_ADVANCE_PERCENT / 100;
        if (advance <= 0) return null;
        return "⚡ " + RubleText.rub(advance) + " сразу, " + RubleText.rub(total - advance) + " после проверки партнёра";
    }

    /** Разовое начисление: отметка в app_settings пишется в той же транзакции под блокировкой строки игрока. true - начислено сейчас. */
    public boolean payOnce(Long userId, String key, long amount, String reason) {
        return Boolean.TRUE.equals(tx.execute(st -> {
            AppUser user = appUserRepository.findByIdForUpdate(userId).orElseThrow();
            if (appSettingRepository.findById(key).isPresent()) return false;
            credit(user, amount, reason);
            saveMark(key);
            return true;
        }));
    }

    /** Ответ для лендинга: «ok» - начислено сейчас или раньше; любой другой текст - автовыдача не прошла, запись остаётся в списке конверсий. */
    public String paySacraliumStage1(String subid, boolean russia) {
        long telegramId;
        try {
            telegramId = Long.parseLong(String.valueOf(subid).trim());
        } catch (NumberFormatException e) {
            return "bad subaccount";
        }
        AppUser found = appUserRepository.findByTelegramId(telegramId).orElse(null);
        if (found == null) return "user not found";
        if (questRepository.findFirstByExternalAutoApproveTrueAndActiveTrueAndExternalNetworkAndExternalOfferId("landing", "sacralium").isEmpty()) {
            log.warn("[GameStage] sacralium stage 1: no active quest, telegramId={}", telegramId);
            return "no active quest for this offer";
        }
        String key = "gamestage.sacralium.1." + found.getId();
        long amount = russia ? SACRALIUM_STAGE1_RU_EXC : SACRALIUM_STAGE1_EXC;
        boolean paidNow = payOnce(found.getId(), key, amount, "Sacralium: этап 1, активный игрок");
        if (paidNow) {
            try {
                // сумма второго этапа: награда квеста, для России плюс доплата
                long secondStage = questRepository.findFirstByExternalAutoApproveTrueAndActiveTrueAndExternalNetworkAndExternalOfferId("landing", "sacralium")
                        .map(q -> q.getRewardCoins() + (russia ? RUSSIA_EXTRAS.get("sacralium").exc() : 0L)).orElse(0L);
                bot.caseAutoNotify(telegramId, "✅ <b>Sacralium: первый этап пройден</b>\n\n"
                        + (sponsorBalanceService.enabled() ? (withdrawBudgetService.sponsorLimitShown() ? "💰 Лимит вывода вырос на <b>" + rubWithKopecks(amount) + " ₽</b>" : "💰 <b>+" + rubWithKopecks(amount) + " ₽</b> на баланс")
                                : "Начислили " + amount + " EXC.")
                        + (secondStage > 0 ? "\n\nИграй дальше: за второй этап ещё <b>" + rubWithKopecks(secondStage) + " ₽</b>." : ""), null);
            } catch (Exception e) {
                log.warn("[GameStage] notice failed for {}", telegramId, e);
            }
        }
        return "ok";
    }
}
