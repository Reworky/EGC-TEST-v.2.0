package ru.gamebot.platform.service;

import java.time.LocalDateTime;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import ru.gamebot.platform.bot.GamePlatformBot;
import ru.gamebot.platform.domain.model.AppSetting;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.model.ExcTransaction;
import ru.gamebot.platform.domain.repository.AppSettingRepository;
import ru.gamebot.platform.domain.repository.ExcTransactionRepository;

/**
 * Напоминание про вывод (02.01.2027, владелец): EXC обменяны, деньги лежат, открытой заявки нет - «можно вывести» либо, если лимит 0, «открой лимит».
 * Первое сообщение через 3 дня после последнего обмена, повтор один раз ещё через 14 дней. Не больше 20 в день.
 * Выключатель: app_settings withdraw.nudge.enabled = false. Отметка wdrem.&lt;userId&gt; = «шаг|время».
 */
@Slf4j
@Service
public class WithdrawReadyNudgeService {

    private static final String PREFIX = "wdrem.";
    private static final String ENABLED_KEY = "withdraw.nudge.enabled";
    private static final int FIRST_DAYS = 3;
    private static final int SECOND_DAYS = 14;
    private static final int MAX_PER_DAY = 20;

    private final UserService userService;
    private final ExcTransactionRepository excTransactionRepository;
    private final AppSettingRepository appSettingRepository;
    private final NotificationGateService notificationGate;
    private final GamePlatformBot bot;
    private final NudgeLaunch nudgeLaunch;

    public WithdrawReadyNudgeService(UserService userService, ExcTransactionRepository excTransactionRepository,
                                     AppSettingRepository appSettingRepository, NotificationGateService notificationGate,
                                     @Lazy GamePlatformBot bot, NudgeLaunch nudgeLaunch) {
        this.userService = userService;
        this.excTransactionRepository = excTransactionRepository;
        this.appSettingRepository = appSettingRepository;
        this.notificationGate = notificationGate;
        this.bot = bot;
        this.nudgeLaunch = nudgeLaunch;
    }

    @Scheduled(cron = "0 30 12 * * *", zone = "Europe/Moscow")
    public void send() {
        if (appSettingRepository.findById(ENABLED_KEY).map(s -> "false".equalsIgnoreCase(String.valueOf(s.getValue()).trim())).orElse(false)) return;
        LocalDateTime now = LocalDateTime.now();
        List<AppUser> candidates = userService.allRegisteredUsers().stream()
                .filter(u -> !u.isBlocked() && (u.getSponsorCoins() > 0 || u.getGramUnits() > 0 || u.getStarsBalance() > 0))
                .toList();
        int sent = 0;
        for (AppUser user : candidates) {
            if (sent >= MAX_PER_DAY) return;
            try {
                String key = PREFIX + user.getId();
                String value = appSettingRepository.findById(key).map(AppSetting::getValue).orElse(null);
                int step = 0;
                if (value != null) {
                    String[] parts = value.split("\\|");
                    step = Integer.parseInt(parts[0]);
                    if (step >= 2 || LocalDateTime.parse(parts[1]).isAfter(now.minusDays(SECOND_DAYS))) continue;
                }
                LocalDateTime exchanged = excTransactionRepository.findFirstByUserAndTypeOrderByCreatedAtDesc(user, ExcTransactionService.CONVERT)
                        .map(ExcTransaction::getCreatedAt).orElse(null);
                if (exchanged == null || exchanged.isAfter(now.minusDays(FIRST_DAYS)) || exchanged.isBefore(nudgeLaunch.since())) continue; // обмены до деплоя не догоняем
                Runnable message = bot.withdrawReminder(user);
                if (message == null || !notificationGate.tryAcquire(user, NudgeType.WITHDRAW_READY)) continue;
                AppSetting mark = appSettingRepository.findById(key).orElseGet(AppSetting::new);
                mark.setKey(key);
                mark.setValue((step + 1) + "|" + now);
                appSettingRepository.save(mark); // сначала отметка: при сбое лучше пропустить, чем прислать дважды
                message.run();
                sent++;
                Thread.sleep(60);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception e) {
                log.warn("[WithdrawReady] reminder failed for user {}", user.getId(), e);
            }
        }
    }
}
