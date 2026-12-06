package ru.gamebot.platform.domain.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

/** Когда игрок последний раз открывал «Задания партнёров» (Flyer): по ним фоновая проверка ищет выполненные задания. */
@Getter
@Setter
@Entity
@Table(name = "flyer_visits")
public class FlyerVisit {

    @Id
    @Column(name = "telegram_id")
    private Long telegramId;

    @Column(name = "opened_at", nullable = false)
    private LocalDateTime openedAt = LocalDateTime.now();

    /** Когда последний раз отправляли напоминание «Новые задания партнёров» (null - ещё не отправляли). */
    @Column(name = "last_reminded_at")
    private LocalDateTime lastRemindedAt;
}
