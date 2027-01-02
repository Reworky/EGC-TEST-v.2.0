package ru.gamebot.platform.service;

import java.time.LocalDateTime;
import org.springframework.stereotype.Component;
import ru.gamebot.platform.domain.model.AppSetting;
import ru.gamebot.platform.domain.repository.AppSettingRepository;

/** Момент первого запуска новых догонялок (02.01.2027, владелец): они работают только по событиям после него - по накопленному до деплоя рассылки нет. */
@Component
public class NudgeLaunch {

    private static final String KEY = "nudge.launch.at";

    private final AppSettingRepository settings;

    public NudgeLaunch(AppSettingRepository settings) {
        this.settings = settings;
    }

    @org.springframework.context.event.EventListener(org.springframework.boot.context.event.ApplicationReadyEvent.class)
    public void remember() {
        since();
    }

    public synchronized LocalDateTime since() {
        return settings.findById(KEY).map(s -> LocalDateTime.parse(s.getValue().trim())).orElseGet(() -> {
            AppSetting s = new AppSetting();
            LocalDateTime now = LocalDateTime.now();
            s.setKey(KEY);
            s.setValue(now.toString());
            settings.save(s);
            return now;
        });
    }
}
