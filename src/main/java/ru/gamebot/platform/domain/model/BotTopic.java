package ru.gamebot.platform.domain.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

/** Раздел (тема) в личке игрока с ботом: номер темы Telegram для раздела «Квесты», «Магазин и выводы», «Поддержка» (пилот 03.12.2026). */
@Getter
@Setter
@Entity
@Table(name = "bot_topics", uniqueConstraints = @UniqueConstraint(columnNames = {"telegram_id", "section"}))
public class BotTopic {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "telegram_id", nullable = false)
    private Long telegramId;

    /** QUESTS, SHOP, SUPPORT. */
    @Column(name = "section", length = 20, nullable = false)
    private String section;

    @Column(name = "thread_id", nullable = false)
    private Integer threadId;

    private LocalDateTime createdAt;
}
