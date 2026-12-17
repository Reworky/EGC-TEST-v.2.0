package ru.gamebot.platform.event;

import java.util.List;
import org.springframework.context.ApplicationEvent;

/** Автокик афк из отряда (SquadInactivityService): WARNING - предупреждение игроку, KICKED - игрок исключён, CAPTAIN_SUMMARY - капитану список исключённых. */
public class SquadInactivityEvent extends ApplicationEvent {

    public enum Kind { WARNING, KICKED, CAPTAIN_SUMMARY, WARNING_CAPTAIN, CAPTAIN_REMOVED, NEW_CAPTAIN }

    private final Kind kind;
    private final Long telegramId;
    private final String squadName;
    private final List<String> names;

    public SquadInactivityEvent(Object source, Kind kind, Long telegramId, String squadName, List<String> names) {
        super(source);
        this.kind = kind;
        this.telegramId = telegramId;
        this.squadName = squadName;
        this.names = names;
    }

    public Kind getKind() { return kind; }
    public Long getTelegramId() { return telegramId; }
    public String getSquadName() { return squadName; }
    public List<String> getNames() { return names; }
}
