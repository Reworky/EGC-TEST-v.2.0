package ru.gamebot.platform.service;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import ru.gamebot.platform.bot.GamePlatformBot;
import ru.gamebot.platform.domain.model.AppSetting;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.model.RewardRequest;
import ru.gamebot.platform.domain.repository.AppSettingRepository;
import ru.gamebot.platform.domain.repository.RewardRequestRepository;

/**
 * «Ты уже получил выплату, повторим?» (02.01.2027, владелец): через 3 дня после выплаты, если с тех пор не взят ни один квест.
 * Одно сообщение на выплату, не чаще раза в 30 дней; выплаты старше 7 дней не догоняем (после деплоя не пишем всей старой базе).
 * Выключатель: app_settings payout.nudge.enabled = false. Отметка paidback.&lt;userId&gt; = время отправки.
 */
@Slf4j
@Service
public class PayoutReturnNudgeService {

    private static final String PREFIX = "paidback.";
    private static final String ENABLED_KEY = "payout.nudge.enabled";
    private static final int AFTER_DAYS = 3;
    private static final int MAX_AGE_DAYS = 7;
    private static final int PAUSE_DAYS = 30;

    private final RewardRequestRepository rewardRequestRepository;
    private final AppSettingRepository appSettingRepository;
    private final NotificationGateService notificationGate;
    private final GamePlatformBot bot;
    private final NudgeLaunch nudgeLaunch;

    public PayoutReturnNudgeService(RewardRequestRepository rewardRequestRepository, AppSettingRepository appSettingRepository,
                                    NotificationGateService notificationGate, @Lazy GamePlatformBot bot, NudgeLaunch nudgeLaunch) {
        this.rewardRequestRepository = rewardRequestRepository;
        this.appSettingRepository = appSettingRepository;
        this.notificationGate = notificationGate;
        this.bot = bot;
        this.nudgeLaunch = nudgeLaunch;
    }

    @Scheduled(cron = "0 0 14 * * *", zone = "Europe/Moscow")
    public void send() {
        if (appSettingRepository.findById(ENABLED_KEY).map(s -> "false".equalsIgnoreCase(String.valueOf(s.getValue()).trim())).orElse(false)) return;
        LocalDateTime now = LocalDateTime.now();
        // Последняя выплата каждого игрока за неделю (список по возрастанию даты - поздняя перетирает раннюю)
        Map<Long, RewardRequest> latest = new LinkedHashMap<>();
        for (RewardRequest r : rewardRequestRepository.findPaidWithdrawalsSince(now.minusDays(MAX_AGE_DAYS))) {
            latest.put(r.getUser().getId(), r);
        }
        for (RewardRequest r : latest.values()) {
            AppUser user = r.getUser();
            try {
                if (user.isBlocked() || r.getPaidAt().isAfter(now.minusDays(AFTER_DAYS)) || r.getPaidAt().isBefore(nudgeLaunch.since())) continue;
                if (user.getLastQuestTakenAt() != null && user.getLastQuestTakenAt().isAfter(r.getPaidAt())) continue;
                String key = PREFIX + user.getId();
                String value = appSettingRepository.findById(key).map(AppSetting::getValue).orElse(null);
                if (value != null && LocalDateTime.parse(value).isAfter(now.minusDays(PAUSE_DAYS))) continue;
                if (!notificationGate.tryAcquire(user, NudgeType.PAYOUT_RETURN)) continue;
                AppSetting mark = appSettingRepository.findById(key).orElseGet(AppSetting::new);
                mark.setKey(key);
                mark.setValue(now.toString());
                appSettingRepository.save(mark); // сначала отметка: при сбое лучше пропустить, чем прислать дважды
                bot.sendPayoutReturnReminder(user);
                Thread.sleep(60);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception e) {
                log.warn("[PayoutReturn] reminder failed for user {}", user.getId(), e);
            }
        }
    }
}
