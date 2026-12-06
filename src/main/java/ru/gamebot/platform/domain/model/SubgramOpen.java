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

/** Открытие раздела «Партнёры» в VPN-боте (06.12.2026): для сводки в аналитике (сколько игроков открыли и сколько подписок засчитано). */
@Getter
@Setter
@Entity
@Table(name = "subgram_opens", indexes = @Index(name = "idx_subgram_open_at", columnList = "opened_at"))
public class SubgramOpen {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "telegram_id", nullable = false)
    private Long telegramId;

    @Column(name = "opened_at", nullable = false)
    private LocalDateTime openedAt = LocalDateTime.now();

    /** Сколько невыполненных спонсоров было показано при открытии. */
    @Column(name = "shown_count")
    private Integer shownCount;
}
