package ru.gamebot.platform.domain.model;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/** Заявка на кэшбэк за VPN по партнёрской ссылке (11.12.2026): игрок прислал чек, админ сверяет с кабинетом партнёрки и одобряет или отклоняет. */
@Getter
@Setter
@Entity
@Table(name = "vpn_cashback_claims")
public class VpnCashbackClaim {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "telegram_id", nullable = false)
    private Long telegramId;

    @Column(name = "period_months", nullable = false)
    private int periodMonths;

    /** Сколько EXC переносится на рублёвый баланс (100 EXC = 1 ₽). */
    @Column(name = "exc_amount", nullable = false)
    private long excAmount;

    @Column(name = "receipt_file_id", nullable = false, length = 300)
    private String receiptFileId;

    /** Постоянный id файла в Telegram: один и тот же чек второй раз не принимается. */
    @Column(name = "receipt_unique_id", nullable = false, length = 100)
    private String receiptUniqueId;

    /** PENDING, APPROVED, REJECTED. */
    @Column(nullable = false, length = 16)
    private String status;

    private LocalDateTime createdAt;

    private LocalDateTime decidedAt;
}
