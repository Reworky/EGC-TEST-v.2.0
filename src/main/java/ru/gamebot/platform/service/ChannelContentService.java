package ru.gamebot.platform.service;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import ru.gamebot.platform.domain.model.AppSetting;
import ru.gamebot.platform.domain.model.ChannelPostDraft;
import ru.gamebot.platform.domain.model.Quest;
import ru.gamebot.platform.domain.model.Squad;
import ru.gamebot.platform.domain.repository.SquadRepository;
import ru.gamebot.platform.event.SquadPrizeEvent;
import ru.gamebot.platform.domain.model.RewardRequest;
import ru.gamebot.platform.domain.repository.RewardRequestRepository;
import ru.gamebot.platform.event.TournamentCancelledEvent;
import ru.gamebot.platform.domain.model.Tournament;
import ru.gamebot.platform.domain.model.TournamentEntry;
import ru.gamebot.platform.domain.repository.TournamentRepository;
import java.time.Duration;
import java.time.format.DateTimeFormatter;
import org.springframework.context.event.EventListener;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.repository.AppSettingRepository;
import ru.gamebot.platform.domain.repository.AppUserRepository;
import ru.gamebot.platform.domain.model.RewardItem;
import ru.gamebot.platform.domain.repository.RewardItemRepository;
import ru.gamebot.platform.event.HallOfFameEvent;
import ru.gamebot.platform.event.LeagueWeekEvent;
import ru.gamebot.platform.event.ReferralLeaderboardRewardEvent;
import ru.gamebot.platform.domain.repository.ChannelPostDraftRepository;
import ru.gamebot.platform.domain.repository.QuestRepository;
import ru.gamebot.platform.domain.repository.QuestSubmissionRepository;
import ru.gamebot.platform.event.ChannelPostDraftEvent;

