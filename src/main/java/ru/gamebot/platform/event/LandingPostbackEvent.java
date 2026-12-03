package ru.gamebot.platform.event;

import java.util.Map;
import org.springframework.context.ApplicationEvent;

/** Афиша игр переслала постбек игрового партнёра (03.12.2026, просьба владельца): сообщить админам (слушает GamePlatformBot).
 *  Поля приходят от лендинга как есть: status, tg, program, action, payout, id, reward. Названия сети в боте нет намеренно. */
public class LandingPostbackEvent extends ApplicationEvent {

    private final Map<String, String> fields;

    public LandingPostbackEvent(Object source, Map<String, String> fields) {
        super(source);
        this.fields = fields;
    }

    public String get(String name) {
        String v = fields.get(name);
        return v == null || v.isBlank() ? null : v.trim();
    }
}
