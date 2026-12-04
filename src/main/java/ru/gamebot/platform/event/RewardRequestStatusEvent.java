package ru.gamebot.platform.event;

import org.springframework.context.ApplicationEvent;

/** Заявка создана или сменила статус (для живой карточки статуса вывода в чате игрока, 04.12.2026). Обрабатывается после коммита. */
public class RewardRequestStatusEvent extends ApplicationEvent {
    private final Long requestId;

    public RewardRequestStatusEvent(Object source, Long requestId) {
        super(source);
        this.requestId = requestId;
    }

    public Long getRequestId() {
        return requestId;
    }
}
