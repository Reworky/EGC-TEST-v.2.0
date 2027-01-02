package ru.gamebot.platform.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import ru.gamebot.platform.bot.GamePlatformBot;
import ru.gamebot.platform.domain.model.AppSetting;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.repository.AppSettingRepository;
import ru.gamebot.platform.domain.repository.ExcTransactionRepository;

/**
 * «Твои EXC можно обменять на рубли» (02.01.2027, владелец): на балансе от 1 000 EXC и игрок ещё ни разу не обменивал.
 * Первое сообщение через 3 дня после того, как бот впервые увидел такой баланс, повтор один раз ещё через 14 дней.
 * Не больше 20 в день: накопившие до деплоя расходятся порциями. Выключатель: app_settings excconvert.nudge.enabled = false.
 * Отметка excconv.&lt;userId&gt; = «шаг|время»: 0 - ждём 3 дня, 1 - первое отправлено, 2 - всё.
 */
@Slf4j
@Service
public class ExcConvertNudgeService {

    private static final String PREFIX = "excconv.";
    private static final String ENABLED_KEY = "excconvert.nudge.enabled";
    private static final int FIRST_DAYS = 3;
    private static final int SECOND_DAYS = 14;
    private static final int MAX_PER_DAY = 20;

    private final UserService userService;
    private final ExcTransactionRepository excTransactionRepository;
    private final AppSettingRepository appSettingRepository;
    private final NotificationGateService notificationGate;
    private final GamePlatformBot bot;
    private final NudgeLaunch nudgeLaunch;

    public ExcConvertNudgeService(UserService userService, ExcTransactionRepository excTransactionRepository,
                                  AppSettingRepository appSettingRepository, NotificationGateService notificationGate,
                                  @Lazy GamePlatformBot bot, NudgeLaunch nudgeLaunch) {
        this.userService = userService;
        this.excTransactionRepository = excTransactionRepository;
        this.appSettingRepository = appSettingRepository;
        this.notificationGate = notificationGate;
        this.bot = bot;
        this.nudgeLaunch = nudgeLaunch;
    }

    /** При первом запуске все, у кого EXC накоплены уже сейчас, помечаются как закрытые: рассылки по накопленному нет. */
    @org.springframework.context.event.EventListener(org.springframework.boot.context.event.ApplicationReadyEvent.class)
    public void skipAccumulated() {
        String done = PREFIX + "snapshot";
        if (appSettingRepository.findById(done).isPresent()) return;
        String now = LocalDateTime.now().toString();
        for (AppUser user : userService.allRegisteredUsers()) {
            if (user.getCoins() < RewardService.MIN_CONVERT_EXC) continue;
            if (appSettingRepository.findById(PREFIX + user.getId()).isEmpty()) mark(PREFIX + user.getId(), "2|" + now);
        }
        mark(done, now);
    }

    @Scheduled(cron = "0 0 12 * * *", zone = "Europe/Moscow")
    public void send() {
        if (appSettingRepository.findById(ENABLED_KEY).map(s -> "false".equalsIgnoreCase(String.valueOf(s.getValue()).trim())).orElse(false)) return;
        LocalDateTime now = LocalDateTime.now();
        List<AppUser> candidates = userService.allRegisteredUsers().stream()
                .filter(u -> !u.isBlocked() && u.getCoins() >= RewardService.MIN_CONVERT_EXC)
                .sorted(Comparator.comparing(AppUser::getLastActivityDate, Comparator.nullsFirst(Comparator.<LocalDate>naturalOrder())).reversed())
                .toList();
        int sent = 0;
        for (AppUser user : candidates) {
            try {
                String key = PREFIX + user.getId();
                String value = appSettingRepository.findById(key).map(AppSetting::getValue).orElse(null);
                if (value == null) {
                    if (!excTransactionRepository.existsByUserAndType(user, ExcTransactionService.CONVERT)) mark(key, "0|" + now);
                    continue;
                }
                String[] parts = value.split("\\|");
                int step = Integer.parseInt(parts[0]);
                LocalDateTime since = LocalDateTime.parse(parts[1]);
                if (step >= 2 || sent >= MAX_PER_DAY || since.isAfter(now.minusDays(step == 0 ? FIRST_DAYS : SECOND_DAYS))) continue;
                if (excTransactionRepository.existsByUserAndType(user, ExcTransactionService.CONVERT)) {
                    mark(key, "2|" + now);
                    continue;
                }
                Runnable message = bot.excConvertReminder(user);
                if (message == null || !notificationGate.tryAcquire(user, NudgeType.EXC_CONVERT)) continue;
                mark(key, (step + 1) + "|" + now); // сначала отметка: при сбое лучше пропустить, чем прислать дважды
                message.run();
                sent++;
                Thread.sleep(60);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception e) {
                log.warn("[ExcConvert] reminder failed for user {}", user.getId(), e);
            }
        }
    }

    private void mark(String key, String value) {
        AppSetting s = appSettingRepository.findById(key).orElseGet(AppSetting::new);
        s.setKey(key);
        s.setValue(value);
        appSettingRepository.save(s);
    }
}
