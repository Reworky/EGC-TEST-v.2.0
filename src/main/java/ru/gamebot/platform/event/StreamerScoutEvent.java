package ru.gamebot.platform.event;

import org.springframework.context.ApplicationEvent;

/** Ежедневная подборка стримеров (StreamerScoutService): готовый HTML-текст для админов. */
public class StreamerScoutEvent extends ApplicationEvent {

    private final String html;

    public StreamerScoutEvent(Object source, String html) {
        super(source);
        this.html = html;
    }

    public String getHtml() { return html; }
}
