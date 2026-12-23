package ru.gamebot.platform.domain.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDate;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@Entity
@Table(name = "app_users")
public class AppUser {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true)
    private Long telegramId;

    private String telegramUsername;
    private String telegramFirstName;
    private String telegramLastName;
    @Column(unique = true)
    private String nickname;
    private String staffRole;
    private Integer age;
    private String country;

    @Column(length = 1000)
    private String platformsCsv;

    @Column(length = 1000)
    private String interestsCsv;

    private boolean profileCompleted;
    private boolean registrationCompleted;
    /** true только если игрок САМ ввёл/подтвердил никнейм (REG_NAME, NICKNAME_CHANGE, /clearme-флоу) -
     *  отличает это от автозаполненного из Telegram при регистрации без явного шага (см.
     *  UserService.autoCompleteRegistration, карта роста EGC п.6, 2026-10-02: 47,4% отвала на вводе
     *  ника). Для квестов без авто-верификации через игровые теги модератор полагался на совпадение
     *  никнейма со скриншотом - этот флаг нужен, чтобы знать, когда стоит попросить подтвердить
     *  настоящий игровой ник отдельно (перед таким квестом), а не считать автозаполненный плейсхолдер
     *  достаточным. */
    @Column(columnDefinition = "boolean default false")
    private boolean nicknameConfirmedByUser;
    private boolean welcomeBonusPaid;
    private long xp;
    private long weeklyXp;
    private long coins;
    /** Спонсорский баланс (18.11.2026): токены с банковских миссий и внешних партнёрских квестов. Они уже оплачены спонсором, поэтому выводятся по курсу 100% без лимитов
     *  (SponsorBalanceService). Отдельно от игрового баланса coins. */
    @Column(columnDefinition = "bigint default 0")
    private long sponsorCoins;

    /** Какая часть рублёвого баланса (sponsorCoins, 100 = 1 ₽) получена обменом EXC (16.12.2026): остальное - деньги партнёров и спонсоров. Игроку не показывается,
     *  нужна модератору в заявке на вывод. Меняется только в ExcTransactionService.creditSponsor; всегда в пределах 0..sponsorCoins. */
    @Column(columnDefinition = "bigint default 0")
    private long exchangedRub;
    private long tickets;
    private int completedQuests;
    private int invitedFriends;
    private int streakDays;
    private Long referredByTelegramId;
    private boolean referralRewardProcessed;

    /** Первый квест пройден ДО подписки на канал (первый квест без подписки, 2026-10-10): бонусы за первый
     *  квест друга (3 000 EXC приглашённому, 2 500 EXC + 3 дня Pass пригласившему) удерживаются до активации
     *  аккаунта - выдаются в UserService.claimPendingFirstQuestReferralBonus при подписке. */
    @Column(columnDefinition = "boolean default false")
    private boolean referralFirstQuestBonusPending;

    /** Задания дня (2026-10-10): за какой день набор отметок, битовая маска выполненного (1 - ежедневный бонус, 2 - квест, 4 - сундук дня)
     *  и дата, когда игрок забрал «Сундук заданий». Сброс - ленивый, по сравнению даты (см. UserService.markDailyTask). */
    private LocalDate dailyTasksDate;
    @Column(columnDefinition = "integer default 0")
    private int dailyTasksMask;
    private LocalDate dailyTasksClaimedDate;

    /** Последний XP-уровень, о котором уже прислано уведомление-достижение (см. AchievementCheckService).
     *  null = ещё не проверяли — первый проход поллера просто фиксирует текущий уровень, без уведомления. */
    private Integer lastNotifiedLevelNumber;

    /** Последний пройденный EXC-майлстоун, о котором уже прислано уведомление-достижение.
     *  null = ещё не проверяли (тот же паттерн первого замера, что и lastNotifiedLevelNumber). */
    private Long lastNotifiedExcMilestone;

    /** Последний пройденный порог по числу приглашённых друзей, о котором уже прислано уведомление
     *  (Модуль 3 максимизации рефералки). null = ещё не проверяли — тот же паттерн первого замера. */
    private Integer lastNotifiedInvitedFriendsMilestone;

    /** Был ли приглашённый активен на момент последней ежедневной проверки — только для уведомления
     *  реферера о паузе, саму выплату комиссии не гейтит (она и так завязана на факт одобрения квеста). */
    @Column(columnDefinition = "boolean default true")
    private boolean referralActive = true;
    private LocalDate lastActivityDate;

    /** Снимок серии входов В МОМЕНТ, когда она прерывается (>1 дня без захода) — делается ДО сброса
     *  streakDays на 1, и в registerActivity(), и в claimDailyBonus() (какой из двух сработает первым
     *  после пропуска дня). Позволяет продать восстановление серии за Stars (см. GamePlatformBot,
     *  "starsitem:STREAK_RESTORE") даже если реальный сброс произошёл раньше, чем игрок успел заплатить —
     *  без снимка пришлось бы восстанавливать от уже обнулённого значения. null = нечего восстанавливать. */
    private Integer lastBrokenStreakDays;

    /** До какой даты включительно ещё можно купить восстановление снятой выше серии — после этой даты
     *  предложение считается неактуальным (поле не обнуляется автоматически, проверяется на чтении). */
    private LocalDate lastBrokenStreakUntil;

    /** Какой уровень дормант-реэнгейджмента уже отправлен (0 = ни один); сбрасывается при возврате в registerActivity(). */
    @Column(columnDefinition = "int default 0")
    private int lastDormancyTierNotified;

    /** Бонус за возвращение, обещанный сообщением дормант-тира и ещё не выданный (0 = нет). Выдаётся при
     * одобрении ближайшего квеста (см. UserService.claimDormancyReturnBonus) — раньше EXC начислялись сразу при
     * рассылке, то есть за сам факт отсутствия, даже тем, кто так и не вернулся. */
    @Column(columnDefinition = "bigint default 0")
    private long dormancyBonusPendingExc;

    /** Последнее напоминание, ушедшее игроку через шлюз частоты (NotificationGateService): когда, какого приоритета и вернулся ли
     * игрок после него (для отчёта «Рассылки»). Примитивы - строго с default (ddl-auto). */
    private LocalDateTime lastNudgeAt;

    @Column(columnDefinition = "integer default 0")
    private int lastNudgePriority;

    @Column(columnDefinition = "boolean default false")
    private boolean lastNudgeReturned;

    /** Когда игроку уходило разовое сообщение «затих на 4-13 дней» (WeeklyResetScheduler.checkSilentGap); null = не отправляли.
     * Одно сообщение на человека за всё время - не повторяется при следующих паузах. */
    private LocalDateTime silentGapNudgeSentAt;

    /** Когда после первого одобренного квеста игроку показали вопрос про возраст и страну (10.11.2026); null = не показывали. */
    private LocalDateTime aboutPromptedAt;

    /** Когда ушло единственное напоминание об этом вопросе (через 2 суток, если игрок не ответил); null = не отправляли. */
    private LocalDateTime aboutRemindedAt;

    /** Когда игроку уходило разовое сообщение про EGC Pass после 10+ квестов (WeeklyResetScheduler.checkEgcPassTeaser); null = не отправляли. */
    private LocalDateTime egcPassTeaserSentAt;

    /** Какие разовые предложения EGC Pass уже показаны (битовая маска): 1 - после первой выплаты, 2 - после первой покупки (23.10.2026). */
    @jakarta.persistence.Column(columnDefinition = "integer default 0")
    private int egcPassOffersMask;

    /** Когда подписчик EGC Pass в последний раз взял бесплатную страховку (раз в календарный месяц, SinkShopService.claimPassInsurance); null = не брал. */
    private LocalDate egcPassFreeInsuranceDate;

    /** Когда подписчику EGC Pass в последний раз бесплатно сохранили серию входов (раз в календарный месяц, UserService.advanceStreak); null = не сохраняли. */
    private LocalDate egcPassStreakSaveDate;

    private LocalDateTime createdAt;

    // Avatar
    private String avatarFileId;
    /** Цвет рамки аватара, купленной в магазине наград (hex). null = цвет по умолчанию (по уровню). */
    private String avatarFrameColor;
    /** Ключ картинки рамки аватара (например "fire"), купленной в магазине. null = обычная цветная обводка. */
    private String avatarFrameImage;
    /** CSV-список ключей рамок, которыми владеет пользователь (например "fire,ice,gold"). */
    private String ownedFramesCsv;

    // Antifaud
    @Column(columnDefinition = "boolean default false")
    private boolean fraudSuspect;

    /** Нижняя клавиатура бота («Квесты / Кошелёк / …») уже отправлена игроку: она остаётся у него в чате, второй раз не шлём.
     *  Сбрасывается, когда клавиатуру убирает другой сценарий (подтверждение телефона). */
    @Column(columnDefinition = "boolean default false")
    private boolean quickKeyboardShown;

    /** Версия нижней клавиатуры, которую игрок уже получил (2 - одна кнопка «Главное меню», 20.11.2026): у тех, у кого меньше, клавиатура один раз обновляется при ближайшем показе меню. */
    @Column(columnDefinition = "integer default 0")
    private int quickKeyboardVersion;

    /** Вывод заморожен на проверку (2026-10-16, мультиаккаунты с общим игровым тегом): заявки на вывод любым способом не принимаются. Админ: /wdfreeze ID on|off. */
    @Column(columnDefinition = "boolean default false")
    private boolean withdrawalFrozen;

    // Sink items
    private LocalDateTime excBoostActiveUntil;
    private String profileTitle;
    /** CSV-список ключей эксклюзивных Stars-титулов, которыми владеет пользователь (например
     * "patron") — в отличие от обычных EXC-титулов (см. profileTitle), их нельзя просто перекупить
     * заново, поэтому владение фиксируется отдельно (как ownedFramesCsv у рамок). */
    private String ownedTitlesCsv;

    @Column(columnDefinition = "boolean default false")
    private boolean retryInsuranceActive;

    /** Доп. слот квеста навсегда, куплен за Telegram Stars (2026-09-15) — в отличие от временного
     * буста за EXC (48ч, см. questSlotExtraUntil), не истекает. Примитивное boolean-поле на
     * непустой таблице — обязательно с columnDefinition, иначе ddl-auto тихо не добавит колонку
     * (см. память feedback_ddl_auto_primitive_fields). */
    @Column(columnDefinition = "boolean default false")
    private boolean permanentExtraSlot;

    /** До какого момента активна подписка «EGC Pass» (Telegram Stars subscription, 30 дней,
     * автопродление на стороне Telegram — 2026-09-15). На каждый successful_payment с этим payload
     * (первая оплата или автопродление — Telegram шлёт их одинаково) продлевается на 30 дней вперёд
     * от максимума(сейчас, текущий срок) — см. UserService.renewEgcPass. Если подписку отменили в
     * Telegram, новых платежей просто не будет, и поле само "истечёт" — отдельно ловить отмену не нужно. */
    private LocalDateTime egcPassActiveUntil;

    /** Сколько EXC уже начислено сверх нормы за счёт +10% буста EGC Pass в текущем календарном месяце —
     *  см. UserService.applyEgcPassBoostCap. Сбрасывается в 0 при смене месяца (тот же паттерн, что и
     *  monthlyWithdrawnExc/withdrawalMonth/withdrawalYear ниже). Без потолка % от награды даёт активному
     *  фармеру в разы больше EXC, чем редкому игроку, за ту же подписку — тот же риск, что и с decay-квестами. */
    @Column(columnDefinition = "bigint default 0")
    private long egcPassBoostMonthlyExc;

    @Column(columnDefinition = "integer default 0")
    private int egcPassBoostMonth;

    @Column(columnDefinition = "integer default 0")
    private int egcPassBoostYear;

    // New boosts
    private LocalDateTime xpBoostActiveUntil;
    private LocalDateTime questSlotExtraUntil;
    private String cooldownBypassGame;

    /** Купон из «Колеса за EXC» (13.11.2026): скидка в процентах на ближайшую покупку в «Предметах клуба» до shopCouponUntil. 0 - купона нет. */
    @Column(columnDefinition = "integer default 0")
    private int shopCouponPercent;
    private LocalDateTime shopCouponUntil;
    /** Снятие кулдауна получено призом колеса (бесплатно): вернуть за него 3 000 EXC нельзя (SinkShopService.refundCooldownRemoval). */
    @Column(columnDefinition = "boolean default false")
    private boolean cooldownBypassFree;

    // Daily counters (reset by comparing date)
    private int dailyRerollCount;
    private LocalDate dailyRerollDate;
    private int dailyBoostCount;
    private LocalDate dailyBoostDate;
    private int dailyCooldownRemovals;
    private LocalDate dailyCooldownDate;
    private int dailyGiftsSent;
    private LocalDate dailyGiftSentDate;
    private int dailyGiftsReceived;
    private LocalDate dailyGiftReceivedDate;
    /** Счётчики за сегодня по каждому источнику рекламы отдельно — у каждой сети свой дневной лимит
     * (см. UserService.AdRewardSource). adRewardDate — общая дата "сегодня", оба счётчика обнуляются
     * вместе при смене дня. */
    @Column(columnDefinition = "integer default 0")
    private int adRewardCountAdsgram;
    @Column(columnDefinition = "integer default 0")
    private int adRewardCountTelega;
    /** Награды за рекламу из блока AdsGram в боте (свой дневной лимит, обнуляется вместе с остальными при смене adRewardDate). */
    @Column(columnDefinition = "integer default 0")
    private int adRewardCountAdsgramBot;
    /** Сколько раз игрок запрашивал рекламу в боте в день botAdRequestDate (включая запросы без результата) - потолок по рекомендации AdsGram (до 30 в сутки). */
    @Column(columnDefinition = "integer default 0")
    private int botAdRequestsToday;
    private LocalDate botAdRequestDate;
    private LocalDateTime botAdLastRequestAt;
    private LocalDate adRewardDate;

    /** Момент запроса рекламы AdsGram, ждущей подтверждения просмотра; null = нет активного показа. */
    private LocalDateTime pendingAdRewardAt;

    /** Зачем запрошен показ: "WHEEL" — награда за просмотр = спин рекламного колеса, null — обычные 30 EXC.
     * Выставляется вместе с pendingAdRewardAt и сбрасывается при начислении (см. UserService.claimPendingAdReward). */
    @Column(length = 16)
    private String pendingAdPurpose;

    /** Место, откуда запрошен показ (quests, wallet, wheel, streak, bot) - для статистики рекламы по местам. */
    @Column(length = 24)
    private String pendingAdPlacement;

    /** Когда игроку выдана награда цели «позови 1 друга» (первый приглашённый выполнил первый квест); null - ещё не выдана. */
    private LocalDateTime referralGoalRewardedAt;
    /** Подсказки «позови друга» в удачные моменты: сколько показано и когда последняя (не чаще раза в 3 дня, не больше 4 за всё время). */
    @Column(columnDefinition = "integer default 0")
    private int referralNudgeCount;
    private LocalDateTime referralNudgeAt;
    /** Для приглашённого: пригласившему уже отправлено напоминание «твой друг не начал первый квест». */
    private LocalDateTime referrerNudgeSentAt;

    /** Когда игроку впервые предложили заглянуть в FAQ перед обращением в поддержку (null - ещё не предлагали). */
    private LocalDateTime supportFaqShownAt;

    /** Дата последнего бесплатного восстановления серии за просмотр рекламы (не чаще раза в STREAK_AD_RESTORE_COOLDOWN_DAYS дней). */
    private LocalDate streakAdRestoreDate;

    /** Момент, когда AdsGram подтвердил просмотр рекламы «восстановить серию»; по нему игрок в течение 30 минут может забрать восстановление. */
    private LocalDateTime streakAdRestoreGrantedAt;

    /** Неиспользованные спины рекламного колеса (копятся за просмотры рекламы, тратятся в AdWheelService). */
    @Column(columnDefinition = "integer default 0")
    private int adWheelSpins;

    /** Подряд спинов рекламного колеса без приза от 100 EXC / билета: на 20-м гарантируется такой приз (AdWheelService). */
    @Column(columnDefinition = "integer default 0")
    private int adWheelDrySpins;

    /** Когда игрок в последний раз выиграл джекпот рекламного колеса (не чаще раза в 30 дней на игрока). */
    private LocalDateTime adWheelJackpotAt;

    // Withdrawal limits
    @Column(columnDefinition = "bigint default 0")
    private long monthlyWithdrawnExc;

    /** Разовый партнёрский запас вывода (EXC) сверх месячного лимита: выдаётся админом вместе с партнёрской выплатой (/otpbonus), расходуется выводом и
     *  возвращается в 0 после него; при отмене/отклонении заявки возвращается. */
    @Column(columnDefinition = "bigint default 0")
    private long partnerWithdrawalAllowanceExc;

    /** Бюджет вывода рублей (единицы, 100 = 1 ₽): открывается подтверждённой банком картой, расходуется выводом (WithdrawBudgetService, схема «фарм + карта партнёра» 20.12.2026). */
    @Column(columnDefinition = "bigint default 0", updatable = false)
    private long withdrawBudgetUnits;

    /** Отдельные лимиты вывода по валютам (23.12.2026): в тех же рублёвых единицах. withdrawBudgetUnits - рублёвый (и всё, что было открыто раньше). */
    @Column(columnDefinition = "bigint default 0", updatable = false)
    private long withdrawBudgetGram;

    @Column(columnDefinition = "bigint default 0", updatable = false)
    private long withdrawBudgetStars;

    /** Баланс GRAM в десятитысячных долях (10 000 = 1 GRAM): получен обменом EXC, выводится в пределах лимита вывода (23.12.2026). Меняется только точечными UPDATE. */
    @Column(columnDefinition = "bigint default 0", updatable = false)
    private long gramUnits;

    /** Баланс звёзд (23.12.2026): штуки, получены обменом EXC; меняется только точечными UPDATE. */
    @Column(columnDefinition = "bigint default 0", updatable = false)
    private long starsBalance;

    /** В какой валюте игрок смотрел лимит вывода последним: rub, gram или stars (23.12.2026). */
    @Column(length = 8, updatable = false)
    private String limitCurrency;

    /** Потрачено в магазине наград в текущем месяце (EXC), отдельно от лимита вывода (05.11.2026): лимит трат = 5 x лимит вывода, сбрасывается вместе с monthlyWithdrawnExc при смене месяца. */
    @Column(columnDefinition = "bigint default 0")
    private long monthlyShopSpentExc;

    @Column(columnDefinition = "integer default 0")
    private int withdrawalMonth;

    @Column(columnDefinition = "integer default 0")
    private int withdrawalYear;

    // Shop cooldowns (Layer 4)
    private LocalDateTime shopCooldownSmallUntil;
    private LocalDateTime shopCooldownMediumUntil;
    private LocalDateTime shopCooldownLargeUntil;

    // Daily bonus
    private LocalDate lastBonusDate;

    // Сундук дня — отдельная от ежедневного бонуса механика со случайным призом (2026-09-14)
    private LocalDate lastChestOpenedDate;

    /** Показан ли полный текст приветствия с абзацем-описанием (см. GamePlatformBot.roleWelcomeText) —
     * только при самом первом /start, дальше используется короткая версия. Default true в БД — чтобы
     * при миграции на непустой таблице СУЩЕСТВУЮЩИЕ игроки не увидели полный текст ещё раз (они его
     * уже видели); для новых пользователей явно ставится false в UserService.getOrCreate. */
    @Column(columnDefinition = "boolean default true")
    private boolean welcomeShown;

    // Phone verification (withdrawal anti-fraud)
    private String phoneNumber;

    /** true - номер сохранён из контакта, который прислал сам Telegram (владелец контакта = игрок). Отметка ставится с 01.12.2026;
     *  у номеров, сохранённых раньше, false: до 08.11.2026 мини-апп принимал номер и обычным текстом, отличить такие нельзя. */
    @Column(columnDefinition = "boolean default false")
    private boolean phoneTelegramVerified;

    // Traffic source tracking
    private String trafficSourceCode;

    /** Подтверждённый игровой тег Brawl Stars (например "#ABC123"). Общий для всех квестов (и в будущем — турниров), привязывается один раз. */
    private String brawlStarsTag;
    private LocalDateTime brawlTagConfirmedAt;

    /** Подтверждённый игровой тег Clash of Clans (например "#ABC123"), для авто-верификации квестов через официальный API. */
    private String clashOfClansTag;
    private LocalDateTime clashTagConfirmedAt;

    /** Подтверждённый игровой тег Clash Royale (например "#ABC123"), для авто-верификации квестов через официальный API. */
    private String clashRoyaleTag;
    private LocalDateTime clashRoyaleTagConfirmedAt;

    /** Подтверждённый Dota 2 account_id (32-битный, НЕ SteamID64), для авто-верификации квестов через Steam Web API. */
    private Long dotaAccountId;
    private LocalDateTime dotaLinkedAt;

    /** Подтверждённый SteamID64 (64-битный, НЕ account_id — в отличие от dotaAccountId) для авто-верификации
     *  квестов CS2 через ISteamUserStats/GetUserStatsForGame. Отдельное поле от dotaAccountId — разные форматы
     *  ID и разные эндпоинты Steam Web API, объединять преждевременно (см. project_cs2_quests_planned.md). */
    private Long cs2SteamId64;
    private LocalDateTime cs2LinkedAt;

    /** Подтверждённый PUBG account_id (формат "account.xxxxxxxx", строка — НЕ числовой ID) для
     *  авто-верификации квестов PUBG PC через официальный API (developer.pubg.com, platform=steam).
     *  Привязка идёт по нику при поиске, но сохраняется именно устойчивый accountId, а не сам ник —
     *  смена ника в будущем не ломает привязку. */
    private String pubgAccountId;
    private LocalDateTime pubgLinkedAt;

    /** Логин Steam (не ник и не email) для пополнения баланса Steam в донате/магазине (22.10.2026). Вводится игроком один раз, можно изменить. */
    @jakarta.persistence.Column(length = 100)
    private String steamLogin;

    // Season Pass
    private java.time.LocalDateTime seasonPassActiveUntil;

    // Referral earnings accumulator
    @Column(columnDefinition = "bigint default 0")
    private long referralEarnedExc;

    // Quest take cooldown (1 per hour global)
    private java.time.LocalDateTime lastQuestTakenAt;

    /** Когда последний раз отправляли "заходишь, а квесты не берёшь" (см. WeeklyResetScheduler.
     * checkQuestGapNudge) — троттлинг, чтобы не слать это каждый день подряд одному и тому же игроку. */
    private java.time.LocalDateTime lastQuestNudgeAt;

    /** Когда отправили точечное напоминание "сделай второй квест" через 2-3 дня после первого
     * одобренного (см. WeeklyResetScheduler.checkSecondQuestNudge) — разовая метка, не троттлинг:
     * второй раз это же напоминание не шлём (в отличие от lastQuestNudgeAt, который повторяется). */
    private java.time.LocalDateTime secondQuestNudgeSentAt;

    @Column(columnDefinition = "boolean default false")
    private boolean rulesAccepted;

    // Blocking
    @Column(columnDefinition = "boolean default false")
    private boolean blocked;

    @Column(length = 500)
    private String blockReason;

    private LocalDateTime blockedAt;

    /** Накопленная сумма зафиксированных рублей из одобренных квестов (уменьшается при выводе). */
    @Column(columnDefinition = "bigint default 0")
    private long fixedRubBalance;

    // Squad membership
    private Long squadId;

    /** За этого приглашённого отряду пригласившего уже начислены очки рейтинга: второй раз (выйти и вступить снова) они не начисляются. */
    @jakarta.persistence.Column(columnDefinition = "boolean default false")
    private boolean squadReferralBonusUsed;

    /** Когда игрок вступил в текущий отряд (null - вступил до 2026-10-17, дата не сохранена, либо не в отряде). Нужна, чтобы сравнивать
     *  активность одного и того же игрока до и после вступления. Выставляется в SquadService при создании/вступлении, сбрасывается при выходе. */
    private java.time.LocalDateTime squadJoinedAt;

    /** Когда игроку ушло предупреждение «не заходил почти месяц - отряд исключит» (SquadInactivityService); null = не предупреждали. Сбрасывается, когда игрок снова активен или покинул отряд. */
    private java.time.LocalDateTime squadInactivityWarnedAt;

    /** Код приглашения в отряд из комбинированной реферальной ссылки (ref_<id>_sq_<code>),
     *  ожидающий применения после завершения регистрации — join нельзя сделать сразу в /start,
     *  т.к. анкета ещё не пройдена. Обнуляется после попытки применения в activatePlayer(). */
    private String pendingSquadInviteCode;

    /** Метки последней активности по каждой поверхности — для сравнения "бот vs мини-апп" (нет другого
     *  способа отличить одно от другого, обе поверхности зовут одни и те же сервисы). Обновляются
     *  с троттлингом раз в день (см. UserService.touchBotActivity/touchMiniAppOpen), не на каждый запрос. */
    private LocalDateTime lastBotActivityAt;
    private LocalDateTime lastMiniAppOpenAt;

    /** Последнее действие игрока (бот или мини-апп), точность до минуты: счётчик «онлайн за 15 минут» в админке. Меняется только точечным UPDATE (UserService.markSeen), поэтому updatable=false. */
    @Column(updatable = false)
    private LocalDateTime lastSeenAt;

    // Onboarding flow
    @Column(columnDefinition = "int default 0")
    private int onboardingStep;

    @Column(columnDefinition = "boolean default false")
    private boolean onboardingCompleted;

    private String onboardingGame;
    private Long onboardingQuestId;
    private LocalDateTime onboardingStartedAt;
    private LocalDateTime onboardingCompletedAt;

    @Column(columnDefinition = "int default 0")
    private int onboardingNotificationsSent;

    private LocalDateTime lastOnboardingNotification;
}
