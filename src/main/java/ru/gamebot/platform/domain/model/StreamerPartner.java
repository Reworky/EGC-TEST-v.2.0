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

/** Стример-партнёр («стрим-пакет», решение владельца 03.12.2026): личная ссылка t.me/<бот>?start=s_<slug>.
 *  Зритель по ней приходит как реферал стримера, но при активации получает подарок (app_settings streamer.viewerGift) вместо обычных 500 EXC.
 *  Статус выдаёт админ; у стримера в главном меню появляется кнопка «🎙 Партнёр» со ссылкой и статистикой. */
@Getter
@Setter
@Entity
@Table(name = "streamer_partners")
public class StreamerPartner {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "telegram_id", nullable = false, unique = true)
    private Long telegramId;

    /** Ник в ссылке: латиница/цифры/_, в нижнем регистре. */
    @Column(name = "slug", nullable = false, unique = true, length = 32)
    private String slug;

    /** Как ник показывается зрителям («Подарок от …»). */
    @Column(name = "display_name", nullable = false, length = 64)
    private String displayName;

    @Column(name = "active", nullable = false, columnDefinition = "boolean default true")
    private boolean active = true;

    /** Переходы по ссылке (каждый /start s_…, повторы тоже). */
    @Column(name = "clicks", nullable = false, columnDefinition = "bigint default 0")
    private long clicks;

    /** Сколько рублей стример получил за активных зрителей (на рублёвый баланс). */
    @Column(name = "earned_rub", nullable = false, columnDefinition = "bigint default 0")
    private long earnedRub;

    /** За скольких активных зрителей уже заплачено рублями. */
    @Column(name = "paid_active", nullable = false, columnDefinition = "bigint default 0")
    private long paidActive;

    /** Какое меню видит стример: STREAMER - кабинет стримера, GAME - обычный игровой аккаунт (переключается кнопкой). */
    @Column(name = "view_mode", nullable = false, length = 10, columnDefinition = "varchar(10) default 'STREAMER'")
    private String viewMode = "STREAMER";

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();
}
