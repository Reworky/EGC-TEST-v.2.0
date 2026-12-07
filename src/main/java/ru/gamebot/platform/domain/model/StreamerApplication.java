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

/** Заявка стримера на стрим-пакет (07.12.2026): подаётся в боте (start=streamer), админ подключает или отклоняет одной кнопкой. */
@Getter
@Setter
@Entity
@Table(name = "streamer_applications")
public class StreamerApplication {

    public static final String PENDING = "PENDING";
    public static final String APPROVED = "APPROVED";
    public static final String REJECTED = "REJECTED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "telegram_id", nullable = false)
    private Long telegramId;

    /** Ссылка на канал или стрим. */
    @Column(name = "channel_link", length = 300)
    private String channelLink;

    /** Средний онлайн или охват (как написал заявитель). */
    @Column(name = "audience", length = 100)
    private String audience;

    /** Желаемый ник для ссылки (латиница, нижний регистр). */
    @Column(name = "slug", nullable = false, length = 32)
    private String slug;

    @Column(name = "status", nullable = false, length = 16, columnDefinition = "varchar(16) default 'PENDING'")
    private String status = PENDING;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();
}
