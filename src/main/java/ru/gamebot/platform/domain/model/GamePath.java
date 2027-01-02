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

/** «Путь бойца» (02.01.2027): задания по званиям со скриншотами между входом в игру и «активным игроком». Одна строка на игрока и игру. */
@Getter
@Setter
@Entity
@Table(name = "game_paths", uniqueConstraints = {@UniqueConstraint(columnNames = {"telegram_id", "offer"})})
public class GamePath {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "telegram_id", nullable = false)
    private Long telegramId;

    @Column(name = "offer", nullable = false, length = 32)
    private String offer;

    @Column(name = "started_at", nullable = false)
    private LocalDateTime startedAt = LocalDateTime.now();

    /** Сколько шагов по званиям уже зачтено. */
    @Column(name = "steps_done", nullable = false, columnDefinition = "integer default 0")
    private int stepsDone;

    /** Скриншот на проверке; null - проверять нечего. */
    @Column(name = "pending_file_id", length = 255)
    private String pendingFileId;

    /** Первый присланный скриншот: админ сверяет по нему ник. */
    @Column(name = "first_file_id", length = 255)
    private String firstFileId;

    /** file_unique_id всех присланных скриншотов через «;»: одну картинку второй раз не принимаем. */
    @Column(name = "proof_ids", length = 2000)
    private String proofIds;

    /** Партнёр засчитал «активного игрока»: главная награда уже выдана. */
    @Column(name = "active_paid", nullable = false, columnDefinition = "boolean default false")
    private boolean activePaid;

    /** Партнёр отклонил: путь закрыт, начисленное остаётся. */
    @Column(name = "closed", nullable = false, columnDefinition = "boolean default false")
    private boolean closed;

    @Column(name = "last_activity_at", nullable = false)
    private LocalDateTime lastActivityAt = LocalDateTime.now();

    @Column(name = "reminders_sent", nullable = false, columnDefinition = "integer default 0")
    private int remindersSent;

    @Column(name = "deadline_reminded", nullable = false, columnDefinition = "boolean default false")
    private boolean deadlineReminded;

    /** Последний зачтённый скриншот и когда он был прислан (путь по дням: от него считается следующий срок). */
    private String lastFileId;

    private java.time.LocalDateTime lastDoneAt;
}
