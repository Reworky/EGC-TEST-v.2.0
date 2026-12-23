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
import ru.gamebot.platform.domain.enums.RewardRequestStatus;

@Getter
@Setter
@Entity
@Table(name = "reward_requests")
public class RewardRequest {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id")
    private AppUser user;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "reward_id")
    private RewardItem rewardItem;

    @Enumerated(EnumType.STRING)
    private RewardRequestStatus status;

    private LocalDateTime createdAt;
    private String adminComment;

    /** Детали выплаты (для крипто-вывода: адрес TON-кошелька) или данные, введённые игроком для выдачи (ID аккаунта и т.п.) */
    private String payoutDetails;

    /**
     * Порядковый номер заявки в своей категории: отдельный счётчик для заявок магазина наград
     * и отдельный для заявок на вывод EXC (не связан с {@link #id}, который общий на всю таблицу).
     */
    private Long displayId;

    /** Рублёвый эквивалент, зафиксированный на момент СОЗДАНИЯ заявки на вывод (HR × EXC / 100).
     *  null у заявок не на вывод и у старых записей, созданных до появления этого поля — для них
     *  ещё допустим пересчёт по текущему курсу как запасной вариант. */
    private Long fixedRubValue;

    /** Сколько EXC реально списано с игрока при создании заявки — для товаров из общего каталога
     *  (RewardItem переиспользуется всеми покупками) это НЕ равно rewardItem.getPriceCoins(), если
     *  Health Ratio на момент покупки был не 100% (effectivePrice). null — для заявок на вывод в
     *  рублях/TON (там у каждой заявки собственный RewardItem, priceCoins уже и есть списанная сумма)
     *  и у старых записей, созданных до появления этого поля — для них допустим тот же фолбэк, что
     *  и раньше (rewardItem.getPriceCoins() для вывода, effectivePrice() для обычных товаров). */
    private Long paidPriceCoins;

    /** Когда заявка закрыта/выплачена (RewardService.approveRequest): нужно для метрики «время выплаты» в постах канала. null - у заявок до 2026-09-26. */
    private LocalDateTime paidAt;

    /** «Курс дня» (21.10.2026): какой бонус применён к заявке на вывод, его процент и сумма в рублях (уже входит в fixedRubValue). null/0 - бонуса нет. */
    private Long bonusId;

    @Column(columnDefinition = "integer default 0")
    private int bonusPercent;

    @Column(columnDefinition = "bigint default 0")
    private long bonusAmountRub;

    /** Заявка оплачена со СПОНСОРСКОГО баланса (18.11.2026): отмена и отклонение возвращают токены на спонсорский баланс, месячные счётчики вывода не трогают. */
    @Column(columnDefinition = "boolean default false")
    private boolean fromSponsor;

    /** Рублёвая часть смешанного вывода (100 = 1 ₽). Общий вывод убран в тот же день (владелец, 01.12.2026): новые заявки поле не заполняют,
     *  оно и возврат этой части при отмене и отклонении оставлены для смешанных заявок, созданных во время проверки. */
    @Column(columnDefinition = "bigint default 0")
    private long sponsorPart;

    /** Сколько из суммы заявки, оплаченной рублями (fromSponsor), было получено обменом EXC (16.12.2026, 100 = 1 ₽); остальное - деньги партнёров. Показывается модератору;
     *  при отмене и отклонении эта часть возвращается в счётчик обменянных рублей игрока. */
    @Column(columnDefinition = "bigint default 0")
    private long exchangedPart;

    /** Сколько единиц бюджета вывода списано этой заявкой (WithdrawBudgetService); при отмене/отклонении возвращается. */
    @Column(columnDefinition = "bigint default 0")
    private long budgetSpentUnits;

    /** Из какого лимита списано: rub, gram или stars; null - рублёвый (все заявки до 23.12.2026). */
    @Column(length = 8)
    private String budgetCurrency;

    /** Заявка на вывод с GRAM-баланса: сколько GRAM списано (10 000 = 1 GRAM). Ровно это количество отправляется игроку и возвращается при отмене/отказе. */
    @Column(columnDefinition = "bigint default 0")
    private long gramSpentUnits;

    /** Сколько звёзд списано с баланса звёзд (23.12.2026); при отмене/отказе возвращаются. */
    @Column(columnDefinition = "bigint default 0")
    private long starsSpent;
}
