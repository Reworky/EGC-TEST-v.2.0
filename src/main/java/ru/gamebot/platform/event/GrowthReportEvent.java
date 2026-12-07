package ru.gamebot.platform.event;

import org.springframework.context.ApplicationEvent;

/** Недельный отчёт по росту (GrowthReportService): готовый HTML-текст для админов. */
public class GrowthReportEvent extends ApplicationEvent {

    private final String reportHtml;

    public GrowthReportEvent(Object source, String reportHtml) {
        super(source);
        this.reportHtml = reportHtml;
    }

    public String getReportHtml() { return reportHtml; }
}
