package ru.gamebot.platform.domain.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;
import ru.gamebot.platform.domain.enums.RejectionReasonCode;
import ru.gamebot.platform.domain.enums.SubmissionStatus;

@Getter
@Setter
@Entity
@Table(name = "quest_submissions")
public class QuestSubmission {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(columnDefinition = "bigint default 0")
    private Long displayId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id")
    private AppUser user;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "quest_id")
    private Quest quest;

    @Enumerated(EnumType.STRING)
    private SubmissionStatus status;

    private String mediaType;

    @Column(length = 1000)
    private String mediaFileId;

    // Additional media files (pipe-separated fileIds for multi-screenshot support)
    @Column(length = 4000, columnDefinition = "varchar(4000) default ''")
    private String extraMediaFileIds;

    // Anti-fraud: pipe-separated file_unique_id values for all submitted photos
    @Column(length = 4000, columnDefinition = "varchar(4000) default ''")
    private String photoUniqueIds;

    @Column(columnDefinition = "boolean default false")
    private boolean duplicatePhotoDetected;

    @Column(length = 1000)
    private String externalLink;

    @Column(length = 2000)
    private String userComment;

    @Column(length = 2000)
    private String moderatorComment;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private LocalDateTime expiresAt;

    /** Когда заявку закрыла автоматика как брошенную (см. AbandonedQuestService); null - закрыта игроком/модератором или ещё открыта. */
    private LocalDateTime autoClosedAt;

    /** Отдельный порядковый номер, присваивается только при одобрении квеста (не связан с displayId заявки). */
    private Long completionDisplayId;

    /** Рублёвый эквивалент награды, зафиксированный в момент одобрения (HR × EXC / 100). null = старые записи. */
    @Column(nullable = true)
    private Long fixedRubValue;

    /** Момент отправки повторного напоминания "кулдаун снят, а ты так и не вернулся" (2026-09-20) —
     *  null, пока не отправлено. Ставится один раз, вторая попытка не отправляется (см.
     *  WeeklyResetScheduler.notifyCooldownReminderIfIgnored). Не путать с моментом снятия самого
     *  кулдауна — то первое, одноразовое уведомление определяется скользящим окном по updatedAt, у
     *  него отдельного флага нет (не нужен, окно само не повторяется). */
    private LocalDateTime cooldownReminderSentAt;

    /** Ступень просмотров UGC-квеста, выбранная модератором при одобрении (0..5, см. QuestService.UGC_VIEW_TIER_COINS). null - не UGC или старые записи. */
    @Column(nullable = true)
    private Integer viewsTier;

    /** Фактически начисленные EXC/XP на момент одобрения (с учётом diminishing returns и бустов) — null = старые записи. */
    @Column(nullable = true)
    private Long awardedCoins;

    @Column(nullable = true)
    private Long awardedXp;

    /** Сколько из awardedCoins — бонус подписки EGC Pass (+10%, уже включён в awardedCoins). Нужен, чтобы
     *  в уведомлении об одобрении показать игроку, что подписка реально сработала. null/0 — бонуса не было. */
    @Column(nullable = true)
    private Long awardedEgcPassBonusCoins;

    /** То же для XP: сколько из awardedXp добавил бонус подписки EGC Pass (+5% XP, уже включён в awardedXp). */
    @Column(nullable = true)
    private Long awardedEgcPassBonusXp;

    /** Удержанная часть награды (EXC, до уровневого бонуса) за подписку на канал спонсора: выплачивается, если игрок остался в канале к heldReleaseAt. */
    @Column(nullable = true)
    private Long heldCoins;

    /** Доля удержанных EXC, оплаченная из бюджета спонсора: возвращается в бюджет, если игрок не удержался. */
    @Column(nullable = true)
    private Long heldSponsorExc;

    @Column(nullable = true)
    private LocalDateTime heldReleaseAt;

    /** PENDING / RELEASED / FORFEITED; null - удержания не было. */
    @Column(nullable = true, length = 16)
    private String heldStatus;

    /** Когда бот увидел выход игрока из канала спонсора (chat_member); сбрасывается при повторной подписке. null - не выходил. */
    @Column(nullable = true)
    private LocalDateTime channelLeftAt;

    /** Флаг: уведомление «2 часа до дедлайна» уже отправлено. */
    @Column(nullable = false, columnDefinition = "boolean default false")
    private boolean deadlineWarningSent;

    /** AI verdict: APPROVE, REJECT, MANUAL (null = not checked yet) */
    @Column(length = 10)
    private String aiDecision;

    /** AI confidence score 0.0–1.0 */
    @Column
    private Double aiConfidence;

    /** Human-readable reason returned by AI */
    @Column(length = 2000)
    private String aiReason;

    /** JSON-encoded checks map from AI response */
    @Column(length = 4000)
    private String aiChecks;

    /** Timestamp when AI (or moderator) reviewed the submission */
    private LocalDateTime aiReviewedAt;

    /** Who reviewed: "AI" or moderator nickname */
    @Column(length = 100)
    private String reviewedBy;

    /** Причина отклонения (для быстрых кнопок отклонения); null у AI-отклонений и старых записей. */
    @Enumerated(EnumType.STRING)
    private RejectionReasonCode rejectionReasonCode;

    /** Telegram ID модератора, который принял решение об отклонении (для аналитики, если модераторов несколько). */
    private Long moderatorTelegramId;

    /** TROPHIES: трофеи на момент первого опроса после взятия квеста (не в момент взятия — без сетевого вызова в takeQuestChecked). null = ещё не захвачено. */
    private Integer brawlBaselineTrophies;

    /** BATTLES: battleTime (формат Brawl) последнего учтённого боя. null = курсор ещё не инициализирован — при первом опросе берётся из createdAt. */
    @Column(length = 32)
    private String brawlBattleCursor;

    /** BATTLES: количество боёв, прошедших фильтры квеста, накопленное с момента взятия. */
    @Column(columnDefinition = "integer default 0")
    private int brawlProgressCount;

    /** Шаг «миссии» (партнёрские квесты вроде «ОТП Карта»): до какого шага игрок дошёл (0 или 1 - первый). Возврат в квест открывает этот шаг. */
    @Column(columnDefinition = "integer default 0")
    private int missionStep;

    /** Партнёрская миссия «ОТП Карта»: когда игрок активировал карту (от этой даты 30 дней на покупку). null - ещё не указал. */
    private java.time.LocalDate cardActivatedOn;

    /** Партнёрская миссия «ОТП Карта»: когда игрок нажал «Я заплатил(а)» (от этой даты считается 25-е число выплаты банка). null - ещё не нажимал. */
    private java.time.LocalDate purchaseReportedOn;

    /** Партнёрская миссия «ОТП Карта»: когда админ начислил бонус после выплаты банка (/otpbonus). null - ещё не начислен. По нему экран миссии показывает финал, ставится бейдж и блокируется двойная выплата. */
    private java.time.LocalDateTime bonusPaidAt;

    /** Банк не подтвердил карту (админ: /…bonus ID отказ): награда не начисляется, заявка снимается из «ждёт подтверждения банка». null - нет отказа. */
    private java.time.LocalDateTime bankDeclinedAt;

    /** Какие напоминания миссии уже отправлены (битовая маска OtpMissionReminderService: 1 - «ждёт тебя», 2 - «3 дня до конца окна», 4 - «банк мог заплатить»). */
    @Column(columnDefinition = "integer default 0")
    private int missionRemindersSent;

    /** Последняя отправленная игроку ступень прогресса автоквеста: 0 - ничего, 1 - «половина пути», 2 - «последний шаг»
     *  (см. QuestProgressNotifier). Нужна, чтобы не слать одно и то же при каждом опросе API. */
    @Column(columnDefinition = "integer default 0")
    private int progressMilestoneSent;

    /** Когда игроку отправлено напоминание «взял квест, но не играл» (см. QuestNoPlayNudgeService); null - не отправлялось. Один раз на заявку. */
    private LocalDateTime noPlayNudgeSentAt;

    /** NEW_BRAWLER: имена бойцов игрока (через запятую) на момент первого опроса после взятия квеста.
     * null = ещё не захвачено. Квест засчитывается, когда в текущем списке появляется имя, которого тут нет. */
    @Column(length = 2000)
    private String brawlBaselineBrawlers;

    /** PARTNER_BATTLES: тег партнёра (реферала/отрядника), выбранного при взятии квеста — бой засчитывается,
     * только если этот тег встречается среди тиммейтов в battlelog. Выбирается один раз при взятии,
     * не меняется до пересдачи квеста. */
    @Column(length = 20)
    private String brawlPartnerTag;

    /** ATTACK_WINS: attackWins, RESOURCES: золото, TOWN_HALL: townHallLevel — на момент первого опроса после взятия. null = ещё не захвачено. */
    private Integer clashBaselineValue;

    /** RESOURCES only: эликсир на момент первого опроса — второй ресурс для OR-логики "золото ИЛИ эликсир" (берётся максимум из двух дельт). */
    private Integer clashBaselineValue2;

    /** Текущий прогресс (макс. достигнутая дельта с момента первого опроса). */
    @Column(columnDefinition = "integer default 0")
    private int clashProgressCount;

    /** Значение выбранного clashRoyaleVerifyType-поля на момент первого опроса после взятия. null = ещё не захвачено. */
    private Integer clashRoyaleBaselineValue;

    @Column(columnDefinition = "integer default 0")
    private int clashRoyaleProgressCount;

    /** match_id последнего обработанного матча Dota (курсор дедупликации — Dota match_id монотонно
     *  возрастает глобально, надёжнее battleTime у Brawl). null = ещё не инициализирован — первый опрос
     *  учитывает только матчи, сыгранные после createdAt квеста. */
    private Long dotaLastProcessedMatchId;

    /** Лучший показатель среди уже проверенных матчей — только для прогресс-бара в UI, в логике
     *  завершения не участвует (квест засчитывается по ОДНОМУ подходящему матчу, не накоплению). */
    private Integer dotaBestValue;

    /** Значение выбранного cs2VerifyType-поля на момент первого опроса после взятия. null = ещё не захвачено. */
    private Long cs2BaselineValue;

    @Column(columnDefinition = "integer default 0")
    private int cs2ProgressCount;

    /** Курсор дедупликации по ВРЕМЕНИ матча, не по ID — в отличие от Dota, PUBG match ID не монотонны
     *  (UUID), поэтому дедупликация по ID ненадёжна. null = ещё не опрашивался ни разу — при первом опросе
     *  учитываются все матчи с createdAt позже submission.getCreatedAt() (момента взятия квеста). */
    private LocalDateTime pubgLastProcessedMatchTime;

    /** Валюта лимита, выбранная игроком при взятии карты банка: rub, gram или stars (23.12.2026). */
    @Column(length = 8)
    private String limitCurrency;

    /** Число уже засчитанных подходящих матчей (побед или сыгранных, по pubgVerifyType) — в отличие
     *  от dotaBestValue, ЗДЕСЬ именно накопление участвует в логике завершения (см. PubgQuestVerificationService). */
    @Column(columnDefinition = "integer default 0")
    private int pubgProgressCount;
}
