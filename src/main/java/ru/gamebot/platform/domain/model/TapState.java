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
}
