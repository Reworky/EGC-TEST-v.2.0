package ru.gamebot.platform.api.dto;

import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class QuestDetailDto {
    private Long id;
    private String title;
    private String description;
    private String instruction;
    private String requirements;
    private String gameName;
    private String category;
    private String platform;
    private int durationDays;
    private long rewardXp;
    private long rewardCoins;
    private boolean sponsorReward;
    private java.util.List<String> cardSteps;
    private java.util.List<String> cardAbout;
    private java.util.List<String> cardHowTo;

    /** См. QuestDto.rewardDiminished — то же для детальной карточки. weeklyCompleted — сколько квестов
     *  этой игры+категории игрок одобрил за последние 7 дней (для текста "уже N"). */
    private boolean rewardDiminished;
    private int weeklyLimit;
    private long weeklyCompleted;

    /** Для подписчика EGC Pass: сколько EXC добавит бонус +10% за этот квест (0 — не подписчик либо месячный
     *  потолок бонуса исчерпан; egcPassBoostExhausted различает эти случаи). */
    private long egcPassBonusCoins;
    /** То же для XP (+5% подписки EGC Pass). */
    private long egcPassBonusXp;
    private boolean egcPassBoostExhausted;

    private int ticketReward;
    private boolean councilOnly;

    /** Квест без кулдауна и лимита участников (пилот "квесты без стен") — после APPROVED фронтенд должен
     *  сразу предлагать взять квест снова, а не показывать тупиковое "выполнен и оплачен" как для обычных
     *  квестов, где нужно ждать кулдаун. */
    private boolean repeatableNoCooldownEligible;

    /** Внешний авто-квест (партнёрская сеть): вместо отчёта нужно просто перейти по ссылке из instruction. */
    private boolean externalAutoApprove;

    /** Квест-веха (скриншот подтверждает текущее состояние аккаунта, напр. "достигни ТХ10") — после
     *  APPROVED пересдать нельзя никогда, в отличие от обычных повторяемых квестов с кулдауном. Фронтенд
     *  использует это, чтобы не предлагать "Пройти ещё раз" там, где повтор в принципе невозможен. */
    private boolean oneTimePerAccount;

    /** Название сохранено для обратной совместимости с фронтендом — на деле покрывает авто-верификацию
     *  по API любой из трёх игр (Brawl Stars/Clash of Clans/Clash Royale), не только Brawl. Прогресс
     *  отслеживается автоматически, отчёт не нужен. */
    private boolean brawlAutoVerify;

    /** Только для авто-верифицируемых квестов с активной заявкой. null = ещё не авто-квест, либо
     *  (если target тоже null) идёт первый замер после взятия — baseline ещё не зафиксирован API. */
    private Integer autoVerifyProgress;
    private Integer autoVerifyTarget;

    /** null, если пользователь ещё не брал этот квест */
    private String submissionStatus;
    /** Номер этой заявки для кнопки «Отменить»: банковских заявок в «Моих квестах» нет. */
    private Long submissionId;
    private String moderatorComment;
    private String expiresAt;

    /** Спонсорская подписка на канал (сдача кнопкой «Я подписался»), счётчик мест и признак закрытой кампании. */
    private boolean sponsored;
    private long bankRewardRub;
    /** «+36 ₽» / «до +72 ₽» - на сколько квест увеличит лимит вывода; null - квест лимит не увеличивает (сайт). */
    private String limitReward;
    private String bonusItem;
    private String partnerKey;
    /** Партнёрский квест с шагами (миссия): кнопка взятия подтверждает «мне 18+, я из РФ», в карточке - заголовки шагов и условия цитатами (как в боте). */
    private boolean missionQuest;
    /** Партнёрский квест банка, где всё ведёт менеджер (после «Взять» нет отчётов): ссылка на онлайн-заявку (только ОТП) и чат менеджера с готовым текстом. */
    private boolean partnerManagerFlow;
    private String partnerApplyUrl;
    /** Фраза про оформление на экране «Квест взят» (например, «В заявке выбери доставку курьером.») или null. */
    private String partnerApplyHint;
    private String partnerManagerUrl;
    /** Максимум награды по квесту в рублях: показывается после «Взять» как «добавлены в «В обработке»» (как в боте); 0 - не показывать. */
    private long processingRub;
    private boolean channelCheck;
    private Integer seatsLeft;
    private Integer seatsTotal;
    private boolean campaignClosed;
    /** Ссылка на канал - только после «Взять» (иначе игрок подпишется заранее и квест уже «не для новых»). */
    private String channelUrl;
}
