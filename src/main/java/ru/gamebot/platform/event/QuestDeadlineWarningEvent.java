package ru.gamebot.platform.event;

import org.springframework.context.ApplicationEvent;

public class QuestDeadlineWarningEvent extends ApplicationEvent {

    private final Long telegramId;
    private final String questTitle;
    private final long minutesLeft;
    /** Квест «подпишись на канал»: подписка проверяется автоматически, «отправить доказательство» тут не про него. */
    private final boolean channelCheck;

    /** Квест засчитывается сам (игра или партнёр): отчёт отправлять не нужно. */
    private final boolean autoVerified;

    public QuestDeadlineWarningEvent(Object source, Long telegramId, String questTitle, long minutesLeft, boolean channelCheck, boolean autoVerified) {
        super(source);
        this.telegramId = telegramId;
        this.questTitle = questTitle;
        this.minutesLeft = minutesLeft;
        this.channelCheck = channelCheck;
        this.autoVerified = autoVerified;
    }

    public Long getTelegramId() { return telegramId; }
    public String getQuestTitle() { return questTitle; }
    public long getMinutesLeft() { return minutesLeft; }
    public boolean isChannelCheck() { return channelCheck; }
    public boolean isAutoVerified() { return autoVerified; }
}