/**
 * Автоматический контент для канала по разделу «Квесты и игры» (решение владельца 2026-09-26): два типа постов - «новые квесты» и «топ квестов
 * недели». Каждый пост сначала уходит админам на согласование (карточка с ✅/✏️/❌, картинку админ добавляет сам через «Изменить»),
 * в канал публикуется только после ✅. Расписание по умолчанию ВЫКЛЮЧЕНО (время выберем, когда определимся со всеми автопостами) -
 * пока работает ручная кнопка «Сформировать сейчас» в админке («Коммуникации» → «Контент канала»).
 * Настройки и «отметка воды» лежат в app_settings. Безопасность на накопленных данных: первый автозапуск «новых квестов» без отметки
 * не выдаёт весь бэклог, а только ставит отметку; квесты, уже попавшие в любой черновик, не повторяются.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ChannelContentService {

    public static final String NEW_QUESTS = "NEW_QUESTS";
    public static final String TOP_QUESTS_WEEK = "TOP_QUESTS_WEEK";
    public static final String SQUAD_MIDWEEK = "SQUAD_MIDWEEK";
    public static final String SQUAD_RESULTS = "SQUAD_RESULTS";
    public static final String SQUAD_STATS = "SQUAD_STATS";
    /** Порядок типов в админке. */
    public static final String TOURNEY_REG_CLOSING = "TOURNEY_REG_CLOSING";
    public static final String TOURNEY_ACTIVE = "TOURNEY_ACTIVE";
    public static final String TOURNEY_CANCELLED = "TOURNEY_CANCELLED";
    public static final String WITHDRAW_SUMMARY = "WITHDRAW_SUMMARY";
    public static final String WITHDRAW_MILESTONE = "WITHDRAW_MILESTONE";
    public static final String WITHDRAW_HOWTO = "WITHDRAW_HOWTO";
    public static final String WITHDRAW_PROOF = "WITHDRAW_PROOF";
    public static final String HALL_OF_FAME = "HALL_OF_FAME";
    public static final String WEEKLY_RACE = "WEEKLY_RACE";
    public static final String LEAGUES_WEEK = "LEAGUES_WEEK";
    public static final String SHOP_NEW = "SHOP_NEW";
    public static final String EGCPASS_PERK = "EGCPASS_PERK";
    public static final String SHOP_POPULAR = "SHOP_POPULAR";
    public static final String SHOP_ITEMS = "SHOP_ITEMS";
    public static final String REFERRAL_TOP = "REFERRAL_TOP";
    public static final String REFERRAL_HOWTO = "REFERRAL_HOWTO";
    public static final String REFERRAL_STATS = "REFERRAL_STATS";
    /** Пост о смене пачки квестов (создаётся при смене пачки, см. QuestPackScheduleService); в ALL_TYPES не входит —
     *  расписания и ручной кнопки у него нет, карточка на согласование уходит сразу после смены. */
    public static final String QUEST_ROTATION = "QUEST_ROTATION";
    /** Баннер поста «Код дня» (Экси от первого лица, телефон с экраном «Код дня», ряд билетов, 02.11.2026, согласован владельцем); лежит в ресурсах бота и показывается и в разделе «Код дня» бота. */
    private static final String DAILY_CODE_BANNER = "resource:code_day_banner.jpg";

    /** «Код дня» (2026-10-17): ежедневный пост с кодом для бота, идёт админу на согласование как все остальные. Намеренно НЕ в ALL_TYPES
     *  (расписание и ручная кнопка - своя: /dailycode on|off|now и час в настройках cc.dcode.hour), чтобы не трогать экран «Контент канала». */
    public static final String DAILY_CODE = "DAILY_CODE";
    /** Ручной пост из очереди плана (21.10.2026): текст заготовлен заранее (ресурс channel_manual_posts.json), карточка на согласование уходит
     *  админам в назначенный час (sendAfter). Не в ALL_TYPES: расписания и кнопки «Сформировать» нет. meta = "ключ|рубрика|заметка". */
    public static final String MANUAL_POST = "MANUAL_POST";
    /** «Курс дня» (21.10.2026): пост с кнопкой-ссылкой на бота, активирует бонус к курсу вывода (BonusCourseService). Не в ALL_TYPES: расписание и кнопки нет, ручной запуск - /course now.
     *  meta = id записи daily_bonus. */
    public static final String DAILY_BUTTON = "DAILY_BUTTON";
    /** Тизер «красной кнопки» (за сутки до первой кнопки недели, без даты); через обычное одобрение админом. meta = id red_button_schedule. */
    public static final String RED_BUTTON_TEASER = "RED_BUTTON_TEASER";
    // 07.12.2026 (владелец): «Популярное в магазине» (SHOP_POPULAR) тоже убрано из плана (в ALL_TYPES нет, код оставлен).
    // 07.12.2026 (владелец): «Перк EGC Pass» (EGCPASS_PERK) из автопостинга убран, в ALL_TYPES его нет - расписания и кнопки «Сформировать» у него больше нет (код оставлен ради старых черновиков)
    public static final List<String> ALL_TYPES = List.of(NEW_QUESTS, TOP_QUESTS_WEEK, SQUAD_MIDWEEK, SQUAD_RESULTS, SQUAD_STATS,
            TOURNEY_REG_CLOSING, TOURNEY_ACTIVE, TOURNEY_CANCELLED, WITHDRAW_SUMMARY, WITHDRAW_MILESTONE, WITHDRAW_PROOF,
            HALL_OF_FAME, SHOP_NEW, REFERRAL_STATS);
    // 11.12.2026 (владелец): посты раз в 4 недели («Как вывести», «Предметы клуба», «Как пригласить друга») убраны из плана, код оставлен ради старых черновиков.
    // 26.10.2026: сетка объединена. «Итоги недели: игроки» = HALL_OF_FAME + блок лиг (бывший LEAGUES_WEEK); «Гонка недели» = SQUAD_MIDWEEK + топ игроков
    // (бывший WEEKLY_RACE); «Топы недели» = TOP_QUESTS_WEEK + блок рефереров (бывший REFERRAL_TOP). Константы WEEKLY_RACE, LEAGUES_WEEK, REFERRAL_TOP
    // оставлены ради старых черновиков и подписей в админке, но в расписание больше не входят.

    /** Как часто повторяется расписание типа, в днях: 0 - каждый день, 7 - раз в неделю, 14 и 28 - раз в две и в четыре недели. */
    public static int intervalDays(String type) {
        return switch (type) {
            case NEW_QUESTS, SHOP_NEW -> 0;
            case SQUAD_STATS, WITHDRAW_SUMMARY, SHOP_POPULAR, REFERRAL_STATS -> 14;
            case WITHDRAW_HOWTO, EGCPASS_PERK, SHOP_ITEMS, REFERRAL_HOWTO -> 28;
            default -> 7;
        };
    }

    /** Типы без часа в расписании: создаются по событию или по срокам турнира (за 24 ч до старта/финиша), в админке у них только переключатель. */
    public static boolean isEventType(String type) {
        return SQUAD_RESULTS.equals(type) || TOURNEY_REG_CLOSING.equals(type) || TOURNEY_ACTIVE.equals(type) || TOURNEY_CANCELLED.equals(type)
                || WITHDRAW_MILESTONE.equals(type) || WITHDRAW_PROOF.equals(type) || HALL_OF_FAME.equals(type) || LEAGUES_WEEK.equals(type) || REFERRAL_TOP.equals(type);
    }

    /** Событийные посты недельного итога: данные фиксируются в момент сброса недели (понедельник 00:00 UTC), а карточка админу приходит в назначенный день и час (настраивается в админке). */
    public static boolean isDelayedEvent(String type) {
        return HALL_OF_FAME.equals(type) || SQUAD_RESULTS.equals(type) || LEAGUES_WEEK.equals(type) || REFERRAL_TOP.equals(type);
    }

    private static final int TOURNEY_REMIND_HOURS = 24;
    /** Автопост «отряды в цифрах» не формируется, если активных отрядов меньше (решение владельца 2026-09-26). */
    private static final int MIN_SQUADS_FOR_STATS = 10;

    /** Автопост «топ недели» не формируется, если за неделю выполнено меньше (не выдаём слабые цифры за успех). Ручная кнопка порог игнорирует. */
    private static final long MIN_WEEK_COMPLETIONS = 10;
    /** «Гонка за Зал славы» и «Лиги недели» не публикуем, если за неделю XP набрали меньше игроков (решение владельца 2026-09-26). Ручная кнопка порог игнорирует. */
    private static final int MIN_ACTIVE_FOR_WEEK_POSTS = 10;
    /** «Популярное в магазине» не формируется, если за 14 дней заказов каталога меньше. */
    private static final long MIN_SHOP_ORDERS = 10;
    /** Цена EGC Pass в Stars: держать в синхроне с EGC_PASS_STARS_PRICE в GamePlatformBot. */
    private static final int EGC_PASS_STARS = 99;
    private static final int MAX_SHOP_ITEMS_IN_POST = 5;
    /** «Топ рефереров недели» не создаём, если призёров меньше (слабая неделя). */
    private static final int MIN_REFERRAL_WINNERS = 3;
    /** «Рефералы в цифрах» не формируется, если за 14 дней по приглашениям пришло меньше игроков. Ручная кнопка порог игнорирует. */
    private static final long MIN_REFERRED_FOR_STATS = 10;
    private static final int MAX_GAMES_IN_NEW_POST = 5;
    private static final int MAX_QUESTS_PER_GAME = 3;

    private final QuestRepository questRepository;
    private final QuestSubmissionRepository submissionRepository;
    private final ChannelPostDraftRepository draftRepository;
    private final SeasonalEventService seasonalEventService;
    private final AppSettingRepository settingRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final SquadService squadService;
    private final SquadRepository squadRepository;
    private final TournamentRepository tournamentRepository;
    private final TournamentService tournamentService;
    private final RewardService rewardService;
    private final RewardRequestRepository rewardRequestRepository;
    private final AppUserRepository appUserRepository;
    private final RewardItemRepository rewardItemRepository;
    private final ClubActivityService clubActivityService;
    private final ExcTransactionService excTransactionService;

    @Value("${app.bot-username:}")
    private String botUsername;

    /** Username VPN-бота (VPN2_BOT_USERNAME): для строки «Обменивай токены на VPN» в двух автопостах. Пусто - строки нет. */
    @Value("${app.vpn2-bot-username:}")
    private String vpnBotUsername;

    /** Свой VPN выключен (28.12.2026, владелец) - строку про него в автопостах не пишем. */
    @Value("${app.vpn2-enabled:false}")
    private boolean vpnEnabled;

    /** Выключатель строки про VPN в автопостах (app_settings): значение «false» отключает без деплоя, по умолчанию включена. */
    private static final String VPN_LINE_KEY = "cc.vpnline.enabled";

    public record TypeSettings(boolean enabled, int hour, int dayOfWeek, String lastRun) {}

    // ───────────────────────── настройки ─────────────────────────

    private String get(String key) {
        return settingRepository.findById(key).map(AppSetting::getValue).orElse(null);
    }

    private void put(String key, String value) {
        AppSetting s = settingRepository.findById(key).orElseGet(AppSetting::new);
        s.setKey(key);
        s.setValue(value);
        settingRepository.save(s);
    }

    private static String prefix(String type) {
        return switch (type) {
            case NEW_QUESTS -> "cc.newq.";
            case TOP_QUESTS_WEEK -> "cc.topw.";
            case SQUAD_MIDWEEK -> "cc.sqmid.";
            case SQUAD_RESULTS -> "cc.sqres.";
            case TOURNEY_REG_CLOSING -> "cc.trc.";
            case TOURNEY_ACTIVE -> "cc.tra.";
            case TOURNEY_CANCELLED -> "cc.trx.";
            case WITHDRAW_SUMMARY -> "cc.wsum.";
            case WITHDRAW_MILESTONE -> "cc.wmil.";
            case WITHDRAW_HOWTO -> "cc.whow.";
            case WITHDRAW_PROOF -> "cc.wprf.";
            case HALL_OF_FAME -> "cc.hof.";
            case WEEKLY_RACE -> "cc.race.";
            case LEAGUES_WEEK -> "cc.lgw.";
            case SHOP_NEW -> "cc.shopn.";
            case EGCPASS_PERK -> "cc.pass.";
            case SHOP_POPULAR -> "cc.shopp.";
            case SHOP_ITEMS -> "cc.shopi.";
            case REFERRAL_TOP -> "cc.reftop.";
            case REFERRAL_HOWTO -> "cc.refhow.";
            case REFERRAL_STATS -> "cc.refstat.";
            default -> "cc.sqstat.";
        };
    }

    /** Все автопосты включены по умолчанию (2026-09-26, сетка согласована с владельцем): каждый всё равно идёт админу на согласование, а расписание задаёт день и час; отключить любой можно в админке. */
    private static boolean defaultEnabled(String type) {
        // 17.10.2026 (решение владельца): «Свежие квесты», «Новинки в магазине» и «Лиги недели» из автопостинга убраны - пост про новое владелец
        // делает сам, лиги не нужны. Включить любой можно в «Контент канала».
        return !(NEW_QUESTS.equals(type) || SHOP_NEW.equals(type) || LEAGUES_WEEK.equals(type));
    }

    /** Разовая миграция настроек (17.10.2026): раз и навсегда выключает автопосты, убранные владельцем, даже если раньше они были включены явно.
     *  Маркер cc.migr.20261017 - чтобы после этого владелец мог включить любой из них обратно и перезапуск бота не выключал его снова. */
    private void applyChannelPlanMigration() {
        if (get("cc.migr.20261211") == null) {
            // 11.12.2026 (решение владельца): все разовые и повторяющиеся посты плана и посты раз в 4 недели сняты. Удаляем только
            // неопубликованные черновики (опубликованные и отклонённые остаются как история); маркер - чтобы новая пачка плана не удалялась.
            int removed = 0;
            for (String type : List.of(MANUAL_POST, WITHDRAW_HOWTO, SHOP_ITEMS, REFERRAL_HOWTO)) {
                for (ChannelPostDraft d : draftRepository.findAllByType(type)) {
                    if (!ChannelPostDraft.PENDING.equals(d.getStatus())) continue;
                    draftRepository.delete(d);
                    removed++;
                }
            }
            put("cc.migr.20261211", "1");
            log.info("[ChannelContent] 11.12.2026 plan applied: {} pending draft(s) removed", removed);
        }
        if (get("cc.migr.20261027") == null) {
            // 27.10.2026 (решение владельца): итоги отрядов - понедельник 19 UTC (зазор 4 ч от смены пачки в 15 UTC); код дня выходит раз в неделю,
            // вторник 09 UTC (во вторник это окно свободно на все недели плана; K-напоминания идут по средам).
            put(prefix(SQUAD_RESULTS) + "dow", "1");
            put(prefix(SQUAD_RESULTS) + "hour", "19");
            put("cc.dcode.enabled", "1");
            put("cc.dcode.hour", "9");
            put("cc.dcode.dow", "2");
            put("cc.migr.20261027", "1");
            log.info("[ChannelContent] 27.10.2026 plan applied: SQUAD_RESULTS Mon 19 UTC, DAILY_CODE weekly Tue 09 UTC (enabled)");
        }
        if (get("cc.migr.20261026") == null) {
            // 26.10.2026: объединение еженедельных автопостов (см. ALL_TYPES). Сдвиги из базы перекрывают дефолты, поэтому прописываем явно.
            put(prefix(HALL_OF_FAME) + "dow", "1");
            put(prefix(HALL_OF_FAME) + "hour", "9");
            put(prefix(SQUAD_RESULTS) + "dow", "1");
            put(prefix(SQUAD_RESULTS) + "hour", "16");
            put(prefix(SQUAD_MIDWEEK) + "dow", "3");
            put(prefix(SQUAD_MIDWEEK) + "hour", "5");
            put(prefix(TOP_QUESTS_WEEK) + "dow", "6");
            put(prefix(TOP_QUESTS_WEEK) + "hour", "5");
            put("cc.migr.20261026", "1");
            log.info("[ChannelContent] 26.10.2026 plan applied: HALL_OF_FAME Mon 09 UTC, SQUAD_RESULTS Mon 16 UTC, SQUAD_MIDWEEK Wed 05 UTC, TOP_QUESTS_WEEK Sat 05 UTC");
        }
        if (get("cc.migr.20261021b") == null) {
            // 21.10.2026: «Топ рефереров недели» - понедельник 13 UTC (был среда): данные фиксируются в понедельник 00:00 UTC
            put(prefix(REFERRAL_TOP) + "dow", "1");
            put(prefix(REFERRAL_TOP) + "hour", "13");
            put("cc.migr.20261021b", "1");
            log.info("[ChannelContent] 21.10.2026 plan applied: REFERRAL_TOP -> Mon 13 UTC");
        }
        if (get("cc.migr.20261021") == null) {
            // 21.10.2026: в базе остались старые сдвиги (итоги отрядов во вторник 05 UTC), которые перекрывали новые дефолты. Фиксируем явно:
            // итоги отрядов - понедельник 09 UTC (16:00 МСК+4), «Предметы клуба» - четверг 05 UTC (не совпадают с итогами раз в 4 недели).
            put(prefix(SQUAD_RESULTS) + "dow", "1");
            put(prefix(SQUAD_RESULTS) + "hour", "9");
            put(prefix(SHOP_ITEMS) + "dow", "4");
            put(prefix(SHOP_ITEMS) + "hour", "5");
            put("cc.migr.20261021", "1");
            log.info("[ChannelContent] 21.10.2026 plan applied: SQUAD_RESULTS -> Mon 09 UTC, SHOP_ITEMS -> Thu 05 UTC");
        }
        if (get("cc.migr.20261017c") == null) {
            // «Гонка за Зал славы»: решение владельца 17.10.2026 - пост в канале остаётся (плюс личная рассылка в бота); если успела выключиться миграцией b - включаем обратно
            put(prefix(WEEKLY_RACE) + "enabled", "1");
            put("cc.migr.20261017c", "1");
        }
        if (get("cc.migr.20261017") != null) return;
        for (String type : List.of(NEW_QUESTS, SHOP_NEW, LEAGUES_WEEK)) {
            put(prefix(type) + "enabled", "0");
        }
        put("cc.dcode.enabled", "0");
        put("cc.migr.20261017", "1");
        log.info("[ChannelContent] 17.10.2026 plan applied: NEW_QUESTS, SHOP_NEW, LEAGUES_WEEK and DAILY_CODE auto-posts switched off");
    }

    public TypeSettings settings(String type) {
        String p = prefix(type);
        // Сетка (UTC; МСК = UTC+3): дефолты согласованы с владельцем 2026-09-26.
        // Сетка владельца (06.10.2026), время МСК+4 = UTC+7: слоты 12:00 / 16:00 / 20:00 (= 05 / 09 / 13 UTC), между постами ровно 4 часа;
        // «Свежие квесты» и «Новинки в магазине» в плане не стоят, приходят только когда есть новое, карточка в 00:00 (= 17 UTC).
        int defHour = switch (type) {
            case SQUAD_MIDWEEK, WITHDRAW_HOWTO, SQUAD_STATS, SHOP_POPULAR, TOP_QUESTS_WEEK, WEEKLY_RACE, SHOP_ITEMS -> 5;
            case WITHDRAW_SUMMARY, REFERRAL_STATS, HALL_OF_FAME -> 9; // HALL_OF_FAME: 26.10.2026 «Итоги недели: игроки» в понедельник 09 UTC
            case SQUAD_RESULTS -> 19; // 27.10.2026: понедельник 19 UTC - зазор 4 часа от смены пачки квестов (15 UTC); приз отряда уже выплачен в 00:00 UTC // SQUAD_RESULTS: 21.10.2026 с вторника на понедельник (день расчёта недели)
            case LEAGUES_WEEK, REFERRAL_TOP, REFERRAL_HOWTO, EGCPASS_PERK -> 13;
            case NEW_QUESTS, SHOP_NEW -> 17;
            default -> 12;
        };
        int defDow = switch (type) {
            case HALL_OF_FAME, SQUAD_RESULTS, REFERRAL_TOP -> 1; // REFERRAL_TOP: 21.10.2026 со среды на понедельник (итоги недели не должны выходить в середине следующей)
            case SHOP_ITEMS -> 4; // 21.10.2026: с понедельника на четверг - итоги отрядов переехали на понедельник 09 UTC, раз в 4 недели совпадали бы
            case LEAGUES_WEEK -> 2;
            case SQUAD_MIDWEEK -> 3;
            case WITHDRAW_HOWTO, EGCPASS_PERK -> 4;
            case SQUAD_STATS, SHOP_POPULAR -> 5;
            case TOP_QUESTS_WEEK -> 6;
            case WEEKLY_RACE, WITHDRAW_SUMMARY, REFERRAL_HOWTO, REFERRAL_STATS -> 7;
            default -> 1;
        };
        String en = get(p + "enabled");
        int hour = parseInt(get(p + "hour"), defHour);
        int dow = parseInt(get(p + "dow"), defDow);
        return new TypeSettings(en == null ? defaultEnabled(type) : "1".equals(en), Math.max(0, Math.min(23, hour)), Math.max(1, Math.min(7, dow)), get(p + "last"));
    }

    private static int parseInt(String v, int def) {
        try { return v == null ? def : Integer.parseInt(v.trim()); } catch (NumberFormatException e) { return def; }
    }

    /** Пост о смене пачки квестов публикуется в канал сразу, без карточки на согласование (по умолчанию выключено; решение владельца 06.10.2026,
     *  включается переключателем на экране «Расписание ротации»). Касается только типа QUEST_ROTATION. */
    public boolean isQuestRotationAutoPublish() {
        return "1".equals(get("cc.rot.auto"));
    }

    public boolean toggleQuestRotationAutoPublish() {
        boolean now = !isQuestRotationAutoPublish();
        put("cc.rot.auto", now ? "1" : "0");
        return now;
    }

    public boolean toggleEnabled(String type) {
        boolean now = !settings(type).enabled();
        put(prefix(type) + "enabled", now ? "1" : "0");
        return now;
    }

    public int shiftHour(String type, int delta) {
        int h = (settings(type).hour() + delta + 24) % 24;
        put(prefix(type) + "hour", String.valueOf(h));
        return h;
    }

    public int nextDayOfWeek(String type) {
        int d = settings(type).dayOfWeek() % 7 + 1;
        put(prefix(type) + "dow", String.valueOf(d));
        return d;
    }

    public long pendingCount() {
        return draftRepository.countByStatus(ChannelPostDraft.PENDING)
                - draftRepository.countByTypeAndStatusAndCardSentAtIsNull(MANUAL_POST, ChannelPostDraft.PENDING);
    }

    /** Черновик поста, текст которого собрал другой сервис (например BonusCourseService): уходит админам на согласование как обычный. */
    public ChannelPostDraft createExternalDraft(String type, String text, String meta) {
        return saveDraft(type, text, meta);
    }

    /** Баннер поста «Красная кнопка» (рука Экси тянется к красной кнопке, 07.11.2026); лежит в ресурсах бота, как баннер «Код дня». */
    public static final String RED_BUTTON_BANNER = "resource:red_button_banner.jpg";

    /** То же, но с картинкой: photoFileId с префиксом resource: берётся из ресурсов бота (см. sendBannerAndTextReturningId). */
    public ChannelPostDraft createExternalDraft(String type, String text, String meta, String photoFileId) {
        return saveDraft(type, text, meta, photoFileId);
    }

    // ───────────────────────── опросы Telegram (10.11.2026) ─────────────────────────

    /** Пост-опрос: в тексте черновика после обычного поста (название, суть, вопрос, список вариантов) идёт строка-метка и блок опроса:
     *  вопрос и варианты по строке «• вариант». По ✅ в канал выходит текст, а следом нативный анонимный опрос Telegram (ответом на этот текст). */
    public static final String POLL_MARKER = "[ОПРОС]";

    public record PollSpec(String intro, String question, java.util.List<String> options) { }

    /** Позиция строки-метки опроса (метка стоит в начале строки) или -1, если это обычный пост. */
    private static int pollMarkerIndex(String text) {
        if (text == null) return -1;
        if (text.startsWith(POLL_MARKER)) return 0;
        int i = text.indexOf("\n" + POLL_MARKER);
        return i < 0 ? -1 : i + 1;
    }

    public static boolean isPollText(String text) {
        return pollMarkerIndex(text) >= 0;
    }

    private static String htmlEscape(String s) {
        return s == null ? "" : s.trim().replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /** Собирает текст черновика: пост в формате «название, суть, вопрос, варианты, призыв голосовать» и блок опроса. Лимиты Telegram
     *  (вопрос до 300 символов, 2-10 вариантов, каждый до 100) и длина черновика проверяются сразу, иначе IllegalArgumentException. */
    public static String buildPollText(String title, String essence, String question, java.util.List<String> options, String closing) {
        StringBuilder sb = new StringBuilder();
        sb.append("<b>").append(htmlEscape(title)).append("</b>\n\n");
        if (essence != null && !essence.isBlank()) sb.append(htmlEscape(essence)).append("\n\n");
        sb.append("<b>").append(htmlEscape(question)).append("</b>\n\n");
        for (String o : options) sb.append(htmlEscape(o)).append('\n');
        sb.append('\n').append(closing == null || closing.isBlank() ? "Голосуйте в опросе ниже 👇" : htmlEscape(closing));
        sb.append("\n\n").append(POLL_MARKER).append('\n').append(question == null ? "" : question.trim());
        for (String o : options) sb.append("\n• ").append(o == null ? "" : o.trim());
        String text = sb.toString();
        if (text.length() > 4000) throw new IllegalArgumentException("Пост-опрос длиннее 4000 символов: " + text.length());
        parsePoll(text);
        return text;
    }

    /** Разбирает текст черновика на пост и опрос; IllegalArgumentException, если опрос не проходит лимиты Telegram. */
    public static PollSpec parsePoll(String text) {
        int idx = pollMarkerIndex(text);
        if (idx < 0) throw new IllegalArgumentException("Это не опрос: нет строки " + POLL_MARKER);
        String intro = text.substring(0, idx).trim();
        StringBuilder question = new StringBuilder();
        java.util.List<String> options = new java.util.ArrayList<>();
        for (String line : text.substring(idx + POLL_MARKER.length()).split("\\R")) {
            String l = line.trim();
            if (l.isEmpty()) continue;
            if (l.startsWith("•")) {
                options.add(l.substring(1).trim());
            } else if (l.startsWith("- ")) {
                options.add(l.substring(2).trim());
            } else if (options.isEmpty()) {
                if (question.length() > 0) question.append(' ');
                question.append(l);
            } else {
                throw new IllegalArgumentException("Строка после вариантов должна начинаться с «• »: " + l);
            }
        }
        if (question.length() < 1 || question.length() > 300) {
            throw new IllegalArgumentException("Вопрос опроса: от 1 до 300 символов, сейчас " + question.length());
        }
        if (options.size() < 2 || options.size() > 10) {
            throw new IllegalArgumentException("В опросе нужно от 2 до 10 вариантов, сейчас " + options.size());
        }
        for (String o : options) {
            if (o.isEmpty() || o.length() > 100) {
                throw new IllegalArgumentException("Вариант опроса: от 1 до 100 символов: " + o);
            }
        }
        return new PollSpec(intro, question.toString(), java.util.List.copyOf(options));
    }

    /** Ставит в очередь ручной пост: карточка админам уйдёт в sendAfter (UTC) через deliverDueCards(). Повторно тот же ключ не создаётся
     *  (даже если пост уже опубликован или отклонён). Возвращает true, если черновик создан. */
    public boolean queueManualPost(String key, String rubric, String note, String text, LocalDateTime sendAfter) {
        return queueManualPost(key, rubric, note, text, sendAfter, null);
    }

    /** Токен {{BOT}} в тексте ручного поста заменяется ссылкой на бота («@имя» с t.me-ссылкой), а при незаданном имени бота - пустой строкой. */
    private String botMention() {
        if (botUsername == null || botUsername.isBlank()) return "";
        return "<a href=\"https://t.me/" + botUsername + "\">@" + botUsername + "</a>";
    }

    private String botSectionLink(String section) {
        if (botUsername == null || botUsername.isBlank()) return "";
        return java.util.regex.Matcher.quoteReplacement("<a href=\"https://t.me/" + botUsername + "?start=go_" + section + "\">@" + botUsername + "</a>");
    }

    /** То же, что выше, плюс картинка поста: photo - "resource:имя_файла" (баннер из ресурсов бота) или file_id Telegram; null - без картинки (админ добавит через «Изменить»). */
    public boolean queueManualPost(String key, String rubric, String note, String text, LocalDateTime sendAfter, String photo) {
        text = text.replace("{{BOT}}", botMention());
        // {{BOT:раздел}} - то же, но ссылка ведёт сразу в раздел бота (?start=go_<раздел>, см. openSectionFromDeepLink)
        java.util.regex.Matcher bm = java.util.regex.Pattern.compile("\\{\\{BOT:([a-z]+)\\}\\}").matcher(text);
        text = bm.replaceAll(r -> botSectionLink(r.group(1)));
        if (draftRepository.existsByTypeAndMetaStartingWith(MANUAL_POST, key + "|")) {
            // Время в JSON поправили: ещё не отправленной карточке переносим срок (текст не трогаем - его мог отредактировать админ)
            if (sendAfter.isAfter(LocalDateTime.now())) {
                for (ChannelPostDraft ex : draftRepository.findAllByType(MANUAL_POST)) {
                    if (ex.getMeta() != null && ex.getMeta().startsWith(key + "|") && ChannelPostDraft.PENDING.equals(ex.getStatus())
                            && ex.getCardSentAt() == null && !sendAfter.equals(ex.getSendAfter())) {
                        ex.setSendAfter(sendAfter);
                        draftRepository.save(ex);
                    }
                }
            }
            return false;
        }
        ChannelPostDraft d = new ChannelPostDraft();
        d.setType(MANUAL_POST);
        if (photo != null && !photo.isBlank()) d.setPhotoFileId(photo);
        d.setPostText(text.length() > 4000 ? text.substring(0, 4000) : text);
        String meta = key + "|" + rubric + "|" + (note == null ? "" : note);
        d.setMeta(meta.length() > 2000 ? meta.substring(0, 2000) : meta);
        d.setSendAfter(sendAfter);
        draftRepository.save(d);
        return true;
    }

    /** Снимает ручной пост с согласования (поле disabled в channel_manual_posts.json): ещё не отправленные админам карточки с этим ключом
     *  получают статус REJECTED, уже отправленные и опубликованные не трогаются. Возвращает число отклонённых черновиков. */
    public int cancelManualPost(String key) {
        int cancelled = 0;
        for (ChannelPostDraft d : draftRepository.findAllByType(MANUAL_POST)) {
            if (d.getMeta() != null && (d.getMeta().startsWith(key + "|") || d.getMeta().startsWith(key + "#")) && ChannelPostDraft.PENDING.equals(d.getStatus())
                    && d.getCardSentAt() == null) {
                d.setStatus(ChannelPostDraft.REJECTED);
                draftRepository.save(d);
                cancelled++;
            }
        }
        return cancelled;
    }

    // ───────────────────────── черновики ─────────────────────────

    public Optional<ChannelPostDraft> findDraft(Long id) {
        return draftRepository.findById(id);
    }

    /** Последний созданный черновик этого типа (любого статуса) - для предпросмотра текста в админке «Контент канала». */
    public Optional<ChannelPostDraft> latestDraft(String type) {
        return draftRepository.findFirstByTypeOrderByIdDesc(type);
    }

    public void updateText(Long id, String text) {
        draftRepository.findById(id).ifPresent(d -> {
            d.setPostText(text.length() > 4000 ? text.substring(0, 4000) : text);
            draftRepository.save(d);
        });
    }

    public void updatePhoto(Long id, String fileId) {
        draftRepository.findById(id).ifPresent(d -> {
            d.setPhotoFileId(fileId);
            draftRepository.save(d);
        });
    }

    public void markPublished(Long id) {
        draftRepository.findById(id).ifPresent(d -> {
            d.setStatus(ChannelPostDraft.PUBLISHED);
            d.setPublishedAt(LocalDateTime.now());
            draftRepository.save(d);
        });
    }

    public void markRejected(Long id) {
        draftRepository.findById(id).ifPresent(d -> {
            d.setStatus(ChannelPostDraft.REJECTED);
            draftRepository.save(d);
        });
    }

    private ChannelPostDraft saveDraft(String type, String text, String meta) {
        return saveDraft(type, text, meta, null);
    }

    private ChannelPostDraft saveDraft(String type, String text, String meta, String photoFileId) {
        ChannelPostDraft d = new ChannelPostDraft();
        d.setPhotoFileId(photoFileId);
        d.setType(type);
        d.setPostText(text.length() > 4000 ? text.substring(0, 4000) : text);
        d.setMeta(meta);
        if (isDelayedEvent(type)) d.setSendAfter(nextSlot(type));
        d = draftRepository.save(d);
        if (d.getSendAfter() != null && d.getSendAfter().isAfter(LocalDateTime.now())) {
            log.info("[ChannelContent] Draft {} ({}) created, card will be sent at {} UTC", d.getId(), type, d.getSendAfter());
            return d; // карточку разошлёт deliverDueCards() в назначенный час
        }
        try {
            eventPublisher.publishEvent(new ChannelPostDraftEvent(this, d.getId()));
        } catch (Exception e) {
            log.warn("[ChannelContent] Failed to publish draft event {}", d.getId(), e);
        }
        return d;
    }

    // ───────────────────────── расписание ─────────────────────────

    /** Ближайший день недели и час типа (по настройкам), не раньше текущего момента. */
    private LocalDateTime nextSlot(String type) {
        TypeSettings s = settings(type);
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime slot = now.toLocalDate().atTime(s.hour(), 0);
        int diff = (s.dayOfWeek() - now.getDayOfWeek().getValue() + 7) % 7;
        slot = slot.plusDays(diff);
        if (!slot.isAfter(now)) slot = slot.plusDays(7);
        return slot;
    }

    /** Рассылает админам карточки событийных постов, у которых наступил назначенный час. */
    private void deliverDueCards() {
        LocalDateTime now = LocalDateTime.now();
        for (ChannelPostDraft d : draftRepository.findAllByStatusAndCardSentAtIsNull(ChannelPostDraft.PENDING)) {
            if (d.getSendAfter() == null || d.getSendAfter().isAfter(now)) continue;
            try {
                d.setCardSentAt(now);
                draftRepository.save(d);
                eventPublisher.publishEvent(new ChannelPostDraftEvent(this, d.getId()));
            } catch (Exception e) {
                log.error("[ChannelContent] Failed to deliver card for draft {}", d.getId(), e);
            }
        }
    }

    /** Разведение раз-в-2-недели и раз-в-4-недели постов по разным неделям (индекс недели от понедельника): по неделям набор не совпадает. */
    private static boolean phaseOk(String type) {
        return phaseOk(type, LocalDate.now());
    }

    private static boolean phaseOk(String type, LocalDate date) {
        long week = (date.toEpochDay() - 4) / 7; // 1970-01-05 - понедельник
        return switch (type) {
            case SQUAD_STATS, REFERRAL_STATS -> week % 2 == 0;
            case SHOP_POPULAR, WITHDRAW_SUMMARY -> week % 2 == 1;
            case EGCPASS_PERK -> week % 4 == 0;
            case WITHDRAW_HOWTO -> week % 4 == 1;
            case SHOP_ITEMS -> week % 4 == 2;
            case REFERRAL_HOWTO -> week % 4 == 3;
            default -> true;
        };
    }

    /** Строка общего расписания: момент (UTC), название, ручной ли пост. */
    public record ScheduleEntry(LocalDateTime atUtc, String title, boolean manual, Long draftId) { }

    /** Автопост по расписанию на дату (в календаре админки): тип и момент выхода (UTC). Дата - календарная по UTC+7 (часовой пояс владельца). */
    public record AutoOnDate(LocalDateTime atUtc, String type) { }

    /** Включённые автопосты, которые по настройкам (день недели, час, чередование 2/4 недели) выходят в указанную дату по UTC+7. Для прошлых дат - то, что было по расписанию. */
    public List<AutoOnDate> autoEntriesOnLocalDate(LocalDate localDate) {
        List<AutoOnDate> out = new java.util.ArrayList<>();
        for (String type : ALL_TYPES) {
            if (isEventType(type) && !isDelayedEvent(type)) continue;
            if (NEW_QUESTS.equals(type) || SHOP_NEW.equals(type)) continue;
            TypeSettings st = settings(type);
            if (!st.enabled()) continue;
            for (int back = 0; back <= 1; back++) {
                LocalDate utcDate = localDate.minusDays(back);
                if (utcDate.getDayOfWeek().getValue() != st.dayOfWeek() || !phaseOk(type, utcDate)) continue;
                LocalDateTime at = utcDate.atTime(st.hour(), 0);
                if (at.plusHours(7).toLocalDate().equals(localDate)) out.add(new AutoOnDate(at, type));
            }
        }
        out.sort(java.util.Comparator.comparing(AutoOnDate::atUtc));
        return out;
    }

    /** Ручной пост из очереди плана с любым статусом (для экрана «Контент канала» по дням): время карточки (UTC), рубрика, статус черновика, ушла ли карточка админам. */
    public record ManualQueueEntry(Long draftId, LocalDateTime atUtc, String rubric, String status, boolean cardSent) { }

    /** Все ручные посты плана (любого статуса) целиком - для зеркала в канал-черновик (текст, картинка, срок, статус). */
    public List<ChannelPostDraft> manualDraftsForMirror() {
        return draftRepository.findAllByType(MANUAL_POST);
    }

    public List<ManualQueueEntry> manualQueue() {
        List<ManualQueueEntry> out = new java.util.ArrayList<>();
        for (ChannelPostDraft d : draftRepository.findAllByType(MANUAL_POST)) {
            if (d.getSendAfter() == null) continue;
            String[] m = d.getMeta() == null ? new String[0] : d.getMeta().split("\\|", 3);
            out.add(new ManualQueueEntry(d.getId(), d.getSendAfter(), m.length > 1 ? m[1] : "Пост из плана", d.getStatus(), d.getCardSentAt() != null));
        }
        out.sort(java.util.Comparator.comparing(ManualQueueEntry::atUtc));
        return out;
    }

    /** Ближайшие `days` суток по реальным настройкам: включённые автопосты по дню/часу (с учётом чередования раз в 2 и 4 недели)
     *  плюс очередь ручных постов. Нужен экрану «Контент канала → Расписание», чтобы владелец видел наслоения. Событийные посты без часа
     *  (пруфы, вехи, турнирные) не входят. */
    public List<ScheduleEntry> upcomingSchedule(int days, java.util.function.Function<String, String> titleOf) {
        LocalDateTime now = LocalDateTime.now();
        List<ScheduleEntry> out = new java.util.ArrayList<>();
        for (String type : ALL_TYPES) {
            if (isEventType(type) && !isDelayedEvent(type)) continue;
            if (NEW_QUESTS.equals(type) || SHOP_NEW.equals(type)) continue;
            TypeSettings st = settings(type);
            if (!st.enabled()) continue;
            for (int i = 0; i <= days; i++) {
                LocalDate d = now.toLocalDate().plusDays(i);
                if (d.getDayOfWeek().getValue() != st.dayOfWeek() || !phaseOk(type, d)) continue;
                LocalDateTime at = d.atTime(st.hour(), 0);
                if (at.isAfter(now) && at.isBefore(now.plusDays(days))) out.add(new ScheduleEntry(at, titleOf.apply(type), false, null));
            }
        }
        for (ChannelPostDraft d : draftRepository.findAllByType(MANUAL_POST)) {
            if (!ChannelPostDraft.PENDING.equals(d.getStatus()) || d.getSendAfter() == null || d.getCardSentAt() != null) continue;
            if (d.getSendAfter().isBefore(now.plusDays(days))) {
                String[] m = d.getMeta() == null ? new String[0] : d.getMeta().split("\\|", 3);
                out.add(new ScheduleEntry(d.getSendAfter(), m.length > 1 ? m[1] : "Пост из плана", true, d.getId()));
            }
        }
        out.sort(java.util.Comparator.comparing(ScheduleEntry::atUtc));
        return out;
    }

    /** Повторяющиеся посты плана (26.11.2026): базовый ключ -> период в днях. Заполняет ChannelManualPostSeeder из поля repeatDays. */
    private final java.util.Map<String, Integer> repeatingPosts = new java.util.concurrent.ConcurrentHashMap<>();

    /** Сколько ждать решения по карточке повторяющегося поста, прежде чем всё равно запланировать следующий выпуск. */
    private static final int REPEAT_STALE_DAYS = 7;

    public void registerRepeatingPost(String key, int everyDays) {
        if (everyDays > 0) repeatingPosts.put(key, everyDays);
    }

    /** Создаёт следующий выпуск повторяющегося поста, когда по предыдущему принято решение (опубликован или отклонён) либо карточка висит
     *  дольше REPEAT_STALE_DAYS. Текст и картинка берутся из предыдущего выпуска вместе с правками админа. Пропущенные сроки не догоняются:
     *  берётся первый будущий слот того же дня недели и часа. Ключ следующего выпуска - "база#номер". */
    private void queueRepeatingPosts(LocalDateTime now) {
        if (repeatingPosts.isEmpty()) return;
        List<ChannelPostDraft> manual = draftRepository.findAllByType(MANUAL_POST);
        repeatingPosts.forEach((key, every) -> {
            ChannelPostDraft last = null;
            int issues = 0;
            for (ChannelPostDraft d : manual) {
                String m = d.getMeta();
                if (m == null || !(m.startsWith(key + "|") || m.startsWith(key + "#"))) continue;
                issues++;
                if (last == null || d.getId() > last.getId()) last = d;
            }
            if (last == null || last.getSendAfter() == null) return;
            if (ChannelPostDraft.PENDING.equals(last.getStatus())
                    && (last.getCardSentAt() == null || last.getSendAfter().isAfter(now.minusDays(REPEAT_STALE_DAYS)))) return;
            LocalDateTime next = last.getSendAfter().plusDays(every);
            while (!next.isAfter(now)) next = next.plusDays(every);
            String[] parts = last.getMeta().split("\\|", 2);
            ChannelPostDraft d = new ChannelPostDraft();
            d.setType(MANUAL_POST);
            d.setPhotoFileId(last.getPhotoFileId());
            d.setPostText(last.getPostText());
            d.setMeta(key + "#" + (issues + 1) + "|" + (parts.length > 1 ? parts[1] : ""));
            d.setSendAfter(next);
            draftRepository.save(d);
            log.info("[ChannelContent] Repeating post {} queued for {} UTC", key, next);
        });
    }

    /** Раз в 10 минут: если автопост включён, наступил его час (по времени сервера, UTC) и сегодня ещё не формировался - делаем черновик. */
    @Scheduled(fixedDelay = 600_000, initialDelay = 120_000)
    public void tick() {
        LocalDateTime now = LocalDateTime.now();
        try {
            applyChannelPlanMigration();
        } catch (Exception e) {
            log.error("[ChannelContent] applyChannelPlanMigration failed", e);
        }
        try {
            queueRepeatingPosts(now);
        } catch (Exception e) {
            log.error("[ChannelContent] queueRepeatingPosts failed", e);
        }
        try {
            deliverDueCards();
        } catch (Exception e) {
            log.error("[ChannelContent] deliverDueCards failed", e);
        }
        try {
            dailyCodeTick(now);
        } catch (Exception e) {
            log.error("[ChannelContent] dailyCodeTick failed", e);
        }
        for (String type : ALL_TYPES) {
            if (isEventType(type)) continue; // событийные/по срокам турнира: см. onSquadPrize, tournamentTick, onTournamentCancelled
            try {
                TypeSettings s = settings(type);
                // 07.12.2026: окно догона 4 часа вместо ровно одного часа - если бот перезапускали (deploy) в час выхода, пост всё равно сформируется в тот же день;
                // не больше одного раза в день на тип (маркер last), так что пачек и залпов нет
                if (!s.enabled() || now.getHour() < s.hour() || now.getHour() > s.hour() + 3) continue;
                boolean weekly = !NEW_QUESTS.equals(type) && !SHOP_NEW.equals(type);
                if (weekly && now.getDayOfWeek().getValue() != s.dayOfWeek()) continue;
                if (!phaseOk(type)) continue;
                String today = LocalDate.now().toString();
                if (today.equals(s.lastRun())) continue;
                int every = intervalDays(type);
                if (every > 7 && s.lastRun() != null) {
                    try {
                        if (LocalDate.parse(s.lastRun()).isAfter(LocalDate.now().minusDays(every))) continue; // раз в 2 или 4 недели
                    } catch (Exception ignored) { }
                }
                put(prefix(type) + "last", today);
                runScheduledCreate(type);
            } catch (Exception e) {
                log.error("[ChannelContent] Scheduled run failed for {}", type, e);
            }
        }
        try {
            catchUpMissed(now);
        } catch (Exception e) {
            log.error("[ChannelContent] catchUpMissed failed", e);
        }
    }

    private void runScheduledCreate(String type) {
        switch (type) {
            case NEW_QUESTS -> createNewQuestsDraft(false);
            case TOP_QUESTS_WEEK -> createTopQuestsDraft(false);
            case SQUAD_MIDWEEK -> createSquadMidweekDraft(false);
            case WITHDRAW_SUMMARY -> createWithdrawSummaryDraft(false);
            case WITHDRAW_HOWTO -> createWithdrawHowToDraft();
            case SHOP_NEW -> createShopNewDraft(false);
            case EGCPASS_PERK -> createEgcPassDraft();
            case SHOP_POPULAR -> createShopPopularDraft(false);
            case SHOP_ITEMS -> createShopItemsDraft();
            case REFERRAL_HOWTO -> createReferralHowToDraft();
            case REFERRAL_STATS -> createReferralStatsDraft(false);
            default -> createSquadStatsDraft(false);
        }
    }

    /** Сколько дней назад пропущенный выход ещё догоняем (07.12.2026, владелец: пропущенный пост должен прийти в следующий раз, а не отмениться). */
    private static final int CATCH_UP_DAYS = 6;

    /** Догон пропущенных автопостов: если по расписанию (день недели, чередование 2/4 недели) выход был за последние CATCH_UP_DAYS дней, окно 4 часа уже закрылось,
     *  а маркер last старше этого выхода - формируем пост сейчас. Не больше одного за проход (раз в 10 минут) и только днём (03-17 UTC), чтобы карточки не пришли пачкой
     *  и ночью. Маркер last ставится на дату пропущенного выхода, а не на сегодня: следующий обычный выход по расписанию не сдвигается. */
    private void catchUpMissed(LocalDateTime now) {
        int hourUtc = now.getHour();
        if (hourUtc < 3 || hourUtc >= 17) return;
        for (String type : ALL_TYPES) {
            if (isEventType(type)) continue;
            if (NEW_QUESTS.equals(type) || SHOP_NEW.equals(type)) continue;
            TypeSettings s = settings(type);
            if (!s.enabled()) continue;
            LocalDate missed = null;
            for (int back = 0; back <= CATCH_UP_DAYS; back++) {
                LocalDate d = now.toLocalDate().minusDays(back);
                if (d.getDayOfWeek().getValue() != s.dayOfWeek() || !phaseOk(type, d)) continue;
                if (!d.atTime(Math.min(23, s.hour() + 3), 59).isBefore(now)) continue; // окно этого выхода ещё не закрылось: его ведёт обычная проверка
                missed = d;
                break;
            }
            if (missed == null) continue;
            // Недельные посты («Гонка недели», «Топы недели») привязаны к неделе: после понедельника 00:00 UTC (сброс) их уже не догоняем, иначе выйдет «середина недели» с нулями
            if (intervalDays(type) <= 7) {
                java.time.temporal.TemporalAdjuster monday = java.time.temporal.TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY);
                if (!missed.with(monday).equals(now.toLocalDate().with(monday))) continue;
            }
            String lastRun = s.lastRun();
            if (lastRun != null) {
                try {
                    if (!LocalDate.parse(lastRun).isBefore(missed)) continue; // этот выход уже был (или позже)
                } catch (Exception ignored) { }
            }
            put(prefix(type) + "last", missed.toString());
            log.info("[ChannelContent] Catch-up for missed {} (scheduled {})", type, missed);
            runScheduledCreate(type);
            return; // не больше одного за проход
        }
    }

    // ───────────────────────── «код дня» ─────────────────────────

    /** Автопост кода дня по умолчанию ВЫКЛЮЧЕН (решение владельца 17.10.2026: код выходит не каждый день и запускается вручную: «Создать пост с кодом сейчас» или «Обычный пост: цель или код»). */
    public boolean isDailyCodeEnabled() {
        return "1".equals(get("cc.dcode.enabled"));
    }

    public boolean setDailyCodeEnabled(boolean enabled) {
        put("cc.dcode.enabled", enabled ? "1" : "0");
        return enabled;
    }

    public int dailyCodeHour() {
        return Math.max(0, Math.min(23, parseInt(get("cc.dcode.hour"), 9)));
    }

    /** День недели автопоста «Код дня» (1 = понедельник ... 7 = воскресенье, UTC); по умолчанию вторник: пост выходит раз в неделю (27.10.2026). */
    public int dailyCodeDow() {
        return Math.max(1, Math.min(7, parseInt(get("cc.dcode.dow"), 2)));
    }

    public int setDailyCodeDow(int dow) {
        int d = Math.max(1, Math.min(7, dow));
        put("cc.dcode.dow", String.valueOf(d));
        return d;
    }

    public int setDailyCodeHour(int hourUtc) {
        int h = Math.max(0, Math.min(23, hourUtc));
        put("cc.dcode.hour", String.valueOf(h));
        return h;
    }

    /** Раз в ClubActivityService.CODE_EVERY_DAYS дня в заданный час (UTC) создаёт черновик поста с кодом; публикация - только после одобрения админом
     *  (с 01.11.2026 расписание по дням недели не используется: раньше пост был раз в неделю). */
    private void dailyCodeTick(LocalDateTime now) {
        if (!isDailyCodeEnabled() || now.getHour() < dailyCodeHour() || now.getHour() > dailyCodeHour() + 3) return; // окно догона 4 часа (07.12.2026), см. tick()
        LocalDate today = LocalDate.now();
        String last = get("cc.dcode.last");
        if (today.toString().equals(last)) return;
        if (last != null) {
            try {
                if (LocalDate.parse(last).plusDays(ClubActivityService.CODE_EVERY_DAYS).isAfter(today)) return;
            } catch (Exception ignored) {
                // непонятная дата в настройке - считаем, что пора
            }
        }
        // Дату фиксируем только если черновик реально создан: пропуск из-за неодобренного прошлого черновика не должен сжигать слот на 2 дня.
        if (createDailyCodeDraft(false).isPresent()) {
            put("cc.dcode.last", today.toString());
        }
    }

    /** force=true - ручной запуск админом (/dailycode now): создаёт новый черновик, даже если сегодня уже был. */
    public Optional<ChannelPostDraft> createDailyCodeDraft(boolean force) {
        Optional<ChannelPostDraft> latest = draftRepository.findFirstByTypeOrderByIdDesc(DAILY_CODE);
        if (!force && latest.isPresent() && ChannelPostDraft.PENDING.equals(latest.get().getStatus())) {
            // 10.11.2026: неодобренный черновик старше 20 часов не блокирует автопост вечно (код дня теряет смысл за сутки) - закрываем его и делаем новый
            ChannelPostDraft stale = latest.get();
            if (stale.getCreatedAt() != null && stale.getCreatedAt().isBefore(LocalDateTime.now().minusHours(20))) {
                stale.setStatus(ChannelPostDraft.REJECTED);
                draftRepository.save(stale);
                log.info("[ChannelContent] DAILY_CODE: stale draft {} (created {}) closed, creating a new one", stale.getId(), stale.getCreatedAt());
            } else {
                log.info("[ChannelContent] DAILY_CODE skipped: previous draft {} still waits for approval", stale.getId());
                return Optional.empty();
            }
        }
        String code = clubActivityService.generateCode();
        // Вид поста задан владельцем 04.12.2026 под ленту Telegram: первая строка - что даёт код и сколько он живёт, сам код сразу под ней
        StringBuilder sb = new StringBuilder("🔑 <b>Код дня: билет и XP за 10 секунд, успей за ").append(ClubActivityService.CODE_TTL_HOURS).append(" часа!</b>\n\n");
        sb.append("<code>").append(code).append("</code>\n\n");
        sb.append("Нажми на код, чтобы скопировать, затем кнопку «Ввести код» под постом и вставь его в боте.\n\n");
        sb.append("Каждый седьмой код подряд даёт ещё и EXC 🔥\n\n");
        sb.append("<b>Поймай ").append(ClubActivityService.MONTHLY_CODES_TARGET).append(" кодов за месяц, и в начале следующего твой лимит вывода вырастет.</b>");
        return Optional.of(saveDraft(DAILY_CODE, sb.toString(), code, DAILY_CODE_BANNER));
    }

    // ───────────────────────── «новые квесты» ─────────────────────────

    private static boolean plainGameQuest(Quest q) {
        String g = q.getGameName();
        return q.isActive() && !q.isSponsored() && !q.isExternalAutoApprove() && q.getSponsorId() == null
                && g != null && !g.isBlank() && !"UGC".equalsIgnoreCase(g)
                && !g.contains("://") && !g.contains("t.me") && !g.matches(".*\\S/\\S.*");
    }

    private static boolean autoVerified(Quest q) {
        return q.getBrawlVerifyType() != null || q.getClashVerifyType() != null || q.getClashRoyaleVerifyType() != null
                || q.getDotaVerifyType() != null || q.getCs2VerifyType() != null || q.getPubgVerifyType() != null;
    }

    /** @param force true - ручной запуск из админки (без отметки берёт квесты за 3 дня); false - автозапуск (без отметки только ставит её). */
    public Optional<ChannelPostDraft> createNewQuestsDraft(boolean force) {
        LocalDateTime now = LocalDateTime.now();
        String wmRaw = get("cc.newq.wm");
        LocalDateTime since;
        if (wmRaw == null) {
            if (!force) {
                put("cc.newq.wm", now.toString());
                log.info("[ChannelContent] NEW_QUESTS watermark initialised, no post on first auto run");
                return Optional.empty();
            }
            since = now.minusDays(3);
        } else {
            try { since = LocalDateTime.parse(wmRaw); } catch (Exception e) { since = now.minusDays(3); }
        }
        Set<Long> already = new HashSet<>();
        for (ChannelPostDraft d : draftRepository.findAllByType(NEW_QUESTS)) {
            if (d.getMeta() == null) continue;
            for (String id : d.getMeta().split(",")) {
                try { already.add(Long.parseLong(id.trim())); } catch (NumberFormatException ignored) { }
            }
        }
        final LocalDateTime from = since;
        List<Quest> fresh = questRepository.findAll().stream()
                .filter(ChannelContentService::plainGameQuest)
                .filter(q -> q.getCreatedAt() != null && !q.getCreatedAt().isBefore(from))
                .filter(q -> !already.contains(q.getId()))
                .sorted(Comparator.comparingLong(Quest::getRewardCoins).reversed())
                .toList();
        put("cc.newq.wm", now.toString());
        if (fresh.isEmpty()) return Optional.empty();

        Map<String, List<Quest>> byGame = new LinkedHashMap<>();
        fresh.stream().collect(Collectors.groupingBy(Quest::getGameName)).entrySet().stream()
                .sorted((a, b) -> Integer.compare(b.getValue().size(), a.getValue().size()))
                .forEach(e -> byGame.put(e.getKey(), e.getValue()));

        StringBuilder sb = new StringBuilder("🆕 <b>Свежие квесты подъехали!</b>\n\n");
        sb.append("Закинули <b>").append(fresh.size()).append("</b> ").append(plural(fresh.size(), "новый квест", "новых квеста", "новых квестов")).append(", глянь, что там 👀\n\n");
        int shownGames = 0;
        boolean anyAuto = false;
        for (Map.Entry<String, List<Quest>> e : byGame.entrySet()) {
            if (shownGames++ >= MAX_GAMES_IN_NEW_POST) break;
            List<Quest> qs = e.getValue();
            sb.append("🎮 <b>").append(esc(e.getKey())).append("</b>\n");
            int n = 0;
            for (Quest q : qs) {
                if (n++ >= MAX_QUESTS_PER_GAME) break;
                boolean auto = autoVerified(q);
                anyAuto |= auto;
                sb.append("• ").append(esc(q.getTitle())).append(" - <b>").append(num(q.getRewardCoins())).append(" EXC</b>").append(auto ? " ⚡" : "").append("\n");
            }
            if (qs.size() > MAX_QUESTS_PER_GAME) sb.append("и ещё ").append(qs.size() - MAX_QUESTS_PER_GAME).append(" в запасе\n");
            sb.append("\n");
        }
        int hiddenGames = byGame.size() - MAX_GAMES_IN_NEW_POST;
        if (hiddenGames > 0) sb.append("Ещё в других играх тоже есть что забрать: ").append(hiddenGames).append("\n\n");
        if (anyAuto) sb.append("⚡ - тут бот сам считает прогресс. Красота.\n\n");
        String link = botLink().stripLeading();
        if (!link.isEmpty()) sb.append(link).append("\n\n");
        sb.append(ending(fresh.size(), "Ну что, какой берёшь первым?", "Ставь 🔥, если уже выбрал", "Всё уже ждёт в боте, залетай"));
        String meta = fresh.stream().map(q -> String.valueOf(q.getId())).collect(Collectors.joining(","));
        return Optional.of(saveDraft(NEW_QUESTS, sb.toString(), meta, NEW_QUESTS_BANNER));
    }

    // ───────────────────────── «топ квестов недели» ─────────────────────────

    public Optional<ChannelPostDraft> createTopQuestsDraft(boolean force) {
        LocalDateTime since = LocalDateTime.now().minusDays(7);
        long total = submissionRepository.countApprovedSince(since);
        if (!force && total < MIN_WEEK_COMPLETIONS) {
            log.info("[ChannelContent] TOP_QUESTS_WEEK skipped: only {} completions this week", total);
            return Optional.empty();
        }
        List<Object[]> rows = submissionRepository.findTopQuestsByCompletionsSince(since);
        List<String> lines = new ArrayList<>();
        String[] marks = {"🥇", "🥈", "🥉", "4️⃣", "5️⃣"};
        for (Object[] r : rows) {
            if (lines.size() >= 5) break;
            Long questId = ((Number) r[0]).longValue();
            Quest q = questRepository.findById(questId).orElse(null);
            if (q == null || !plainGameQuest(q)) continue;
            long cnt = ((Number) r[4]).longValue();
            lines.add(marks[lines.size()] + " " + esc(q.getGameName()) + ": " + esc(shortTopTitle(q.getTitle())) + " - " + cnt + " " + plural((int) cnt, "раз", "раза", "раз"));
        }
        if (lines.isEmpty()) return Optional.empty();
        // Вид поста задан владельцем 04.12.2026 под ленту Telegram: первая строка - новость с цифрой, квесты и рефереры по строке на место
        // Живая подача (владелец 07.12.2026)
        StringBuilder sb = new StringBuilder("🏆 <b>Игроки закрыли ").append(num(total)).append(" ").append(plural((int) Math.min(total, Integer.MAX_VALUE), "квест", "квеста", "квестов"))
                .append(" за неделю!</b>\n\nВот что закрывали чаще всего👇\n\n");
        // Вид поста по образцу владельца 26.12.2026: списки цитатами, заголовки и строка со ссылкой жирные
        sb.append("<blockquote>").append(String.join("\n", lines)).append("</blockquote>\n\n");
        sb.append(referralWeekBlock());
        // Формулировка согласована владельцем 07.11.2026 (по его правке поста): без вопроса в конце, ссылка одной строкой
        if (botUsername != null && !botUsername.isBlank()) {
            sb.append("<b>📲 Все квесты ждут в боте 👉 <a href=\"https://t.me/").append(botUsername).append("?start=go_quests\">ВЗЯТЬ КВЕСТ</a></b>");
        }
        return Optional.of(saveDraft(TOP_QUESTS_WEEK, sb.toString(), null, TOP_QUESTS_BANNER));
    }

    /** «Выиграй бой 5 раз...» / «Сразись в бою 8 раз» - разбор названия квеста для короткой строки в посте. */
    private static final java.util.regex.Pattern WIN_TITLE = java.util.regex.Pattern.compile("^Выиграй бой (\\d+) раз(?:а)?\\s*(.*)$");
    private static final java.util.regex.Pattern FIGHT_TITLE = java.util.regex.Pattern.compile("^Сразись в бою (\\d+) раз(?:а)?$");
    private static final java.util.regex.Pattern MODE_NAME = java.util.regex.Pattern.compile("«([^»]+)»");
    /** Название режима после «в» (предложный падеж); режима нет в списке - «в режиме «Название»». */
    private static final Map<String, String> MODE_IN = Map.of("Броулбол", "Броулболе", "Захват кристаллов", "Захвате кристаллов",
            "Горячая зона", "Горячей зоне", "Нокаут", "Нокауте", "Баскетбол", "Баскетболе");

    /** Короткое название квеста для поста «топ квестов недели» (образец владельца 26.12.2026): «3 атаки», «8 боёв», «5 побед в «Броулболе»».
     *  Оговорка «или «Любое столкновение»» опускается. Незнакомая формулировка остаётся как есть. */
    private String shortTopTitle(String title) {
        if (title == null) return "";
        String t = title.trim();
        java.util.regex.Matcher fight = FIGHT_TITLE.matcher(t);
        if (fight.matches()) {
            int n = Integer.parseInt(fight.group(1));
            return n + " " + plural(n, "бой", "боя", "боёв");
        }
        java.util.regex.Matcher win = WIN_TITLE.matcher(t);
        if (win.matches()) {
            int n = Integer.parseInt(win.group(1));
            String wins = n + " " + plural(n, "победа", "победы", "побед");
            String rest = win.group(2);
            if (rest.startsWith("с бойцом ")) return wins + ": " + rest.substring("с бойцом ".length());
            if (!rest.startsWith("в режиме ")) return rest.isEmpty() ? wins : wins + " " + rest;
            List<String> modes = new ArrayList<>();
            java.util.regex.Matcher mode = MODE_NAME.matcher(rest);
            while (mode.find()) modes.add(mode.group(1));
            if (modes.size() > 1) modes.remove("Любое столкновение");
            if (modes.size() != 1) return wins + " " + rest;
            String in = MODE_IN.get(modes.get(0));
            return wins + (in != null ? " в «" + in + "»" : " в режиме «" + modes.get(0) + "»");
        }
        if (t.startsWith("Выиграй ") && t.endsWith(" в мультиплеере")) {
            return t.substring("Выиграй ".length(), t.length() - " в мультиплеере".length());
        }
        if (t.startsWith("Набери ") || t.startsWith("Сыграй ")) return t.substring(t.indexOf(' ') + 1);
        return t;
    }

    // ───────────────────────── отряды ─────────────────────────

    /** Блок «Топ рефереров недели» для «Топов недели» (суббота): текущая неделя с понедельника 00:00 UTC, тот же рейтинг по EXC от рефералов, что показывает бот.
     *  Призы недели выплачиваются в понедельник, поэтому без слов «получили». Пусто, если никто ничего не заработал на рефералах. */
    private String referralWeekBlock() {
        try {
            LocalDateTime weekStart = LocalDate.now().with(DayOfWeek.MONDAY).atStartOfDay();
            List<Object[]> rows = excTransactionService.findReferralEarningsRankingBetween(weekStart, LocalDateTime.now());
            String[] marks = {"🥇", "🥈", "🥉"};
            StringBuilder sb = new StringBuilder();
            int shown = 0;
            for (Object[] row : rows) {
                if (shown >= marks.length) break;
                long earned = ((Number) row[1]).longValue();
                if (earned <= 0) continue;
                AppUser u = appUserRepository.findById((Long) row[0]).orElse(null);
                if (u == null) continue;
                sb.append(marks[shown]).append(" ").append(esc(publicNick(u.getNickname()))).append(" - +").append(num(earned)).append(" EXC от рефералов\n");
                shown++;
            }
            if (shown == 0) return "";
            return "<b>Рефералы недели:</b>\n<blockquote>" + sb.toString().stripTrailing() + "</blockquote>\n\nПризы недели выплатим в понедельник.\n\n";
        } catch (Exception e) {
            log.warn("[ChannelContent] Referral block for weekly tops failed", e);
            return "";
        }
    }

    private static final String[] BAD_WORDS = {"хуй", "хуе", "хуя", "пизд", "ебан", "ебат", "ёбан", "ёбат", "бляд", "блят", "сука", "сучк",
            "мудак", "мудил", "пидор", "пидар", "гандон", "залуп", "шлюх", "нацист", "fuck", "shit", "nigg"};

    /** Название отряда придумывает игрок: в автопост не берём ссылки, @упоминания и явную брань (админ всё равно смотрит пост перед публикацией). */
    private static String safeName(String name) {
        if (name == null || name.isBlank()) return null;
        String low = name.toLowerCase(Locale.ROOT);
        if (low.contains("://") || low.contains("t.me") || low.contains("@") || low.contains("www.")
                || low.matches(".*\\w\\.(ru|com|net|org|io|me|gg|ly|tv|xyz|club|site)\\b.*")) return null;
        for (String w : BAD_WORDS) if (low.contains(w)) return null;
        return name.trim();
    }

    /** Декоративный баннер «Гонка отрядов» - один и тот же на каждый пост, зашит в ресурсы бота (не Telegram file_id),
     *  см. GamePlatformBot.RESOURCE_BANNER_PREFIX/sendBannerAndText. */
    private static final String SQUAD_MIDWEEK_BANNER = "resource:squad_race_midweek_fluffy.jpg"; // 18.11.2026: пушистый Экси, «Гонка отрядов / Экватор недели»

    /** Баннер поста «новые квесты» (клуб в янтарно-фиолетовой палитре, 04.10.2026); лежит в ресурсах бота, как и баннер гонки отрядов. */
    private static final String NEW_QUESTS_BANNER = "resource:new_quests_banner.png";

    /** Баннер поста «топ квестов недели»: официальные арты Brawl Stars, Clash Royale и Clash of Clans с кубком (04.10.2026). */
    private static final String TOP_QUESTS_BANNER = "resource:top_quests_banner.png";

    /** Баннер поста «как вывести EXC»: токен EXC со стрелкой к звезде Telegram Stars на фоне арены (06.10.2026), один на обе заготовки. */
    private static final String WITHDRAW_HOWTO_BANNER = "resource:withdraw_howto_banner.jpg";

    /** Баннер поста «Гонка за Зал славы»: Экси бежит к пьедесталу с короной в стиле баннера Зала славы (18.10.2026, согласован владельцем); лежит в ресурсах бота. */
    private static final String WEEKLY_RACE_BANNER = "resource:weekly_race_banner.jpg";

    /** «Гонка отрядов - экватор недели» (раньше тизер жил в памяти бота): топ-5 недельного рейтинга, отставание второго от лидера, приз. */
    public Optional<ChannelPostDraft> createSquadMidweekDraft(boolean force) {
        List<SquadService.SquadRankEntry> top = squadService.getLeaderboard().stream()
                .filter(e -> e.memberCount() >= 2 && safeName(e.squad().getName()) != null)
                .limit(3).toList();
        if (top.isEmpty() || (!force && top.size() < 2)) return Optional.empty();
        String[] marks = {"🥇", "🥈", "🥉"};
        // Вид поста задан владельцем 04.12.2026 под ленту Telegram: первая строка - интрига с цифрой, отряды и игроки по строке на место, финиш по Москве
        // Живая подача (владелец 07.12.2026): в шапке интрига «гонка ещё не решена»
        StringBuilder sb = new StringBuilder("🏁 <b>Середина недели, а гонка ещё не решена: ");
        if (top.size() >= 2) {
            long gap = top.get(0).weeklyXp() - top.get(1).weeklyXp();
            sb.append("«").append(esc(safeName(top.get(1).squad().getName()))).append("» отстаёт от лидера на ").append(num(gap)).append(" XP!</b>\n\n");
        } else {
            sb.append("«").append(esc(safeName(top.get(0).squad().getName()))).append("» впереди с ").append(num(top.get(0).weeklyXp())).append(" XP!</b>\n\n");
        }
        // 01.01.2027 (владелец): подзаголовки жирным, места - цитатой, последняя строка жирная
        sb.append("<b>Отряды:</b>\n<blockquote>");
        for (int i = 0; i < top.size(); i++) {
            SquadService.SquadRankEntry e = top.get(i);
            sb.append(i > 0 ? "\n" : "").append(marks[i]).append(" «").append(esc(safeName(e.squad().getName()))).append("» - ").append(num(e.weeklyXp())).append(" XP · ")
              .append(e.memberCount()).append(" чел.");
        }
        sb.append("</blockquote>\n\n");
        // 26.10.2026: сюда влита «Гонка за Зал славы» - топ-3 игроков по XP на этот момент (при 10+ активных игроков или ручном запуске)
        List<AppUser> topPlayers = appUserRepository.findTop20ByRegistrationCompletedTrueAndWeeklyXpGreaterThanOrderByWeeklyXpDescTelegramIdAsc(0)
                .stream().limit(3).toList();
        if (!topPlayers.isEmpty() && (force || appUserRepository.countActiveThisWeek() >= MIN_ACTIVE_FOR_WEEK_POSTS)) {
            sb.append("<b>Игроки:</b>\n<blockquote>");
            for (int i = 0; i < topPlayers.size(); i++) {
                sb.append(i > 0 ? "\n" : "").append(marks[i]).append(" ").append(esc(publicNick(topPlayers.get(i).getNickname()))).append(" - ")
                  .append(num(topPlayers.get(i).getWeeklyXp())).append(" XP");
            }
            sb.append("</blockquote>\n\n");
        }
        // Сколько полных суток до финиша (понедельник 00:00 UTC = 03:00 МСК): в среду 4, в четверг 3 и т. д.
        LocalDateTime nowUtc = LocalDateTime.now(java.time.ZoneOffset.UTC);
        long daysLeft = Duration.between(nowUtc, nowUtc.toLocalDate().with(java.time.temporal.TemporalAdjusters.next(DayOfWeek.MONDAY)).atStartOfDay()).toDays();
        sb.append("🤩 ").append(daysLeft >= 1 ? "До финала ещё " + daysLeft + " " + plural((int) daysLeft, "день", "дня", "дней") : "До финала меньше суток")
          .append(": приз лучшему отряду <b>").append(num(seasonalEventService.squadPoolNow())).append(" EXC</b>, финиш в понедельник в 03:00 по Москве.");
        if (botUsername != null && !botUsername.isBlank()) {
            sb.append("\n\n<b>📲 Отряды в нашем боте 👉 <a href=\"https://t.me/").append(botUsername).append("?start=go_squads\">Отряды EGC</a></b>");
        }
        String vpnLine = vpnLine("ОБМЕНЯТЬ");
        if (!vpnLine.isEmpty()) sb.append("\n\n").append(vpnLine);
        return Optional.of(saveDraft(SQUAD_MIDWEEK, sb.toString(), null, SQUAD_MIDWEEK_BANNER));
    }

    /** Баннер «Отряды EGC» (01.01.2027, согласован владельцем) - для «Отрядов в цифрах» и «Итогов недели у отрядов». */
    private static final String SQUADS_BANNER = "resource:squads_egc_banner.jpg";

    /** «Итоги недели у отрядов»: создаётся в момент выплаты приза (понедельник 00:00 UTC, до сброса недельных очков), публикуется после согласования. */
    @EventListener
    public void onSquadPrize(SquadPrizeEvent e) {
        try {
            if (!settings(SQUAD_RESULTS).enabled()) return;
            createSquadResultsDraft(e.getSquad(), e.getTotalWeeklyXp(), e.getMembers().size(), e.getPrizePerMember(), e.getPoolExc());
        } catch (Exception ex) {
            log.error("[ChannelContent] Failed to create squad results draft", ex);
        }
    }

    private Optional<ChannelPostDraft> createSquadResultsDraft(Squad winner, long winnerXp, int winnersCount, long prizePerMember, long poolExc) {
        // Вид поста согласован владельцем 07.12.2026 (живая подача): в шапке победитель и приз, серебро и бронза одной строкой, пояснение «что такое отряд», приглашение без вопроса
        String winnerName = safeName(winner.getName());
        StringBuilder sb = new StringBuilder("⚔️ <b>");
        sb.append(winnerName != null ? "«" + esc(winnerName) + "» разнесли всех" : "Победил отряд без публичного названия")
          .append(": ").append(num(winnerXp)).append(" XP и приз ").append(num(poolExc)).append(" EXC!</b>\n\n");
        List<SquadService.SquadRankEntry> rest = squadService.getLeaderboard().stream()
                .filter(x -> !x.squad().getId().equals(winner.getId()) && safeName(x.squad().getName()) != null).limit(2).toList();
        if (rest.size() >= 2) {
            sb.append("Серебро у «").append(esc(safeName(rest.get(0).squad().getName()))).append("» (").append(num(rest.get(0).weeklyXp()))
              .append(" XP), бронза у «").append(esc(safeName(rest.get(1).squad().getName()))).append("» (").append(num(rest.get(1).weeklyXp())).append(" XP).\n\n");
        } else if (rest.size() == 1) {
            sb.append("Серебро у «").append(esc(safeName(rest.get(0).squad().getName()))).append("» (").append(num(rest.get(0).weeklyXp())).append(" XP).\n\n");
        }
        sb.append("Приз поделили ").append(winnersCount).append(" ")
          .append(plural(winnersCount, "лучший участник", "лучших участника", "лучших участников")).append(" отряда, каждому по <b>")
          .append(num(prizePerMember)).append(" EXC</b>. Деньги уже у победителей.\n\n");
        sb.append("Отряд - это команда до 50 игроков: вместе выполняете квесты в CS2, PUBG PC, Brawl Stars, Clash Royale и других играх, XP всех складывается.\n\n");
        sb.append("Новая неделя началась, таблица пустая. Собери свой отряд и поборись за приз.");
        if (botUsername != null && !botUsername.isBlank()) {
            sb.append("\n\n⚔️ Собери свой отряд в боте: <a href=\"https://t.me/").append(botUsername).append("\">НАЧАТЬ ИГРАТЬ</a>");
        }
        return Optional.of(saveDraft(SQUAD_RESULTS, sb.toString(), null, SQUADS_BANNER));
    }

    /** «Отряды в цифрах»: сколько отрядов и игроков в них, новые за неделю, самый большой отряд. Автопост - только если отрядов не меньше порога. */
    public Optional<ChannelPostDraft> createSquadStatsDraft(boolean force) {
        List<Squad> active = squadRepository.findAllByStatus("ACTIVE");
        if (active.isEmpty() || (!force && active.size() < MIN_SQUADS_FOR_STATS)) {
            log.info("[ChannelContent] SQUAD_STATS skipped: {} active squads", active.size());
            return Optional.empty();
        }
        long members = 0;
        Squad biggest = null;
        long biggestCount = 0;
        for (Squad sq : active) {
            long c = squadService.memberCount(sq);
            members += c;
            if (c > biggestCount && safeName(sq.getName()) != null) { biggest = sq; biggestCount = c; }
        }
        LocalDateTime weekAgo = LocalDateTime.now().minusDays(7);
        long fresh = active.stream().filter(sq -> sq.getCreatedAt() != null && sq.getCreatedAt().isAfter(weekAgo)).count();
        // Живая подача (владелец 07.12.2026): шапка - сюжет с цифрами, один абзац про новые отряды и самый большой, приз недели и приглашение
        StringBuilder sb = new StringBuilder("👥 <b>").append(active.size()).append(" ").append(plural(active.size(), "отряд", "отряда", "отрядов"))
                .append(" и ").append(members).append(" ").append(plural((int) members, "игрок", "игрока", "игроков")).append(fresh > 0 ? ": клуб растёт на глазах</b>\n\n" : ": найди свой</b>\n\n");
        String freshPart = fresh > 0 ? "За неделю " + plural((int) fresh, "появился", "появилось", "появилось") + " " + fresh + " "
                + plural((int) fresh, "новый отряд", "новых отряда", "новых отрядов") : null;
        String bigPart = biggest != null ? "Самый большой сейчас «" + esc(safeName(biggest.getName())) + "», в нём " + biggestCount + " "
                + plural((int) biggestCount, "человек", "человека", "человек") : null;
        if (freshPart != null && bigPart != null) sb.append(freshPart).append(". ").append(bigPart).append(".\n\n");
        else if (freshPart != null) sb.append(freshPart).append(".\n\n");
        else if (bigPart != null) sb.append(bigPart).append(".\n\n");
        sb.append("Лучшая команда недели делит приз <b>").append(num(seasonalEventService.squadPoolNow())).append(" EXC</b>, найди место в сильном отряде или собери свой🔥");
        if (botUsername != null && !botUsername.isBlank()) {
            sb.append("\n\n<b>⚔️ Выбрать отряд 👉 <a href=\"https://t.me/").append(botUsername).append("\">@").append(botUsername).append("</a></b>");
        }
        return Optional.of(saveDraft(SQUAD_STATS, sb.toString(), null, SQUADS_BANNER));
    }

    // ───────────────────────── турниры ─────────────────────────

    private static final DateTimeFormatter TOURNEY_FMT = DateTimeFormatter.ofPattern("dd.MM HH:mm");

    private boolean tourneyDrafted(String type, Long tournamentId) {
        String key = "T:" + tournamentId;
        return draftRepository.findAllByType(type).stream().anyMatch(d -> key.equals(d.getMeta()));
    }

    private String tourneyLink() {
        if (botUsername == null || botUsername.isBlank()) return "";
        return "\n\n🎮 Все турниры в нашем боте: <a href=\"https://t.me/" + botUsername + "\">@" + botUsername + "</a>";
    }

    private static String prizeRule() {
        return "1 место забирает 60% фонда, места со 2 по 10 делят остальное.";
    }

    /** Раз в 10 минут: за 24 ч до старта регистрации - «скоро закроется», за 24 ч до финиша - «финишная прямая». По одному посту на турнир и тип. */
    @Scheduled(fixedDelay = 600_000, initialDelay = 150_000)
    public void tournamentTick() {
        LocalDateTime now = LocalDateTime.now();
        try {
            if (settings(TOURNEY_REG_CLOSING).enabled()) {
                for (Tournament t : tournamentRepository.findAllByStatusOrderByCreatedAtDesc(Tournament.Status.REGISTRATION)) {
                    LocalDateTime start = t.getStartDate();
                    if (start == null || !t.isRegistrationOpen()) continue;
                    if (now.isBefore(start.minusHours(TOURNEY_REMIND_HOURS)) || !now.isBefore(start)) continue;
                    LocalDateTime opened = t.getRegistrationOpenDate() != null ? t.getRegistrationOpenDate() : t.getCreatedAt();
                    // регистрация открылась уже внутри последних 24 ч - «скоро закроется» дублировало бы свежий анонс
                    if (opened != null && opened.isAfter(start.minusHours(TOURNEY_REMIND_HOURS))) continue;
                    if (tourneyDrafted(TOURNEY_REG_CLOSING, t.getId())) continue;
                    createRegClosingDraft(t);
                }
            }
            if (settings(TOURNEY_ACTIVE).enabled()) {
                for (Tournament t : tournamentRepository.findAllByStatusOrderByCreatedAtDesc(Tournament.Status.ACTIVE)) {
                    LocalDateTime end = t.getEndDate();
                    if (end == null || t.getStartDate() == null) continue;
                    if (now.isBefore(end.minusHours(TOURNEY_REMIND_HOURS)) || !now.isBefore(end)) continue;
                    if (t.getStartDate().isAfter(end.minusHours(TOURNEY_REMIND_HOURS))) continue; // турнир короче суток
                    if (tourneyDrafted(TOURNEY_ACTIVE, t.getId())) continue;
                    createActiveDraft(t);
                }
            }
        } catch (Exception e) {
            log.error("[ChannelContent] tournamentTick failed", e);
        }
    }

    private void createRegClosingDraft(Tournament t) {
        long count = tournamentService.entryCount(t);
        long hoursLeft = Math.max(1, Duration.between(LocalDateTime.now(), t.getStartDate()).toHours());
        // Живая подача (владелец 07.12.2026)
        StringBuilder sb = new StringBuilder("⏰ <b>Турнир «" + esc(t.getName()) + "»: записаться можно ещё около " + hoursLeft + " ч</b>\n\n");
        sb.append("Старт <b>").append(t.getStartDate().format(TOURNEY_FMT)).append(" UTC</b>");
        if (t.getGameName() != null && !t.getGameName().isBlank()) sb.append(", игра: <b>").append(esc(t.getGameName())).append("</b>");
        sb.append(". Взнос <b>").append(num(t.getEntryFeeExc())).append(" EXC</b>, уже записалось <b>").append(count).append("</b>, призовой фонд <b>")
          .append(num(t.getPrizePoolExc())).append(" EXC</b> 🔥\n\n");
        if (t.getMinParticipants() != null) {
            long need = t.getMinParticipants() - count;
            if (need > 0) sb.append("До минимума не хватает <b>").append(need).append("</b> ").append(plural((int) need, "участника", "участников", "участников"))
                    .append(": если не наберётся, турнир отменится, а взносы вернутся каждому.\n");
            else sb.append("Минимум участников уже набран, турнир состоится.\n");
        }
        sb.append(prizeRule());
        if (botUsername != null && !botUsername.isBlank()) {
            sb.append("\n\n⚔️ Записаться ➡️ <a href=\"https://t.me/").append(botUsername).append("?start=go_tournament\">@").append(botUsername).append("</a>");
        }
        saveDraft(TOURNEY_REG_CLOSING, sb.toString(), "T:" + t.getId(), t.getPhotoFileId());
    }

    private void createActiveDraft(Tournament t) {
        List<TournamentEntry> entries = tournamentService.getLeaderboard(t);
        long hoursLeft = Math.max(1, Duration.between(LocalDateTime.now(), t.getEndDate()).toHours());
        // Живая подача (владелец 07.12.2026)
        StringBuilder sb = new StringBuilder("📊 <b>Турнир «" + esc(t.getName()) + "»: финишная прямая, до финиша около " + hoursLeft + " ч</b>\n\n");
        sb.append("Участников <b>").append(entries.size()).append("</b>, призовой фонд <b>").append(num(t.getPrizePoolExc()))
          .append(" EXC</b> 🔥 Финиш <b>").append(t.getEndDate().format(TOURNEY_FMT)).append(" UTC</b>.\n\n");
        if (t.getScoringType().isTrophyRace()) {
            sb.append("Побеждает тот, кто нарастил больше трофеев: стартовые значения зафиксированы, итоги подведём сразу после финиша.\n\n");
        } else {
            record Row(String nick, long score) {}
            List<Row> rows = new ArrayList<>();
            for (TournamentEntry e : entries) {
                if (e.isDisqualified() || e.getUser() == null) continue;
                long score = tournamentService.questScoreDuring(t, e.getUser());
                if (score > 0 && e.getUser().getNickname() != null) rows.add(new Row(e.getUser().getNickname(), score));
            }
            rows.sort(Comparator.comparingLong(Row::score).reversed());
            if (rows.isEmpty()) {
                sb.append("Пока никто не открыл счёт, самое время начать.\n\n");
            } else {
                sb.append("Сейчас впереди:\n");
                String[] marks = {"🥇", "🥈", "🥉", "4️⃣", "5️⃣"};
                for (int i = 0; i < Math.min(5, rows.size()); i++) {
                    sb.append(marks[i]).append(" ").append(esc(rows.get(i).nick())).append(", <b>").append(rows.get(i).score()).append("</b> ")
                      .append(plural((int) rows.get(i).score(), "квест", "квеста", "квестов")).append("\n");
                }
                sb.append("\n");
            }
        }
        sb.append(prizeRule());
        if (botUsername != null && !botUsername.isBlank()) {
            sb.append("\n\n⚔️ К турниру ➡️ <a href=\"https://t.me/").append(botUsername).append("?start=go_tournament\">@").append(botUsername).append("</a>");
        }
        saveDraft(TOURNEY_ACTIVE, sb.toString(), "T:" + t.getId(), t.getPhotoFileId());
    }

    /** Турнир отменён из-за недобора участников: пост про возврат взносов (прозрачность вместо тишины). */
    @EventListener
    public void onTournamentCancelled(TournamentCancelledEvent e) {
        try {
            if (!settings(TOURNEY_CANCELLED).enabled()) return;
            Tournament t = e.getTournament();
            if (tourneyDrafted(TOURNEY_CANCELLED, t.getId())) return;
            int refunded = e.getRefundedEntries().size();
            // Живая подача (владелец 07.12.2026)
            StringBuilder sb = new StringBuilder("🚫 <b>Турнир «" + esc(t.getName()) + "» не состоялся: не хватило участников</b>\n\n");
            if (t.getMinParticipants() != null) sb.append("Нужно было ").append(t.getMinParticipants()).append(", записалось ").append(refunded).append(". ");
            sb.append("Взносы по ").append(num(t.getEntryFeeExc())).append(" EXC вернули всем полностью, никто ничего не потерял 🤝\n\n");
            sb.append("Следующий турнир объявим отдельно, следите за каналом.");
            saveDraft(TOURNEY_CANCELLED, sb.toString(), "T:" + t.getId(), t.getPhotoFileId());
        } catch (Exception ex) {
            log.error("[ChannelContent] Failed to create cancelled-tournament draft", ex);
        }
    }

    // ───────────────────────── вывод и пруфы ─────────────────────────

    /** Меньше выплат за период - сводку не публикуем (слабые цифры вредят доверию): сначала расширяем период с 14 до 30 дней. */
    private static final int MIN_PAYOUTS_FOR_SUMMARY = 5;
    private static final long[] COUNT_MILESTONES = {10, 25, 50, 100, 250, 500, 1000, 2500, 5000, 10000};
    private static final long[] RUB_MILESTONES = {10_000, 25_000, 50_000, 100_000, 250_000, 500_000, 1_000_000, 2_500_000, 5_000_000, 10_000_000};

    /** Чат игроков клуба (тот же, что COMMUNITY_CHAT_URL в боте). */
    private static final String PLAYERS_CHAT_URL = "https://t.me/exgamingchat";

    private String payoutsLink() {
        return payoutsLink("Как вывести в нашем боте:");
    }

    private String payoutsLink(String lead) {
        if (botUsername == null || botUsername.isBlank()) return "";
        return "\n\n💸 " + lead + " <a href=\"https://t.me/" + botUsername + "\">@" + botUsername + "</a>";
    }

    /** Баннер «Выплаты EGC» (02.01.2027, согласован владельцем): Экси с телефоном, из которого летят рубли. */
    private static final String PAYOUTS_BANNER = "resource:payouts_egc_banner.jpg";

    /** «Пруф от Экси»: сводка выплат за 2 недели (при малом числе - за месяц), без имён игроков, только цифры; скорость выплаты - если данных достаточно и она честная. */
    public Optional<ChannelPostDraft> createWithdrawSummaryDraft(boolean force) {
        LocalDateTime now = LocalDateTime.now();
        int days = 14;
        List<RewardRequest> reqs = rewardRequestRepository.findApprovedWithdrawalsSince(now.minusDays(days));
        if (reqs.size() < MIN_PAYOUTS_FOR_SUMMARY) {
            days = 30;
            reqs = rewardRequestRepository.findApprovedWithdrawalsSince(now.minusDays(days));
        }
        if (reqs.isEmpty() || (!force && reqs.size() < MIN_PAYOUTS_FOR_SUMMARY)) {
            log.info("[ChannelContent] WITHDRAW_SUMMARY skipped: {} payouts in {} days", reqs.size(), days);
            return Optional.empty();
        }
        RewardService.WithdrawalPeriodStats st = rewardService.withdrawalStatsSince(now.minusDays(days));
        long players = rewardRequestRepository.countDistinctWithdrawalUsersSince(now.minusDays(days));
        String period = days == 14 ? "две недели" : "месяц";
        // Живая подача (владелец 07.12.2026): шапка - сколько забрали деньгами, один абзац с разбивкой, скорость и открытость, чат и вывод
        long rubTotal = st.totalRub() + st.totalTonRub();
        StringBuilder sb = new StringBuilder("💸 <b>");
        if (rubTotal > 0) sb.append(num(rubTotal)).append(" ₽ за ").append(period).append(": столько наши игроки забрали деньгами");
        else sb.append("За ").append(period).append(" игроки вывели ").append(num(st.totalExc())).append(" EXC");
        sb.append("</b>\n\n");
        sb.append(st.count()).append(" ").append(plural((int) st.count(), "выплата", "выплаты", "выплат")).append(", ")
          .append(players).append(" ").append(plural((int) players, "человек", "человека", "человек")).append(".");
        List<String> parts = new java.util.ArrayList<>();
        if (st.totalRub() > 0) parts.add("рублями " + num(st.totalRub()) + " ₽");
        if (st.totalTonRub() > 0) parts.add("в GRAM около " + num(st.totalTonRub()) + " ₽");
        if (st.totalStars() > 0) parts.add("звёздами Telegram " + num(st.totalStars()) + " ⭐");
        if (!parts.isEmpty()) {
            String joined = String.join(", ", parts);
            sb.append(" ").append(Character.toUpperCase(joined.charAt(0))).append(joined.substring(1)).append(".");
        }
        sb.append("\n\n");
        List<Long> minutes = reqs.stream().filter(r -> r.getPaidAt() != null && r.getCreatedAt() != null)
                .map(r -> Duration.between(r.getCreatedAt(), r.getPaidAt()).toMinutes()).sorted().toList();
        boolean speedShown = false;
        if (minutes.size() >= 5) {
            long median = minutes.get(minutes.size() / 2);
            if (median <= 24 * 60) {
                sb.append("Заявка обрабатывается в среднем ").append(median < 60 ? "меньше часа" : "около " + Math.round(median / 60.0) + " ч")
                  .append(", чеки выкладываем в канале выплат, всё открыто.\n");
                speedShown = true;
            }
        }
        if (!speedShown) sb.append("Чеки выкладываем в канале выплат, всё открыто.\n");
        sb.append("\n💬 Хочешь поговорить с теми, кто уже выводил? Заходи в <a href=\"").append(PLAYERS_CHAT_URL).append("\">наш чат</a>.\n");
        String link = payoutsLink("Свой вывод можно оформить в боте:").stripLeading();
        if (!link.isEmpty()) sb.append(link).append("\n");
        sb.append("\nЕсли заработал конечно))");
        return Optional.of(saveDraft(WITHDRAW_SUMMARY, sb.toString(), null, PAYOUTS_BANNER));
    }

    /** «Как вывести EXC»: один утверждённый владельцем текст (06.10.2026), путь «Кошелёк → Баланс → 💸 Вывести EXC» сверен с ботом (sendBalance), плюс абзац про магазин наград. */
    public Optional<ChannelPostDraft> createWithdrawHowToDraft() {
        // Вид поста согласован владельцем 07.12.2026 под ленту Telegram: шапка с конкретикой (3 способа вывода), путь по текущему боту, без вопроса в конце
        String text = "💸 <b>Накопил EXC? Забирай рублями по СБП, в GRAM или звёздами Telegram</b>\n\n"
                + "Три шага, заявку обработаем за 24 часа:\n\n"
                + "1️⃣ Открой бота, зайди в «💰 Кошелёк» и нажми «💸 Вывести EXC».\n"
                + "2️⃣ Выбери способ: рубли по СБП, GRAM (TON) или звёзды Telegram.\n"
                + "3️⃣ Введи сумму и подтверди заявку.\n\n"
                + "Минимум для вывода 5 000 EXC, лимит в месяц зависит от твоего ранга.\n\n"
                + "🛍️ EXC можно и не выводить: в «🛍️ Магазин» есть гемы, пропуски и другая валюта для твоей игры.";
        if (botUsername != null && !botUsername.isBlank()) {
            text += "\n\n💸 Вывести в боте ➡️ <a href=\"https://t.me/" + botUsername + "\">@" + botUsername + "</a>";
        }
        return Optional.of(saveDraft(WITHDRAW_HOWTO, text, null, WITHDRAW_HOWTO_BANNER));
    }

    /** Проверка вех раз в 10 минут: при пересечении круглого порога числа выплат или суммы - пост «веха». Первый запуск только запоминает пороги (без залпа по накопленному). */
    @Scheduled(fixedDelay = 600_000, initialDelay = 180_000)
    public void milestoneTick() {
        try {
            if (!settings(WITHDRAW_MILESTONE).enabled()) return;
            RewardService.WithdrawalPeriodStats all = rewardService.withdrawalStatsSince(LocalDateTime.of(2020, 1, 1, 0, 0));
            long count = all.count();
            long rub = all.totalRub() + all.totalTonRub();
            long crossedCount = highest(COUNT_MILESTONES, count);
            long crossedRub = highest(RUB_MILESTONES, rub);
            String lastCount = get("cc.wmil.count");
            String lastRub = get("cc.wmil.rub");
            if (lastCount == null || lastRub == null) {
                put("cc.wmil.count", String.valueOf(crossedCount));
                put("cc.wmil.rub", String.valueOf(crossedRub));
                return;
            }
            boolean countUp = crossedCount > parseLong(lastCount);
            boolean rubUp = crossedRub > parseLong(lastRub);
            if (!countUp && !rubUp) return;
            if (countUp) put("cc.wmil.count", String.valueOf(crossedCount));
            if (rubUp) put("cc.wmil.rub", String.valueOf(crossedRub));
            // Один пост на обе вехи (владелец, 04.10): заголовок по числу выплат, если пересечено оно, иначе по сумме; в тексте обе цифры
            StringBuilder sb = new StringBuilder();
            // Живая подача (владелец 07.12.2026)
            if (countUp) {
                sb.append("🏁 <b>Выплата №").append(crossedCount).append(": столько заявок клуб уже оплатил</b>\n\n");
                if (crossedRub > 0) sb.append("Рублями и в GRAM игроки получили более <b>").append(num(crossedRub)).append(" ₽</b>. ");
                sb.append("Чеки выкладываем в канале выплат.\n\n");
                sb.append("Спасибо всем, кто играет и закрывает квесты: без вас этих цифр не было бы.\n\n");
            } else {
                sb.append("💸 <b>Больше ").append(num(crossedRub)).append(" ₽ выплачено игрокам</b>\n\n");
                sb.append("Столько игроки клуба вывели рублями и в GRAM, всего заявок: ").append(count).append(". Чеки выкладываем в канале выплат.\n\n");
                sb.append("Каждая заявка обрабатывается в течение 24 часов.\n\n");
            }
            String link = payoutsLink().stripLeading();
            if (!link.isEmpty()) sb.append(link).append("\n\n");
            while (sb.length() > 0 && Character.isWhitespace(sb.charAt(sb.length() - 1))) sb.setLength(sb.length() - 1);
            saveDraft(WITHDRAW_MILESTONE, sb.toString(), (countUp ? "M:C" + crossedCount : "") + (rubUp ? (countUp ? "|" : "") + "M:R" + crossedRub : ""));
        } catch (Exception e) {
            log.error("[ChannelContent] milestoneTick failed", e);
        }
    }

    private static long highest(long[] steps, long value) {
        long best = 0;
        for (long st : steps) if (value >= st) best = st;
        return best;
    }

    private static long parseLong(String v) {
        try { return v == null ? 0 : Long.parseLong(v.trim()); } catch (NumberFormatException e) { return 0; }
    }

    /** Пруф по одной выплате (текст без ника игрока, чек - как картинка); публикуется в канал выплат после согласования. false - тип выключен или уже создан. */
    public boolean createProofDraft(Long requestId, String text, String receiptFileId) {
        return createProofDraftWithKey("W:" + requestId, text, receiptFileId);
    }

    /** Пруф по выданному донату (заявка GemPurchaseRequest): тот же тип черновика и тот же канал, что у выплат, но свой ключ «G:» - номера заявок на донат не совпадают с номерами заявок на вывод. */
    public boolean createGemProofDraft(Long gemRequestId, String text, String receiptFileId) {
        return createProofDraftWithKey("G:" + gemRequestId, text, receiptFileId);
    }

    private boolean createProofDraftWithKey(String key, String text, String receiptFileId) {
        if (!settings(WITHDRAW_PROOF).enabled()) return false;
        if (draftRepository.findAllByType(WITHDRAW_PROOF).stream().anyMatch(d -> key.equals(d.getMeta()))) return false;
        saveDraft(WITHDRAW_PROOF, text, key, receiptFileId);
        return true;
    }


    // ───────────────────────── рейтинг и Зал славы ─────────────────────────

    /** Ник игрока для публичного поста: без @username, ссылок и брани; без публичного ника - нейтральная подпись. */
    public static String publicNick(String nickname) {
        String n = safeName(nickname);
        return n != null ? n : "игрок без публичного ника";
    }

    /** Топ-3 недели из последнего HallOfFameEvent: LeagueWeekEvent приходит следом (UserService.resetWeeklyXp) и дополняет этот же черновик блоком лиг. */
    private volatile List<HallOfFameEvent.HallEntry> lastHallTop3 = List.of();

    /** «Итоги недели: игроки» (26.10.2026): топ-3 недели по XP (ник без @) и, если за неделю опыт набрали 10+ игроков, расклад по лигам и сумма призов.
     *  Черновик создаётся в момент сброса недели (понедельник 00:00 UTC), когда призы лиг уже выплачены; на согласование уходит в 09:00 UTC. Баннер подставляет бот. */
    @EventListener
    public void onHallOfFame(HallOfFameEvent e) {
        try {
            lastHallTop3 = e.getTop3();
            if (!settings(HALL_OF_FAME).enabled() || e.getTop3().isEmpty()) return;
            saveDraft(HALL_OF_FAME, hallOfFameText(e.getTop3(), null), null);
        } catch (Exception ex) {
            log.error("[ChannelContent] Failed to create hall of fame draft", ex);
        }
    }

    /** Ник призёра в посте «Итоги недели»: со ссылкой на личку в Telegram (21.12.2026, владелец), если у игрока есть публичный username; без него - просто ник. */
    private static String hallNick(HallOfFameEvent.HallEntry en) {
        String nick = esc(publicNick(en.nickname()));
        String u = en.username();
        if (u == null || !u.matches("[A-Za-z0-9_]{4,32}")) return nick;
        return "<a href=\"https://t.me/" + u + "\">" + nick + "</a>";
    }

    private String hallOfFameText(List<HallOfFameEvent.HallEntry> top3, LeagueWeekEvent leagues) {
        // Вид поста согласован владельцем 07.12.2026 (живая подача): в шапке сюжет с чемпионом, следом тройка, лиги одной строкой, приглашение без вопроса
        StringBuilder sb = new StringBuilder();
        HallOfFameEvent.HallEntry champion = top3.stream().filter(en -> en.rank() == 1).findFirst().orElse(top3.get(0));
        sb.append("🏆 <b>").append(hallNick(champion)).append("</b> вынес всех за неделю: <b>").append(num(champion.weeklyXp()))
          .append(" XP</b> и звание чемпиона клуба!\n\n");
        List<HallOfFameEvent.HallEntry> rest = top3.stream().filter(en -> en != champion).toList();
        if (!rest.isEmpty()) {
            // 02.01.2027 (владелец): как остальные посты - подзаголовки жирным, списки цитатой
            sb.append("<b>Следом идут:</b>\n<blockquote>");
            for (HallOfFameEvent.HallEntry en : rest) {
                sb.append(en == rest.get(0) ? "" : "\n").append(en.rank() == 2 ? "🥈" : "🥉").append(" <b>").append(hallNick(en)).append("</b> - ").append(num(en.weeklyXp())).append(" XP");
            }
            sb.append("</blockquote>\n\n");
        }
        if (leagues != null) {
            sb.append("<b>Опыт набрали ").append(leagues.getActivePlayers()).append(" ")
              .append(plural(leagues.getActivePlayers(), "игрок", "игрока", "игроков")).append(":</b>\n");
            List<String> leagueLines = leagues.getRows().stream().filter(r -> r.players() > 0)
                    .map(r -> esc(r.displayName()) + " <b>" + r.players() + "</b>").toList();
            if (!leagueLines.isEmpty()) sb.append("<blockquote>").append(String.join("\n", leagueLines)).append("</blockquote>\n");
            sb.append("\n");
            if (leagues.getTotalPrize() > 0) sb.append("Лиги выплатили <b>").append(num(leagues.getTotalPrize())).append(" EXC</b> 🔥\n\n");
        }
        sb.append("Таблица уже обнулилась: целая неделя, чтобы отобрать корону у <b>").append(hallNick(champion)).append("</b>!");
        if (botUsername != null && !botUsername.isBlank()) {
            sb.append("\n\n<b>📲 Все квесты ждут в боте 👉 <a href=\"https://t.me/").append(botUsername).append("?start=go_quests\">ВЗЯТЬ КВЕСТ</a></b>");
        }
        return sb.toString();
    }

    /** «Гонка за Зал славы» (середина недели): топ-5 недели по нику, отставание второго от лидера и порог тройки. Автопост - только при достаточной активности. */
    public Optional<ChannelPostDraft> createWeeklyRaceDraft(boolean force) {
        long active = appUserRepository.countActiveThisWeek();
        List<AppUser> top = appUserRepository.findTop20ByRegistrationCompletedTrueAndWeeklyXpGreaterThanOrderByWeeklyXpDescTelegramIdAsc(0)
                .stream().limit(5).toList();
        if (top.isEmpty() || (!force && active < MIN_ACTIVE_FOR_WEEK_POSTS)) {
            log.info("[ChannelContent] WEEKLY_RACE skipped: {} active players", active);
            return Optional.empty();
        }
        String[] marks = {"🥇", "🥈", "🥉", "4️⃣", "5️⃣"};
        StringBuilder sb = new StringBuilder("🏁 <b>Гонка за Зал славы!</b>\n\n");
        sb.append("Опыт за неделю уже набрали <b>").append(active).append("</b> ").append(plural((int) active, "игрок", "игрока", "игроков")).append(", вот кто сейчас впереди👇\n\n");
        for (int i = 0; i < top.size(); i++) {
            sb.append(marks[i]).append(" <b>").append(esc(publicNick(top.get(i).getNickname()))).append("</b>: ").append(num(top.get(i).getWeeklyXp())).append(" XP\n");
        }
        sb.append("\n");
        if (top.size() >= 2) {
            long gap = top.get(0).getWeeklyXp() - top.get(1).getWeeklyXp();
            sb.append("До лидера второму месту не хватает <b>").append(num(gap)).append(" XP</b>, так что всё ещё может поменяться🤩\n");
        }
        if (top.size() >= 3) {
            sb.append("Чтобы попасть в тройку, нужно набрать больше <b>").append(num(top.get(2).getWeeklyXp())).append(" XP</b>.\n");
        }
        sb.append("Неделя закончится в понедельник в 00:00 UTC (03:00 по Москве).");
        // Текст согласован владельцем 18.10.2026 (он правил карточку вручную): без концовки-вопроса, последней строкой «🤩 Успей попасть в топ: @бот»
        if (botUsername != null && !botUsername.isBlank()) {
            sb.append("\n\n🤩 Успей попасть в топ: <a href=\"https://t.me/").append(botUsername).append("\">@").append(botUsername).append("</a>");
        }
        return Optional.of(saveDraft(WEEKLY_RACE, sb.toString(), null, WEEKLY_RACE_BANNER));
    }

    /** Блок лиг в «Итогах недели: игроки»: событие приходит сразу после HallOfFameEvent (UserService.resetWeeklyXp), поэтому дополняем ещё не отправленный
     *  черновик Зала славы. Меньше 10 активных игроков - остаётся один Зал славы. Отдельного поста «Лиги недели» больше нет. */
    @EventListener
    public void onLeagueWeek(LeagueWeekEvent e) {
        try {
            List<HallOfFameEvent.HallEntry> top3 = lastHallTop3;
            lastHallTop3 = List.of();
            if (!settings(HALL_OF_FAME).enabled() || top3.isEmpty()) return;
            if (e.getActivePlayers() < MIN_ACTIVE_FOR_WEEK_POSTS) {
                log.info("[ChannelContent] League block skipped: {} active players", e.getActivePlayers());
                return;
            }
            Optional<ChannelPostDraft> latest = draftRepository.findFirstByTypeOrderByIdDesc(HALL_OF_FAME);
            if (latest.isEmpty() || !ChannelPostDraft.PENDING.equals(latest.get().getStatus()) || latest.get().getCardSentAt() != null) return;
            ChannelPostDraft d = latest.get();
            String text = hallOfFameText(top3, e);
            d.setPostText(text.length() > 4000 ? text.substring(0, 4000) : text);
            draftRepository.save(d);
        } catch (Exception ex) {
            log.error("[ChannelContent] Failed to add leagues to hall of fame draft", ex);
        }
    }

    // ───────────────────────── магазин и EGC Pass ─────────────────────────

    private static String shortDescription(String d) {
        if (d == null) return "";
        String t = d.replaceAll("\\s+", " ").trim();
        if (t.length() <= 120) return t;
        int cut = t.lastIndexOf(' ', 120);
        return t.substring(0, cut > 60 ? cut : 120).trim() + "…";
    }

    private static boolean shopVisible(RewardItem it) {
        return it.isActive() && !it.isComingSoon() && !"Вывод".equals(it.getCategory()) && it.getTitle() != null;
    }

    /** «Новое в магазине»: позиции каталога, появившиеся после отметки воды (без повторов из прошлых постов). Первый автозапуск только ставит отметку. Фото позиции подставляется само. */
    public Optional<ChannelPostDraft> createShopNewDraft(boolean force) {
        LocalDateTime now = LocalDateTime.now();
        String wmRaw = get("cc.shopn.wm");
        LocalDateTime since;
        if (wmRaw == null) {
            if (!force) {
                put("cc.shopn.wm", now.toString());
                log.info("[ChannelContent] SHOP_NEW watermark initialised, no post on first auto run");
                return Optional.empty();
            }
            since = now.minusDays(3);
        } else {
            try { since = LocalDateTime.parse(wmRaw); } catch (Exception e) { since = now.minusDays(3); }
        }
        Set<Long> already = new HashSet<>();
        for (ChannelPostDraft d : draftRepository.findAllByType(SHOP_NEW)) {
            if (d.getMeta() == null) continue;
            for (String id : d.getMeta().split(",")) {
                try { already.add(Long.parseLong(id.trim())); } catch (NumberFormatException ignored) { }
            }
        }
        final LocalDateTime from = since;
        List<RewardItem> fresh = rewardItemRepository.findAll().stream()
                .filter(ChannelContentService::shopVisible)
                .filter(it -> it.getCreatedAt() != null && !it.getCreatedAt().isBefore(from))
                .filter(it -> !already.contains(it.getId()))
                .sorted(Comparator.comparingLong(RewardItem::getPriceCoins))
                .toList();
        put("cc.shopn.wm", now.toString());
        if (fresh.isEmpty()) return Optional.empty();

        StringBuilder sb = new StringBuilder("🛍 <b>Новинки в магазине!</b>\n\n");
        sb.append(fresh.size() == 1 ? "В магазине появилась новая награда, глянь 👀\n\n" : "В магазине появились новые награды, глянь 👀\n\n");
        int shown = 0;
        for (RewardItem it : fresh) {
            if (shown++ >= MAX_SHOP_ITEMS_IN_POST) break;
            sb.append("• <b>").append(esc(it.getTitle())).append("</b> - ").append(num(it.getPriceCoins())).append(" EXC\n");
            String desc = shortDescription(it.getDescription());
            if (!desc.isEmpty()) sb.append("  ").append(esc(desc)).append("\n");
            sb.append("\n");
        }
        if (fresh.size() > MAX_SHOP_ITEMS_IN_POST) sb.append("И ещё в запасе: ").append(fresh.size() - MAX_SHOP_ITEMS_IN_POST).append("\n\n");
        String link = botLink().stripLeading();
        if (!link.isEmpty()) sb.append(link).append("\n\n");
        sb.append(ending(fresh.size(), "Что заберёшь первым?", "Ставь 🛍, если присмотрел награду", "Все позиции уже в магазине бота, залетай"));
        String meta = fresh.stream().map(it -> String.valueOf(it.getId())).collect(Collectors.joining(","));
        String photo = fresh.stream().map(RewardItem::getPhotoFileId).filter(f -> f != null && !f.isBlank()).findFirst().orElse(null);
        return Optional.of(saveDraft(SHOP_NEW, sb.toString(), meta, photo));
    }

    /** «Популярное в магазине»: топ-3 позиции каталога по числу заказов за 14 дней, без имён игроков. Автопост - только при достаточном числе заказов. */
    public Optional<ChannelPostDraft> createShopPopularDraft(boolean force) {
        List<Object[]> rows = rewardRequestRepository.countShopOrdersByItemSince(LocalDateTime.now().minusDays(14));
        long total = 0;
        for (Object[] r : rows) total += ((Number) r[1]).longValue();
        if (rows.isEmpty() || (!force && total < MIN_SHOP_ORDERS)) {
            log.info("[ChannelContent] SHOP_POPULAR skipped: {} orders", total);
            return Optional.empty();
        }
        String[] marks = {"🥇", "🥈", "🥉"};
        StringBuilder sb = new StringBuilder("🔥 <b>Популярное в магазине!</b>\n\nВот что чаще всего заказывали за две недели:\n\n");
        int n = 0;
        String photo = null;
        long topCount = 0;
        for (Object[] r : rows) {
            if (n >= 3) break;
            RewardItem it = rewardItemRepository.findById(((Number) r[0]).longValue()).orElse(null);
            if (it == null || it.getTitle() == null) continue;
            long cnt = ((Number) r[1]).longValue();
            if (n == 0) { photo = it.getPhotoFileId(); topCount = cnt; }
            sb.append(marks[n]).append(" <b>").append(esc(it.getTitle())).append("</b> - ").append(cnt).append(" ")
              .append(plural((int) cnt, "заказ", "заказа", "заказов")).append(", ").append(num(it.getPriceCoins())).append(" EXC\n");
            n++;
        }
        if (n == 0) return Optional.empty();
        sb.append("\n");
        String link = botLink().stripLeading();
        if (!link.isEmpty()) sb.append(link).append("\n\n");
        sb.append(ending(topCount, "А что выберешь ты?", "Ставь 🔥, если уже пробовал", "Полный каталог в магазине бота, залетай"));
        return Optional.of(saveDraft(SHOP_POPULAR, sb.toString(), null, photo));
    }

    /** «EGC Pass: что даёт» (раз в 4 недели): один перк на пост по очереди. Факты сверены с sendEgcPassScreen/кодом; без цифр подписчиков и без обещаний заработка. */
    public Optional<ChannelPostDraft> createEgcPassDraft() {
        String[][] perks = {
                {"✨ <b>EGC Pass: больше EXC за квесты!</b>", "С EGC Pass за каждый квест начисляется на 10% больше EXC (бонус до 10 000 EXC в месяц) и на 5% больше XP."},
                {"🎁 <b>EGC Pass: сундук дня без реролла!</b>", "Подписчикам EGC Pass каждый день доступен бесплатный улучшенный сундук: призы в нём щедрее обычного, а докупать реролл за Stars не нужно."},
                {"⚡ <b>EGC Pass: приоритет на вывод!</b>", "Заявки подписчиков EGC Pass на вывод EXC обрабатываются в очереди первыми."},
                {"📂 <b>EGC Pass: третий слот квеста!</b>", "За EXC можно докупить второй слот квеста, а третий открывается только с EGC Pass: больше квестов одновременно, пока подписка активна."},
                {"📈 <b>EGC Pass: бусты и лимиты сильнее!</b>", "Купленный XP-буст у подписчиков даёт +40% XP вместо обычных +20%, а дневные лимиты выше: бустов до 5 в сутки, снятие кулдауна до 4."},
                {"🛡 <b>EGC Pass: бесплатная страховка!</b>", "Раз в месяц подписчикам EGC Pass доступна бесплатная страховка провала: если отчёт по квесту отклонят, его можно отправить повторно без штрафа."},
                {"🔥 <b>EGC Pass: бесплатное сохранение серии!</b>", "Если пропустил один день, подписчику EGC Pass серия входов не сгорает: бесплатное сохранение работает раз в месяц."},
                {"⚡ <b>EGC Pass: вывод за 12 часов!</b>", "Заявки подписчиков EGC Pass на вывод идут в очереди первыми и обрабатываются в течение 12 часов."},
                {"🤝 <b>EGC Pass: 12% с квестов друзей!</b>", "Подписчик EGC Pass получает с квестов приглашённых друзей 12% вместо обычных 10%."},
                {"💸 <b>EGC Pass: донат по закупочной цене!</b>", "Гемы для Brawl Stars, Clash Royale и Clash of Clans подписчики EGC Pass покупают по закупочной цене, без наценки клуба, а XP-бонус начисляется как за полную цену."},
        };
        int idx = draftRepository.findAllByType(EGCPASS_PERK).size() % perks.length;
        StringBuilder sb = new StringBuilder(perks[idx][0]).append("\n\n").append(perks[idx][1]).append("\n\n");
        sb.append("Ещё в EGC Pass: значок в профиле и другие перки, полный список в боте.\n");
        sb.append("Стоимость: <b>").append(EGC_PASS_STARS).append(" ⭐ на 30 дней</b>, продлевается автоматически, отменить можно в настройках платежей Telegram.");
        sb.append(botLink());
        return Optional.of(saveDraft(EGCPASS_PERK, sb.toString(), null));
    }

    /** «Предметы клуба» (раз в 4 недели): что можно купить за EXC и сколько это стоит; цены берутся из SinkShopService, чтобы не устаревали. */
    public Optional<ChannelPostDraft> createShopItemsDraft() {
        // Вид поста согласован владельцем 07.12.2026: живая подача через ситуации игрока, а не список функций; цены из SinkShopService
        StringBuilder sb = new StringBuilder("🧰 <b>Застрял в кулдауне или не хватает слотов? Твои EXC умеют больше, чем кажется</b>\n\n");
        sb.append("Хочешь прокачаться быстрее? XP-буст +20% на сутки стоит ").append(num(SinkShopService.PRICE_XP_BOOST_24H))
          .append(" EXC. Чтобы и опыт, и награды росли разом, есть двойной буст за ").append(num(SinkShopService.PRICE_DOUBLE_BOOST_24H))
          .append(" EXC. А если нужны только монеты, EXC-буст +20% на 24 часа тоже за ").append(num(SinkShopService.PRICE_EXC_BOOST_24H)).append(" EXC.\n\n");
        sb.append("Квест ждёт, а кулдаун не пускает? Сними его за ").append(num(SinkShopService.PRICE_COOLDOWN_REMOVAL)).append(" EXC и бери следующий сразу.\n\n");
        sb.append("Не хватает места под ещё один квест? +1 слот на 48 часов за ").append(num(SinkShopService.PRICE_EXTRA_SLOT)).append(" EXC (третий слот открывает EGC Pass).\n\n");
        sb.append("Боишься, что не получится с первого раза? Страховка повторной попытки за ").append(num(SinkShopService.PRICE_INSURANCE)).append(" EXC даст второй шанс.\n\n");
        sb.append("Всё это в магазине бота.");
        String vpnLine = vpnLine();
        if (!vpnLine.isEmpty()) sb.append("\n\n").append(vpnLine);
        if (botUsername != null && !botUsername.isBlank()) {
            sb.append("\n\n🧰 Выбрать в боте ➡️ <a href=\"https://t.me/").append(botUsername).append("\">@").append(botUsername).append("</a>");
        }
        return Optional.of(saveDraft(SHOP_ITEMS, sb.toString(), null));
    }

    // ───────────────────────── рефералы ─────────────────────────

    // «Топ рефереров недели» отдельным постом больше не создаётся (26.10.2026): блок вошёл в «Топы недели» (referralWeekBlock). Призы по-прежнему выплачивает
    // UserService.rewardTopReferrers в понедельник 00:00 UTC, игрокам-призёрам приходит личное сообщение в боте.

    /** «Как работает реферальная система» (раз в 4 недели): две заготовки по очереди. Суммы и правила сверены с FAQ 2026-09-26 и с наградами в боте; при смене условий обновить. */
    public Optional<ChannelPostDraft> createReferralHowToDraft() {
        // Вид постов согласован владельцем 07.12.2026: живая подача, второй бонус - после 3 квестов и 3 дней в клубе (как в правилах бота), кнопка-ссылка вместо вопроса
        int idx = draftRepository.findAllByType(REFERRAL_HOWTO).size() % 2;
        StringBuilder sb = new StringBuilder();
        if (idx == 0) {
            sb.append("🤝 <b>Позови друга в клуб: вам обоим достанется по награде</b>\n\n");
            sb.append("Берёшь свою ссылку в боте, в «🤝 Друзья», и отправляешь другу.\n\n");
            sb.append("Он зашёл и подписался на канал? Ему сразу <b>500 EXC</b>, тебе <b>300 EXC</b>.\n\n");
            sb.append("А когда он выполнит 3 квеста и проведёт в клубе 3 дня, ему ещё <b>3 000 EXC</b>, а тебе <b>2 500 EXC</b>.\n\n");
            sb.append("Зови тех, кому игры правда интересны: так честнее и полезнее вам обоим.");
        } else {
            sb.append("💸 <b>Друг играет, а ты получаешь с этого процент</b>\n\n");
            sb.append("Пока приглашённый друг выполняет квесты, тебе идёт <b>10%</b> от его наград. Подписчикам EGC Pass достаётся <b>12%</b>.\n\n");
            sb.append("Друг пропал на 14 дней? Отчисления встают на паузу и сами возобновятся, когда он вернётся.\n\n");
            sb.append("А ещё каждую неделю пятёрка лучших рефереров делит призовой фонд <b>2 000 EXC</b>.");
        }
        if (botUsername != null && !botUsername.isBlank()) {
            sb.append("\n\n🤝 Взять ссылку ➡️ <a href=\"https://t.me/").append(botUsername).append("?start=go_referrals\">@").append(botUsername).append("</a>");
        }
        return Optional.of(saveDraft(REFERRAL_HOWTO, sb.toString(), null));
    }

    /** Баннер «Друзья EGC» (02.01.2027, согласован владельцем) - для «Рефералов в цифрах». */
    private static final String FRIENDS_BANNER = "resource:friends_egc_banner.jpg";

    /** «Рефералы в цифрах» (раз в 2 недели): сколько игроков пришло по приглашениям, сколько всего и какая доля уже выполнила квест. Только агрегаты; автопост - при 10+ новых за период. */
    public Optional<ChannelPostDraft> createReferralStatsDraft(boolean force) {
        long fresh = appUserRepository.countReferredNewUsersSince(LocalDateTime.now().minusDays(14));
        long total = appUserRepository.countAllReferredUsers();
        if (total == 0 || (!force && fresh < MIN_REFERRED_FOR_STATS)) {
            log.info("[ChannelContent] REFERRAL_STATS skipped: {} new referred", fresh);
            return Optional.empty();
        }
        long withQuest = appUserRepository.countReferredUsersWithAtLeastOneQuest();
        // Живая подача (владелец 07.12.2026): шапка - сюжет «друзья приводят друзей», один абзац с общим итогом, условия и приглашение
        StringBuilder sb = new StringBuilder("📈 <b>Друзья приводят друзей: за две недели по приглашениям ").append(plural((int) fresh, "пришёл", "пришли", "пришли")).append(" ")
                .append(fresh).append(" ").append(plural((int) fresh, "игрок", "игрока", "игроков")).append("</b>\n\n");
        sb.append("Всего по приглашениям в клуб пришло ").append(num(total)).append(" ").append(plural((int) Math.min(total, Integer.MAX_VALUE), "человек", "человека", "человек"))
          .append(", и ").append(num(withQuest)).append(" из них уже выполнили хотя бы один квест.\n\n");
        sb.append("Позови друга и получи +300 EXC сразу, +2 500 EXC после его 3 квестов и 10% с его наград, пока он играет.");
        if (botUsername != null && !botUsername.isBlank()) {
            sb.append("\n\n🤝 Взять ссылку ➡️ <a href=\"https://t.me/").append(botUsername).append("?start=go_referrals\">@").append(botUsername).append("</a>");
        }
        return Optional.of(saveDraft(REFERRAL_STATS, sb.toString(), null, FRIENDS_BANNER));
    }

    // ───────────────────────── вспомогательное ─────────────────────────

    /** Концовка чередуется (вопрос / реакция / обычная), как в остальных постах Экси. */
    private static String ending(long seed, String question, String reaction, String plain) {
        return switch ((int) (seed % 3)) {
            case 0 -> question;
            case 1 -> reaction;
            default -> plain;
        };
    }

    /** Пост «новые квесты по игре» после смены пачки: в канал уходит только после ✅ админа в карточке на согласование.
     *  Показывает до 6 квестов с самой высокой наградой; квесты, которые игрок уже взял, можно доделать. */
    public Optional<ChannelPostDraft> createQuestRotationDraft(String gameName, String packName, List<Quest> quests) {
        // 07.12.2026 (владелец): пост о смене пачки квестов убран из контент-плана - черновик не создаём (код оставлен ради возврата)
        if (!QUEST_ROTATION_POST_ENABLED) return Optional.empty();
        if (quests == null || quests.isEmpty()) return Optional.empty();
        List<Quest> sorted = new java.util.ArrayList<>(quests);
        sorted.sort((a, b) -> Long.compare(b.getRewardCoins(), a.getRewardCoins()));
        StringBuilder sb = new StringBuilder("🎮 <b>Новые квесты по ").append(esc(gameName)).append("!</b>\n\n");
        sb.append("В боте обновился набор квестов, теперь их <b>").append(quests.size()).append("</b> 🔥 Среди новых:\n\n");
        for (Quest q : sorted.subList(0, Math.min(6, sorted.size()))) {
            sb.append("• ").append(esc(q.getTitle())).append(" - ").append(num(q.getRewardCoins())).append(" EXC\n");
        }
        sb.append("\nКвесты, которые ты уже взял, можно спокойно доделать.");
        String link = botLink();
        if (!link.isBlank()) sb.append(link);
        sb.append("\n\nКакой возьмёшь первым?");
        return Optional.of(saveDraft(QUEST_ROTATION, sb.toString(), gameName + " / " + packName, questRotationBanner(gameName)));
    }

    /** Пост о смене пачки квестов в канал выключен решением владельца 07.12.2026; true вернёт прежнее поведение. */
    private static final boolean QUEST_ROTATION_POST_ENABLED = false;

    /** Баннер поста «новые квесты по игре» (смена пачки): картинка зашита в ресурсы бота, по одной на игру; для остальных игр поста без картинки. */
    private static String questRotationBanner(String gameName) {
        if (gameName == null) return null;
        return switch (gameName) {
            case "Brawl Stars" -> "resource:quest_pack_brawl_stars.jpg";
            case "Clash Royale" -> "resource:quest_pack_clash_royale.jpg";
            case "Clash of Clans" -> "resource:quest_pack_clash_of_clans.jpg";
            // 12.11.2026: остальные игры - их обложки из game-covers (отдельных баннеров «Новые квесты» нет); у Dota 2 обложки нет - пост без картинки
            case "CS2" -> "resource:game-covers/cs2.jpg";
            case "PUBG Mobile" -> "resource:game-covers/pubg-mobile.jpg";
            case "PUBG PC" -> "resource:game-covers/pubg-pc.jpg";
            default -> null;
        };
    }

    private String botLink() {
        if (botUsername == null || botUsername.isBlank()) return "";
        return "\n\n🎮 Все квесты ждут в боте: <a href=\"https://t.me/" + botUsername + "\">@" + botUsername + "</a>";
    }

    /** 22.11.2026 (текст одобрен владельцем): строка про VPN в конце поста «На что потратить EXC» и «Гонки недели». Только два типа, строка стоит
     *  отдельным абзацем; выключатель cc.vpnline.enabled=false в app_settings убирает её без деплоя. Пустая строка, если имя VPN-бота не задано. */
    private String vpnLine() {
        return vpnLine("@" + vpnBotUsername);
    }

    /** Та же строка, но с другим текстом ссылки (для «Гонки недели»: «ОБМЕНЯТЬ», 16.12.2026). */
    private String vpnLine(String linkText) {
        if (!vpnEnabled || vpnBotUsername == null || vpnBotUsername.isBlank()) return "";
        if ("false".equalsIgnoreCase(get(VPN_LINE_KEY))) return "";
        return "<b>🔐 Обменивай токены на VPN:</b> <a href=\"https://t.me/" + vpnBotUsername + "\">" + linkText + "</a>";
    }

    private static String num(long v) {
        return String.format(Locale.forLanguageTag("ru"), "%,d", v);
    }

    private static String plural(int n, String one, String few, String many) {
        int m100 = n % 100, m10 = n % 10;
        if (m100 >= 11 && m100 <= 19) return many;
        return switch (m10) { case 1 -> one; case 2, 3, 4 -> few; default -> many; };
    }

    private static String esc(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
