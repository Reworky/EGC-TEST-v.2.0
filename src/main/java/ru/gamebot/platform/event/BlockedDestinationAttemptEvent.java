package ru.gamebot.platform.event;

import org.springframework.context.ApplicationEvent;
import ru.gamebot.platform.domain.model.AppUser;

/** Игрок попытался вывести на запрещённый реквизит: заявка не создана, админов нужно предупредить (GamePlatformBot.onBlockedDestinationAttempt). */
public class BlockedDestinationAttemptEvent extends ApplicationEvent {

    private final AppUser user;
    private final String destination;
    private final String reason;

    public BlockedDestinationAttemptEvent(Object source, AppUser user, String destination, String reason) {
        super(source);
        this.user = user;
        this.destination = destination;
        this.reason = reason;
    }

    public AppUser getUser() { return user; }
    public String getDestination() { return destination; }
    public String getReason() { return reason; }
}
