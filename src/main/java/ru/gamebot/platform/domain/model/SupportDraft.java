package ru.gamebot.platform.domain.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

/** Черновик ответа поддержки (28.12.2026): игрок написал в личку Экси, Claude подготовил ответ, отправляет только владелец. */
@Getter
@Setter
@Entity
@Table(name = "support_drafts")
public class SupportDraft {

    /** Ждём, пока игрок допишет. */
    public static final String WAITING = "WAITING";
    /** Claude готовит ответ. */
    public static final String GENERATING = "GENERATING";
    /** Черновик у владельца. */
    public static final String READY = "READY";
    public static final String SENT = "SENT";
    public static final String SKIPPED = "SKIPPED";
    public static final String CANCELLED = "CANCELLED";
    public static final String EXPIRED = "EXPIRED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(length = 128)
    private String connectionId;

    /** Личка игрока: совпадает с его Telegram ID. */
    private Long chatId;

    @Column(length = 255)
    private String playerName;

    @Column(length = 4000)
    private String question;

    @Column(length = 4000)
    private String answer;

    @Column(length = 64)
    private String topic;

    @Column(length = 500)
    private String basis;

    private Boolean needsHuman;

    @Column(length = 16)
    private String status;

    /** Сообщение с кнопками в чате владельца: по ответу на него берём исправленный текст. */
    private Long cardMessageId;

    private LocalDateTime createdAt;

    private LocalDateTime lastIncomingAt;
}
