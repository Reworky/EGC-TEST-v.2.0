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

/** Заявка на вход в клубный канал по рекламной ссылке с одобрением (name = src_&lt;код источника&gt;).
 *  Нужна для воронки «заявка → старт бота»: бот пишет человеку в личку, пока заявка висит, и сразу одобряет её. */
@Getter
@Setter
@Entity
@Table(name = "channel_entry_leads", indexes = {
        @Index(name = "idx_channel_entry_leads_source", columnList = "sourceCode")
})
public class ChannelEntryLead {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long telegramUserId;

    @Column(nullable = false, length = 64)
    private String sourceCode;

    /** Дошло ли сообщение в личку (окно Telegram ограничено, человек мог заблокировать бота). */
    @Column(nullable = false, columnDefinition = "boolean default false")
    private boolean dmSent;

    @Column(nullable = false, columnDefinition = "boolean default false")
    private boolean approved;

    @Column(nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();
}
