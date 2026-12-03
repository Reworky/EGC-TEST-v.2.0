package ru.gamebot.platform.event;

import org.springframework.context.ApplicationEvent;

/** Стрим-пакет (03.12.2026): стримеру-партнёру начислены рубли за активного зрителя (3 квеста + 3 дня в клубе). */
public class StreamerActiveRewardEvent extends ApplicationEvent {

    private final Long streamerTelegramId;
    private final String viewerNickname;
    private final long rub;

    public StreamerActiveRewardEvent(Object source, Long streamerTelegramId, String viewerNickname, long rub) {
        super(source);
        this.streamerTelegramId = streamerTelegramId;
        this.viewerNickname = viewerNickname;
        this.rub = rub;
    }

    public Long getStreamerTelegramId() { return streamerTelegramId; }
    public String getViewerNickname() { return viewerNickname; }
    public long getRub() { return rub; }
}
