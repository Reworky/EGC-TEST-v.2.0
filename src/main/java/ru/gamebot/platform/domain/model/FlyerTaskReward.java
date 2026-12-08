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

/** Награда за выполненное задание Flyer (FlyWebTasks, 05.12.2026): одна строка на signature задания - защита от двойного начисления. */
@Getter
@Setter
@Entity
@Table(name = "flyer_task_rewards", indexes = {@Index(name = "idx_flyer_reward_user", columnList = "telegram_id, created_at")})
public class FlyerTaskReward {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "signature", nullable = false, unique = true, length = 255)
    private String signature;

    @Column(name = "telegram_id", nullable = false)
    private Long telegramId;

    /** Тип задания от Flyer: subscribe channel, start bot и т. д. */
    @Column(name = "task", length = 64)
    private String task;

    /** Сколько Flyer платит нам за задание, ₽. */
    @Column(name = "price_rub", nullable = false, columnDefinition = "double default 0")
    private double priceRub;

    @Column(name = "reward_exc", nullable = false, columnDefinition = "bigint default 0")
    private long rewardExc;

    /** Выплата игроку на рублёвый баланс в единицах баланса (100 = 1 ₽): доля от цены задания (с 06.12.2026, сейчас 50%; раньше платили 100 EXC). */
    @Column(name = "reward_units", nullable = false, columnDefinition = "bigint default 0")
    private long rewardUnits;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    /** Когда игроку отправлено сообщение об этой награде; null - не отправлялось или начислено до 08.12.2026 (тогда отметки не было). */
    @Column(name = "notified_at")
    private LocalDateTime notifiedAt;
}
