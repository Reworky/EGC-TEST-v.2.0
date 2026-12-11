package ru.gamebot.platform.domain.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;
import ru.gamebot.platform.domain.enums.BrawlVerifyType;
import ru.gamebot.platform.domain.enums.ClashRoyaleVerifyType;
import ru.gamebot.platform.domain.enums.ClashVerifyType;
import ru.gamebot.platform.domain.enums.Cs2VerifyType;
import ru.gamebot.platform.domain.enums.DotaVerifyType;
import ru.gamebot.platform.domain.enums.PubgVerifyType;
import ru.gamebot.platform.domain.enums.RewardDecayWindow;

@Getter
@Setter
@Entity
@Table(name = "quests")
public class Quest {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String title;

    @Column(nullable = false, length = 4000)
    private String description;

    /** Короткая подпись для кнопки в списке квестов — если задана, кнопка показывает её вместо
     * порядкового номера (см. sendQuestList в GamePlatformBot). Null — прежнее поведение (номер). */
    private String shortLabel;

    /** Редакторский "буст": если задано (см. QuestSeeder.setQuestHighlightNew), квест считается новым
     * до этого момента, даже если он был создан давно (например, чтобы привлечь внимание к квесту под
     * новую игровую механику) — НО, в отличие от старого bool-флага, всегда с истечением срока: помечать
     * квест новым навсегда, забыв снять флаг вручную, теперь невозможно (см. isEffectivelyNew). */
    private LocalDateTime highlightNewUntil;

    /** Окно доступности сезонного квеста (по МСК, 2026-10-21, Хэллоуин): вне окна квест не виден и не берётся. null - без ограничения. */
    private LocalDateTime availableFrom;
    private LocalDateTime availableUntil;

    /** Код сезонного события (SeasonalEventService): квест виден только пока событие с этим кодом включено; затраты на квесты события считаются по нему. null - обычный квест. */
    @Column(length = 64)
    private String eventCode;

    /** Показывать ли пометку 🆕 в списке квестов (см. sendQuestList в GamePlatformBot, QuestController
     * в мини-аппе) — квест создан в последние 7 дней ИЛИ ещё не истёк редакторский буст highlightNewUntil.
     * Оба пути гаснут сами по себе автоматически — введено 2026-09-14, обновлено 2026-09-17 (раньше
     * редакторский флаг был обычным bool без срока и мог провисеть бессрочно). */
    public boolean isEffectivelyNew() {
        LocalDateTime now = LocalDateTime.now();
        return (createdAt != null && createdAt.isAfter(now.minusDays(7)))
                || (highlightNewUntil != null && highlightNewUntil.isAfter(now));
    }

    private String gameName;
    private String category;
    private String platform;
    private String durationText;

    @Column(columnDefinition = "integer default 0")
    private int durationDays;

    /** Срок квеста в днях. У внешних партнёрских квестов (externalAutoApprove) срока нет: подтверждение сети приходит от нескольких дней до 50,
     *  поэтому они бессрочные (решение владельца 18.11.2026, действует и для будущих квестов, что бы ни записано в базе). 0 = без дедлайна у заявки.
     *  Поле в базе не меняется: доступ к полям через поля сущности, этот геттер на сохранение не влияет. */
    public int getDurationDays() {
        return externalAutoApprove ? 0 : durationDays;
    }

    /** Подпись срока: у внешних партнёрских квестов всегда «Бессрочно» (см. getDurationDays). */
    public String getDurationText() {
        return externalAutoApprove ? "Бессрочно" : durationText;
    }
    private Integer participantLimit;

    @Column(length = 2000)
    private String requirements;

    @Column(length = 4000)
    private String instruction;

    /** Памятка модератору: что именно проверять в отчёте этого квеста (показывается в карточке заявки). Пусто - памятки нет. */
    @Column(length = 2000)
    private String moderatorChecklist;

    private long rewardXp;
    /** Базовая награда, как записана сидером или админом. Игроку показывается и начисляется getRewardCoins(). */
    private long rewardCoins;
    @jakarta.persistence.Column(columnDefinition = "INT DEFAULT 0")
    private int ticketReward;
    private boolean active;

