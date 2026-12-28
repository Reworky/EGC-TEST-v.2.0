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

/** История лички Экси для автоответчика: что написал игрок и что ему ответили. Хранится 30 дней. */
@Getter
@Setter
@Entity
@Table(name = "support_messages", indexes = @Index(name = "idx_support_messages_chat", columnList = "chatId"))
public class SupportMessage {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private Long chatId;

    private Boolean fromPlayer;

    @Column(length = 4000)
    private String body;

    private LocalDateTime createdAt;
}
