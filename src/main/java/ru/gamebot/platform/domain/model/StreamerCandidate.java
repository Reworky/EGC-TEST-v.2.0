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

/** Небольшой стример с Twitch, найденный StreamerScoutService: кандидат в партнёры. Админам показывается один раз (sentAt). */
@Getter
@Setter
@Entity
@Table(name = "streamer_candidates")
public class StreamerCandidate {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "login", nullable = false, unique = true, length = 64)
    private String login;

    @Column(name = "display_name", length = 128)
    private String displayName;

    @Column(name = "game", length = 64)
    private String game;

    /** Сумма зрителей по всем замерам: вместе с seenCount даёт средний онлайн. */
    @Column(name = "viewers_sum", nullable = false, columnDefinition = "bigint default 0")
    private long viewersSum;

    @Column(name = "seen_count", nullable = false, columnDefinition = "int default 0")
    private int seenCount;

    @Column(name = "last_seen_at")
    private LocalDateTime lastSeenAt;

    /** Когда показали админам; null - ещё в очереди. */
    @Column(name = "sent_at")
    private LocalDateTime sentAt;
}
