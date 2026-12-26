package ru.gamebot.platform.domain.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDate;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

/** Состояние тапалки игрока (22.12.2026): энергия, счётчики. Одна строка на игрока; ключ - id игрока (app_users.id). */
@Entity
@Table(name = "tap_states")
@Getter
@Setter
public class TapState {

    @Id
    @Column(name = "user_id")
    private Long userId;

    /** Энергия на момент updatedAt (восстанавливается со временем, считается на сервере). */
    @Column(nullable = false)
    private double energy;

    @Column(nullable = false)
    private LocalDateTime updatedAt = LocalDateTime.now();

    @Column(nullable = false)
    private long totalTaps;

    @Column(nullable = false)
    private long totalExc;

    /** Сколько EXC начислено за тапы в день dayDate: нужен для необязательного суточного потолка (tap.daily.max). */
    @Column(nullable = false)
    private long dayExc;

    private LocalDate dayDate;

    // Улучшения за EXC (первая очередь, 26.12.2026). Поля добавлены к существующей таблице: columnDefinition с default обязателен (ddl-auto: update).
    @Column(columnDefinition = "int default 0")
    private int lvlTap;

    @Column(columnDefinition = "int default 0")
    private int lvlEnergy;

    @Column(columnDefinition = "int default 0")
    private int lvlRegen;

    /** Серия входов в тапалку: сколько дней подряд и когда забрали последнюю награду. */
    @Column(columnDefinition = "int default 0")
    private int streakDays;

    private LocalDate lastStreakDate;

    /** Шифр дня: идентификатор последнего забранного шифра и счётчик неверных попыток за день (защита от перебора). */
    @Column(length = 32)
    private String cipherId;

    @Column(columnDefinition = "int default 0")
    private int cipherTries;

    private LocalDate cipherTriesDate;
}