    /** Пачка квестов (см. QuestPack); null — квест вне пачек (спонсорские, UGC, игры без пачек). */
    private Long packId;

    /** Когда пачку квеста последний раз включили — «свежесть» квеста для отчёта о здоровье пула считается отсюда
     *  (квесты пачек создаются при деплое и могут неделями лежать скрытыми). */
    private java.time.LocalDateTime packActivatedAt;

    /** Квест был активен, когда его пачку выключили — при обратном включении пачки возвращается в работу. */
    @Column(columnDefinition = "boolean default false")
    private boolean packSuspended;

    @Column(columnDefinition = "boolean default false")
    private boolean councilOnly;

    @Column(columnDefinition = "boolean default false")
    private boolean seasonOnly;

    @Column(columnDefinition = "boolean default false")
    private boolean sponsored;

    private Long sponsorId;

    /** Спонсорский квест «подпишись на канал» с автопроверкой: chat_id или @username канала, где бот админ
     *  (проверка через getChatMember по кнопке «Я подписался», отчёт и модератор не нужны). null = обычный квест. */
    private String channelCheckChatId;

    /** Ссылка на канал для кнопки «Открыть канал» (публичная t.me/... или инвайт для закрытого канала). */
    private String channelCheckUrl;

    /** Доля награды EXC (в %), которая удерживается до проверки «остался в канале» через channelHoldDays дней. null/0 = платим сразу целиком. */
    private Integer channelHoldPercent;

    private Integer channelHoldDays;

    @Column(columnDefinition = "boolean default false")
    private boolean externalAutoApprove;

    /** Квест без кулдауна на повтор и без общего часового кулдауна на взятие (см. QuestService.takeQuestChecked —
     *  освобождается тем же путём, что sponsored/externalAutoApprove) и без лимита участников — цена за
     *  прохождение вместо этого считается кривой убывания (см. targetPeriodCeiling/rewardDecayWindow
     *  в QuestService.computeReward), а не фиксированным множителем. */
    @Column(columnDefinition = "boolean default false")
    private boolean repeatableNoCooldownEligible;

    /** Потолок суммарной награды за окно (EXC), из которого выводится основание убывания
     *  (decay_base = 1 − rewardCoins / targetPeriodCeiling). null = кривая не применяется. */
    private Long targetPeriodCeiling;

    /** Окно, в котором считается порядковый номер прохождения для кривой убывания. */
    @Enumerated(EnumType.STRING)
    @Column(columnDefinition = "varchar(20)")
    private RewardDecayWindow rewardDecayWindow;

    /** Награда за прохождение до включения кривой убывания — только для истории/сравнения. */
    private Long baseRewardBeforeChange;

    /** Квест проверяется по ТЕКУЩЕМУ состоянию аккаунта (баланс, ранг, лига), а не по свежему действию —
     *  без этого флага такой квест фармится повторно каждый кулдаун без усилий. Блокирует повторное
     *  взятие после APPROVED тем же путём, что и externalAutoApprove (см. QuestService.takeQuestChecked). */
    @Column(columnDefinition = "boolean default false")
    private boolean oneTimePerAccount;

    /** ID оффера в партнёрской сети (макрос {offer} в постбеке) — по нему постбек находит нужный квест среди нескольких активных. */
    private String externalOfferId;

    /** Партнёрская сеть, из которой приходит постбек: "actionpay", "admitad" и т.д. Вместе с externalOfferId однозначно определяет квест. */
    private String externalNetwork;

    /** "REGISTRATION" — засчитывается любое подтверждение; "PURCHASE" — дополнительно проверяется externalMinPaymentRub. */
    private String externalTargetType;

    /** Минимальная сумма покупки в рублях для externalTargetType=PURCHASE — постбеки с меньшей суммой игнорируются. */
    private Long externalMinPaymentRub;

    private String photoFileId;
    private LocalDateTime createdAt;

