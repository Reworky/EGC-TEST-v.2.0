package ru.gamebot.platform.domain.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

/** Подписка игрока на ресурс спонсора SubGram, замеченная в разделе «Партнёры» VPN-бота (06.12.2026). Одна строка на пару «игрок + ресурс»:
 *  защита от повторного учёта. Награда в основном боте (rewardedAt) подключается после модерации SubGram, пока только копится учёт. */
@Getter
@Setter
@Entity
@Table(name = "subgram_completions",
        uniqueConstraints = @UniqueConstraint(name = "uk_subgram_user_resource", columnNames = {"telegram_id", "resource_id"}),
        indexes = @Index(name = "idx_subgram_user", columnList = "telegram_id, completed_at"))
public class SubgramCompletion {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "telegram_id", nullable = false)
    private Long telegramId;

    /** resource_id из ответа SubGram (id канала или бота). */
    @Column(name = "resource_id", nullable = false, length = 128)
    private String resourceId;

    /** channel / bot / resource / smart_link. */
    @Column(name = "resource_type", length = 32)
    private String resourceType;

    @Column(name = "resource_name", length = 255)
    private String resourceName;

    @Column(name = "completed_at", nullable = false)
    private LocalDateTime completedAt = LocalDateTime.now();

    /** Когда начислена награда в основном боте; null - ещё нет (до подключения награды всегда null). */
    @Column(name = "rewarded_at")
    private LocalDateTime rewardedAt;
}
