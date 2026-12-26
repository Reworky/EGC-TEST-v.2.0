package ru.gamebot.platform.service;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import ru.gamebot.platform.bot.GamePlatformBot;
import ru.gamebot.platform.domain.model.AppSetting;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.model.Quest;
import ru.gamebot.platform.domain.repository.AppSettingRepository;
import ru.gamebot.platform.domain.repository.AppUserRepository;
import ru.gamebot.platform.domain.repository.QuestRepository;

/**
 * «Загляни в игру» (26.12.2026, владелец): через 3 дня после «квест засчитан» по игре партнёра - чтобы игрок вернулся в игру.
 * Один раз на игрока и игру. Отметка ставится в момент зачёта, поэтому прошлые зачёты (до обновления) не рассылаются.
 * Выключатель: app_settings gameplay.nudge.enabled = false.
 */
@Slf4j
@Service
public class GamePlayNudgeService {

    private static final String PREFIX = "gplay.";
    private static final String WAIT = "wait|";
    private static final String DONE = "done|";
    private static final String ENABLED_KEY = "gameplay.nudge.enabled";
    private static final ZoneId MSK = ZoneId.of("Europe/Moscow");
    private static final int DELAY_DAYS = 3;
    /** Не отправилось за неделю (лимит частоты, выключатель) - уже неактуально. */
    private static final int MAX_AGE_DAYS = 7;
    private static final int MAX_PER_RUN = 100;

    private final AppSettingRepository appSettingRepository;
    private final AppUserRepository appUserRepository;
    private final QuestRepository questRepository;
    private final NotificationGateService notificationGate;
    private final GamePlatformBot bot;

    public GamePlayNudgeService(AppSettingRepository appSettingRepository, AppUserRepository appUserRepository, QuestRepository questRepository,
                                NotificationGateService notificationGate, @Lazy GamePlatformBot bot) {
        this.appSettingRepository = appSettingRepository;
        this.appUserRepository = appUserRepository;
        this.questRepository = questRepository;
        this.notificationGate = notificationGate;
        this.bot = bot;
    }

    /** Квест по игре партнёра засчитан. offerKey - ID квеста или ключ из постбека (amazing_donat, gta5rp_ru). Ошибка здесь не должна ломать начисление. */
    public void counted(Long telegramId, String offerKey) {
        try {
            String offer = baseOffer(offerKey);
            if (telegramId == null || offer == null || "yandexplus".equals(offer)) return; // подписка, а не игра
            String key = PREFIX + telegramId + "." + offer;
            if (appSettingRepository.existsById(key)) return;
            put(key, WAIT + LocalDateTime.now());
        } catch (Exception e) {
            log.warn("[GamePlay] mark failed for {} {}", telegramId, offerKey, e);
        }
    }

    /** Партнёр отклонил квест: напоминать не о чем. */
    public void cancel(Long telegramId, String offerKey) {
        try {
            String offer = baseOffer(offerKey);
            if (telegramId == null || offer == null) return;
            appSettingRepository.findById(PREFIX + telegramId + "." + offer)
                    .filter(s -> s.getValue() != null && s.getValue().startsWith(WAIT))
                    .ifPresent(s -> put(s.getKey(), DONE + LocalDateTime.now()));
        } catch (Exception e) {
            log.warn("[GamePlay] cancel failed for {} {}", telegramId, offerKey, e);
        }
    }

    private static String baseOffer(String offerKey) {
        if (offerKey == null || offerKey.isBlank()) return null;
        String offer = offerKey.trim();
        if (offer.startsWith("sacralium1")) return "sacralium";
        int cut = offer.indexOf('_');
        return cut > 0 ? offer.substring(0, cut) : offer;
    }

    @Scheduled(fixedDelay = 1_800_000, initialDelay = 360_000)
    public void send() {
        int hour = ZonedDateTime.now(MSK).getHour();
        if (hour < 10 || hour >= 21) return;
        if (appSettingRepository.findById(ENABLED_KEY).map(s -> "false".equalsIgnoreCase(String.valueOf(s.getValue()).trim())).orElse(false)) return;
        LocalDateTime now = LocalDateTime.now();
        int sent = 0;
        for (AppSetting mark : appSettingRepository.findByKeyStartingWithAndValueStartingWith(PREFIX, WAIT)) {
            if (sent >= MAX_PER_RUN) return;
            try {
                LocalDateTime countedAt = LocalDateTime.parse(mark.getValue().substring(WAIT.length()));
                if (countedAt.isAfter(now.minusDays(DELAY_DAYS))) continue;
                String[] parts = mark.getKey().substring(PREFIX.length()).split("\\.", 2);
                AppUser user = appUserRepository.findByTelegramId(Long.parseLong(parts[0])).orElse(null);
                Quest quest = questRepository.findFirstByExternalAutoApproveTrueAndActiveTrueAndExternalNetworkAndExternalOfferId("landing", parts[1]).orElse(null);
                if (user == null || user.isBlocked() || quest == null || countedAt.isBefore(now.minusDays(MAX_AGE_DAYS))) {
                    put(mark.getKey(), DONE + now);
                    continue;
                }
                if (!notificationGate.tryAcquire(user, NudgeType.GAME_PLAY)) continue; // повтор на следующем тике
                put(mark.getKey(), DONE + now); // сначала отметка: при сбое лучше пропустить, чем прислать дважды
                bot.sendGamePlayNudge(user, quest);
                sent++;
                Thread.sleep(60);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception e) {
                log.warn("[GamePlay] nudge failed for {}", mark.getKey(), e);
            }
        }
    }

    private void put(String key, String value) {
        AppSetting s = appSettingRepository.findById(key).orElseGet(AppSetting::new);
        s.setKey(key);
        s.setValue(value);
        appSettingRepository.save(s);
    }
}
