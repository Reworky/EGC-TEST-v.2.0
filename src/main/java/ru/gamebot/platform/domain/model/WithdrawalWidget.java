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

/** Живая карточка статуса заявки на вывод в чате игрока (HTML-виджет Telegram, 04.12.2026): какое сообщение обновлять. */
@Getter
@Setter
@Entity
@Table(name = "withdrawal_widgets")
public class WithdrawalWidget {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "request_id", nullable = false, unique = true)
    private Long requestId;

    @Column(name = "chat_id", nullable = false)
    private Long chatId;

    @Column(name = "message_id", nullable = false)
    private Integer messageId;

    /** Последний показанный статус (PENDING, IN_PROGRESS, APPROVED, REJECTED, CANCELLED). */
    @Column(name = "shown_status", length = 20)
    private String shownStatus;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