    /** null = обычный ручной квест со скриншотом — единственный флаг "включена авто-верификация через Brawl Stars API".
     *  columnDefinition принудительно VARCHAR — иначе H2 создаёт нативный ENUM с фиксированным списком значений
     *  на момент первого деплоя, и расширение Java-enum'а потом падает с "Value not permitted" (инцидент 2026-08-31,
     *  см. clashVerifyType ниже — там баг реально выстрелил). */
    @Enumerated(EnumType.STRING)
    @Column(columnDefinition = "varchar(20)")
    private BrawlVerifyType brawlVerifyType;

    /** Дельта трофеев (TROPHIES) или число засчитанных боёв (BATTLES). */
    private Integer brawlTargetCount;

    @Column(columnDefinition = "boolean default false")
    private boolean brawlRequireVictory;

    @Column(columnDefinition = "boolean default false")
    private boolean brawlRequireRanked;

    /** Бой должен быть в командном режиме (не соло/дуо Showdown). */
    @Column(columnDefinition = "boolean default false")
    private boolean brawlRequireTeam;

    /** CSV допустимых ключей режима API (например "gemGrab,brawlBall"), OR-логика. null = любой режим. */
    @Column(length = 500)
    private String brawlModeKeys;

    /** CSV допустимых имён бойцов API — засчитывается боец ИГРОКА в этом бою, OR-логика. null = любой боец. */
    @Column(length = 500)
    private String brawlBrawlerNames;

    /** null = обычный квест (или уже авто-верифицируемый через brawlVerifyType) — включает авто-верификацию через официальный Clash of Clans API.
     *  columnDefinition = varchar принудительно — см. оговорку у brawlVerifyType (инцидент 2026-08-31: H2
     *  создал нативный ENUM('ATTACK_WINS','RESOURCES','TOWN_HALL') на первом деплое, расширение enum'а
     *  до 9 значений уронило бота на старте, чинили ALTER COLUMN ... VARCHAR(20) вручную через H2 Shell). */
    @Enumerated(EnumType.STRING)
    @Column(columnDefinition = "varchar(20)")
    private ClashVerifyType clashVerifyType;

    /** Целевая дельта с момента взятия квеста: побед в атаках (ATTACK_WINS), золота/эликсира (RESOURCES, берётся максимум из двух) или уровней Ратуши (TOWN_HALL). */
    private Integer clashTargetCount;

    /** Только для ClashVerifyType.ACHIEVEMENT: точное имя ачивки из ответа API players/{tag}.achievements (например
     *  "Humiliator") — накопительное значение за всю историю аккаунта, прогресс = прирост с момента взятия квеста. */
    @Column(length = 64)
    private String clashAchievementName;

    /** null = обычный квест — включает авто-верификацию через официальный Clash Royale API. varchar принудительно (см. clashVerifyType). */
    @Enumerated(EnumType.STRING)
    @Column(columnDefinition = "varchar(20)")
    private ClashRoyaleVerifyType clashRoyaleVerifyType;

    /** Целевая дельта с момента взятия квеста — для всех типов Clash Royale верификации. */
    private Integer clashRoyaleTargetCount;

    /** null = обычный квест — включает авто-верификацию через Steam Web API (Dota 2). Все 12 существующих
     *  квестов Dota проверяют одну характеристику ЗА ОДИН МАТЧ (не дельту/накопление), поэтому в отличие
     *  от Brawl/Clash/Clash Royale здесь нет полей-фильтров по герою/режиму/победе — они квестам не нужны.
     *  varchar принудительно (см. clashVerifyType — тот же инцидент с нативным H2 ENUM). */
    @Enumerated(EnumType.STRING)
    @Column(columnDefinition = "varchar(20)")
    private DotaVerifyType dotaVerifyType;

    /** Пороговое значение характеристики за матч (килы/ассисты/золото/уровень/минуты), либо максимум смертей для DEATHS_MAX. */
    private Integer dotaTargetCount;

