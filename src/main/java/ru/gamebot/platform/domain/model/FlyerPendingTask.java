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

/** Задание Flyer в статусе waiting (выполнено, оплата в течение 24 ч, 17.12.2026). get_completed_tasks отдаёт только задания текущего «закрепления»
 *  (attached_at = последнее открытие игроком приложения заданий), поэтому ожидающая подписка пропадала из списка раньше, чем становилась complete.
 *  Запоминаем signature и добиваем её запросом check_task, пока не станет complete (или не потеряет силу). */
@Getter
@Setter
@Entity
@Table(name = "flyer_pending_tasks")
public class FlyerPendingTask {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "signature", nullable = false, unique = true, length = 255)
    private String signature;

    @Column(name = "telegram_id", nullable = false)
    private Long telegramId;

    @Column(name = "task", length = 64)
    private String task;

    @Column(name = "price_rub", nullable = false, columnDefinition = "double default 0")
    private double priceRub;

    @Column(name = "first_seen_at", nullable = false)
    private LocalDateTime firstSeenAt = LocalDateTime.now();

    @Column(name = "last_checked_at")
    private LocalDateTime lastCheckedAt;
}
