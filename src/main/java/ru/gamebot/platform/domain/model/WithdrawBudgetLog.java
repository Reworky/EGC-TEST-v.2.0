package ru.gamebot.platform.domain.model;

import jakarta.persistence.*;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

/** Журнал лимита вывода: откуда он начислен и на что ушёл (02.01.2027, для проверки заявок модератором). */
@Getter
@Setter
@Entity
@Table(name = "withdraw_budget_log", indexes = @Index(name = "idx_wbudget_log_user", columnList = "userId"))
public class WithdrawBudgetLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long userId;

    /** Изменение в единицах баланса (100 = 1 ₽): плюс - начисление, минус - расход. */
    @Column(nullable = false)
    private Long units;

    @Column(length = 255)
    private String reason;

    /** Заявка на квест, за которую начислен лимит (для проверки «начислено один раз»); null у остальных записей. */
    private Long submissionId;

    /** Остаток лимита сразу после операции (единицы): по цепочке видно, менялся ли лимит мимо журнала. */
    private Long balanceAfter;

    @Column(nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();
}