    /** null = обычный квест — включает авто-верификацию через Steam Web API (CS2, appid 730). Как и
     *  Clash Royale — дельта кумулятивных career-счётчиков с момента взятия квеста (полной истории
     *  отдельных матчей в открытом API для CS2 нет). varchar принудительно (см. clashVerifyType).
     *  varchar(30), НЕ 20 — реальный инцидент 2026-09-09: LAST_MATCH_DEATHS_MAX (21 символ) не влез
     *  в varchar(20), скопированный с других игр без проверки длины самого длинного значения своего
     *  enum'а, уронил прод на старте (JdbcSQLDataException). ddl-auto может не расширить уже
     *  существующую колонку автоматически (H2 в этой версии падает на ALTER ... SET DATA TYPE с
     *  синтаксической ошибкой для похожего случая в этом же логе) — при апгрейде с varchar(20)
     *  может понадобиться ручной ALTER TABLE через H2 Shell на сервере. */
    @Enumerated(EnumType.STRING)
    @Column(columnDefinition = "varchar(30)")
    private Cs2VerifyType cs2VerifyType;

    /** Целевая дельта с момента взятия квеста — для всех типов CS2 верификации. */
    private Integer cs2TargetCount;

    /** Для cs2VerifyType = STAT_DELTA: имена career-счётчиков Steam через запятую (total_kills_ak47, total_kills_awp ...), сумма которых растёт с момента взятия квеста; иначе null. */
    @Column(length = 300)
    private String cs2StatKeys;

    /** null = обычный квест — включает авто-верификацию PUBG PC через официальный API (developer.pubg.com,
     *  platform=steam). В отличие от CS2 (кумулятивные career-счётчики) и как у Dota — список последних
     *  матчей игрока + разбор каждого нового по отдельности (у PUBG нет стабильного career-counter'а
     *  в открытом API). WINS считает матчи с winPlace==1, MATCHES_PLAYED — любые новые матчи, до
     *  pubgTargetCount совпадений (не "первый подходящий", как у Dota — здесь именно накопление).
     *  TOP_N/KILLS/DAMAGE дополнительно используют pubgThreshold как условие одного матча.
     *  varchar(20) — самое длинное значение своего enum'а "MATCHES_PLAYED" (14 симв.) с запасом,
     *  не скопировано с чужого поля (см. инцидент с cs2VerifyType выше). */
    @Enumerated(EnumType.STRING)
    @Column(columnDefinition = "varchar(20)")
    private PubgVerifyType pubgVerifyType;

    /** Целевое число подходящих матчей (побед/сыгранных/матчей, прошедших pubgThreshold) с момента взятия квеста. */
    private Integer pubgTargetCount;

    /** Порог ОДНОГО матча для TOP_N (winPlace<=threshold)/KILLS (kills>=threshold)/DAMAGE (damageDealt>=threshold).
     *  Не используется для WINS/MATCHES_PLAYED. */
    private Integer pubgThreshold;

    /** Краткое условие (до ~150 символов) для подстановки в шаблон быстрого отклонения «Недостаточно данных». */
    @Column(length = 200)
    private String shortCondition;

    /** Сколько процентов базовой награды получает игрок за обычный игровой квест (решение владельца 11.12.2026). */
    private static final int GAME_REWARD_PERCENT = 70;
    private static final java.util.List<String> GAME_QUEST_NAMES = java.util.List.of(
            "Brawl Stars", "Clash Royale", "Clash of Clans", "CS2", "Dota 2", "PUBG PC", "PUBG Mobile");

    /** Обычный игровой квест: не спонсорский, не партнёрский оффер, не подписка и не UGC. */
    private boolean isReducedGameReward() {
        return !sponsored && !externalAutoApprove && externalOfferId == null && channelCheckChatId == null
                && gameName != null && GAME_QUEST_NAMES.stream().anyMatch(gameName::equalsIgnoreCase);
    }

    /** Урезание считается здесь, а не в базе: сидеры переписывают награды на каждом старте. */
    public long getRewardCoins() {
        return isReducedGameReward() ? Math.round(rewardCoins * GAME_REWARD_PERCENT / 100.0) : rewardCoins;
    }

    /** Потолок повторяемого квеста режется той же долей, иначе кривая убывания вернула бы прежнюю сумму. */
    public Long getTargetPeriodCeiling() {
        if (targetPeriodCeiling == null || !isReducedGameReward()) {
            return targetPeriodCeiling;
        }
        return Math.round(targetPeriodCeiling * GAME_REWARD_PERCENT / 100.0);
    }

    public long getBaseRewardCoins() {
        return rewardCoins;
    }

}
