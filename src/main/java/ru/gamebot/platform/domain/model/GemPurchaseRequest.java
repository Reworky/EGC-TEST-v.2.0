package ru.gamebot.platform.domain.model;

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
import ru.gamebot.platform.domain.enums.GemPurchaseStatus;

/** Заявка на покупку внутриигровой валюты за реальные деньги (пилот — вручную, см. GemPurchaseService).
 *  Игрок платит переводом вне бота (карта/СБП), прикладывает скриншот, админ вручную закупает на
 *  топап-сервисе и отмечает заявку выполненной — тогда начисляется XP-бонус. */
@Getter
@Setter
@Entity
@Table(name = "gem_purchase_requests")
public class GemPurchaseRequest {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Порядковый номер для показа игроку/админу ("Д-{displayId}") — отдельный счётчик, не связан
     *  с {@link #id} (общий PK на всю таблицу), тот же паттерн, что у RewardRequest.displayId. */
    private Long displayId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id")
    private AppUser user;

    /** Пока всегда "Brawl Stars" — поле уже готово под другие игры на будущее. */
    private String gameName;

    /** Ключ пакета из GemPurchaseService.PACKAGES (например "80") — источник правды по гемам/цене/XP на момент покупки. */
    private String packageKey;
    private int gems;
    private long priceRub;
    private long xpBonus;

    /** Название товара для НЕ-валютных заявок (например, "Brawl Pass") — снимок GemPackage.label на
     *  момент создания заявки. Null у обычных гем-заявок (тогда gems > 0 и используется "N гемов"),
     *  добавлено 2026-09-20 при расширении доната за пределы просто гемов. */
    private String itemLabel;

    public String displayLabel() {
        return itemLabel != null ? itemLabel : gems + " гемов";
    }

    /** Игровой тег на момент заявки (Brawl Stars tag) — куда админ вручную зачисляет валюту. */
    private String gameTag;

    /** Короткий код в комментарии к переводу, чтобы сверить платёж с заявкой вручную. */
    private String paymentCode;

    /** file_id скриншота подтверждения оплаты — только для RUB/TON, у STARS его нет (оплата
     *  подтверждается самим Telegram, скриншот не нужен). */
    private String paymentProofFileId;

    /** "RUB" / "TON" / "STARS" (2026-09-20) — способ оплаты. Заявки до этой даты имеют null здесь —
     *  единственный способ тогда был RUB, трактовать null как RUB. */
    private String paymentMethod;

    /** Только для paymentMethod="STARS" — сколько ⭐ реально списал Telegram (для сверки/возврата). */
    private Integer starsAmount;

    /** Только для paymentMethod="STARS" — telegram_payment_charge_id, нужен для refundStarPayment
     *  при отклонении уже оплаченной Stars-заявки (см. GamePlatformBot.refundStarsPayment). */
    private String telegramPaymentChargeId;

    @Enumerated(EnumType.STRING)
    private GemPurchaseStatus status;

    private String rejectReason;

    /** Сколько EXC списано при гибридной оплате «EXC + звёзды» (06.11.2026); 0 - оплата только деньгами. Возвращается игроку при отклонении заявки. */
    @jakarta.persistence.Column(columnDefinition = "bigint default 0")
    private long excPaid;

    /** Сколько рублей (в единицах, 100 = 1 ₽) списано с рублёвого баланса при «скидке за рубли» (17.12.2026); 0 - не рублями с баланса. Возвращается игроку при отклонении заявки. */
    @jakarta.persistence.Column(columnDefinition = "bigint default 0")
    private long sponsorPaid;

    /** Сколько рублей списано из фонда выплат за эту гибридную покупку при выдаче (06.11.2026): закупка минус доплата звёздами; 0 - ещё не списывалось. Защита от двойного списания. */
    @jakarta.persistence.Column(columnDefinition = "bigint default 0")
    private long poolDeductedRub;

    /** Рублёвая часть гибридной оплаты «токены + рубли» (06.11.2026), подтверждённая менеджером; 0 - оплата не рублями. */
    @jakarta.persistence.Column(columnDefinition = "bigint default 0")
    private long rubPaid;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    /** Когда админам отправлено напоминание, что заявка без ответа (одно на заявку, см. GemPurchaseReminderScheduler). */
    private LocalDateTime adminReminderSentAt;
}
