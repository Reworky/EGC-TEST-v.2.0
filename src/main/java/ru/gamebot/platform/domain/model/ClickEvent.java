package ru.gamebot.platform.domain.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

/** Журнал действий игроков, пришедших по ссылке-источнику (30.11.2026, просьба владельца: видеть, какие разделы открывают и куда уходят).
 *  Строка на каждое нажатие кнопки и сообщение боту, повторы тоже пишутся. Кого и как долго пишем - в ClickJournalService. */
@Getter
@Setter
@Entity
@Table(name = "click_events",
        indexes = {@Index(name = "idx_click_source", columnList = "source_code, created_at"),
                @Index(name = "idx_click_user", columnList = "telegram_id, created_at")})
public class ClickEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "telegram_id", nullable = false)
    private Long telegramId;

    @Column(name = "source_code", nullable = false, length = 255)
    private String sourceCode;

    /** Что видел игрок: текст нажатой кнопки или тип сообщения. */
    @Column(name = "label", nullable = false, length = 160)
    private String label;

    /** Служебный код кнопки (callback data); null для сообщений и ссылок. */
    @Column(name = "button_data", length = 160)
    private String buttonData;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();
}
