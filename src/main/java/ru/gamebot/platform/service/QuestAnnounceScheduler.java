package ru.gamebot.platform.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import ru.gamebot.platform.bot.GamePlatformBot;

/** Новые спонсорские квесты -> черновик рассылки всем игрокам на согласование админа (03.12.2026). Сам ничего не рассылает. */
@Slf4j
@Component
public class QuestAnnounceScheduler {

    private final GamePlatformBot bot;

    public QuestAnnounceScheduler(@Lazy GamePlatformBot bot) {
        this.bot = bot;
    }

    @Scheduled(fixedDelay = 300_000, initialDelay = 180_000)
    public void check() {
        try {
            bot.checkNewQuestAnnouncements();
        } catch (Exception e) {
            log.warn("[QuestAnnounce] check failed", e);
        }
    }
}
