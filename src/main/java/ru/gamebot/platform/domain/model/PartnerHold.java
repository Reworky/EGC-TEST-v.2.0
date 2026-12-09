package ru.gamebot.platform.domain.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

/** Сумма за выполненный партнёрский квест, которую партнёр ещё не подтвердил (09.12.2026, владелец): игрок видит её в строке «Ждёт подтверждения партнёра».
 *  В баланс она не входит: деньги приходят обычным путём, когда партнёр подтверждает (запись становится RELEASED). Если партнёр отклонил - REVOKED, игроку приходит объяснение.
 *  Запись уникальна по сети и ID действия: повторный постбек ничего не создаёт. */
@Getter
@Setter
@Entity
@Table(name = "partner_holds",
        uniqueConstraints = @UniqueConstraint(name = "uq_partner_hold_action", columnNames = {"network", "action_id"}),
        indexes = @Index(name = "idx_partner_hold_user", columnList = "telegram_id, hold_state"))
public class PartnerHold {

    public static final String HELD = "HELD";
    public static final String RELEASED = "RELEASED";
    public static final String REVOKED = "REVOKED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "telegram_id", nullable = false)
    private Long telegramId;

    /** Сеть: landing (афиша игр, Admitad). */
    @Column(name = "network", nullable = false, length = 24)
    private String network;

    /** ID действия в сети: тот же, что приходит в постбеке подтверждения. */
    @Column(name = "action_id", nullable = false, length = 80)
    private String actionId;

    @Column(name = "offer_key", length = 48)
    private String offerKey;

    @Column(name = "title", length = 120)
    private String title;

    /** Сумма в единицах спонсорского баланса (100 = 1 ₽). */
    @Column(name = "amount_units", nullable = false)
    private long amountUnits;

    @Column(name = "hold_state", nullable = false, length = 12)
    private String holdState = HELD;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(name = "resolved_at")
    private LocalDateTime resolvedAt;
}
