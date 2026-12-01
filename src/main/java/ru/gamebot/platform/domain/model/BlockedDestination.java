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

/** Реквизит, на который запрещён вывод (метка менеджера или админа, 01.12.2026). Действует на всех игроков. */
@Getter
@Setter
@Entity
@Table(name = "blocked_destinations")
public class BlockedDestination {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Нормализованный ключ реквизита (см. RewardService.destinationKey / starsUsernameKey). */
    @Column(name = "dest_key", length = 300, nullable = false, unique = true)
    private String destKey;

    /** Реквизит в том виде, в каком его показываем сотрудникам. */
    @Column(length = 500)
    private String shownValue;

    @Column(length = 500)
    private String reason;

    private Long createdById;

    @Column(length = 200)
    private String createdByName;

    private LocalDateTime createdAt;

    /** Заявка, из карточки которой поставили запрет. */
    private Long requestId;
}
