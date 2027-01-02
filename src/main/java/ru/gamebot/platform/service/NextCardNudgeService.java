package ru.gamebot.platform.service;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import ru.gamebot.platform.bot.GamePlatformBot;
import ru.gamebot.platform.domain.enums.SubmissionStatus;
import ru.gamebot.platform.domain.model.AppSetting;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.model.QuestSubmission;
import ru.gamebot.platform.domain.repository.AppSettingRepository;
import ru.gamebot.platform.domain.repository.QuestSubmissionRepository;

/**
 * Следующая карта (26.12.2026, владелец): тем, у кого карта через клуб уже подтверждена, - выбрать ещё одну из списка дебетовых.
 * Первое сообщение через 7 дней после подтверждения, второе ещё через 30 дней, если новую заявку не брал; больше не пишем.
 * Не больше 20 в день: уже накопленные держатели карт расходятся порциями. Выключатель: app_settings cardnext.enabled = false.
 */
@Slf4j
@Service
public class NextCardNudgeService {

    private static final String PREFIX = "cardnext.";
    private static final String ENABLED_KEY = "cardnext.enabled";
    private static final int FIRST_DAYS = 7;
    private static final int SECOND_DAYS = 30;
    private static final int MAX_PER_DAY = 20;

    private final QuestSubmissionRepository submissionRepository;
    private final AppSettingRepository appSettingRepository;
    private final PromoGateService gate;
    private final QuestService questService;
    private final GamePlatformBot bot;
    private final NudgeLaunch nudgeLaunch;

    public NextCardNudgeService(QuestSubmissionRepository submissionRepository, AppSettingRepository appSettingRepository,
                                PromoGateService gate, QuestService questService, @Lazy GamePlatformBot bot, NudgeLaunch nudgeLaunch) {
        this.submissionRepository = submissionRepository;
        this.appSettingRepository = appSettingRepository;
        this.gate = gate;
        this.questService = questService;
        this.bot = bot;
        this.nudgeLaunch = nudgeLaunch;
    }

    @Scheduled(cron = "0 0 13 * * *", zone = "Europe/Moscow")
    public void send() {
        if (appSettingRepository.findById(ENABLED_KEY).map(s -> "false".equalsIgnoreCase(String.valueOf(s.getValue()).trim())).orElse(false)) return;
        LocalDateTime now = LocalDateTime.now();
        // Игрок -> дата последней подтверждённой карты и сколько их
        Map<Long, LocalDateTime> confirmed = new LinkedHashMap<>();
        Map<Long, Integer> cards = new LinkedHashMap<>();
        Map<Long, AppUser> users = new LinkedHashMap<>();
        for (QuestSubmission s : submissionRepository.findAllByStatusAndCreatedAtBetween(SubmissionStatus.APPROVED, now.minusYears(2), now)) {
            if (!isCard(s)) continue;
            Long id = s.getUser().getId();
            LocalDateTime at = s.getUpdatedAt() != null ? s.getUpdatedAt() : s.getCreatedAt();
            users.put(id, s.getUser());
            cards.merge(id, 1, Integer::sum);
            confirmed.merge(id, at, (a, b) -> a.isAfter(b) ? a : b);
        }
        int sent = 0;
        for (Map.Entry<Long, LocalDateTime> e : confirmed.entrySet()) {
            if (sent >= MAX_PER_DAY) return;
            try {
                AppUser user = users.get(e.getKey());
                String key = PREFIX + user.getId();
                String value = appSettingRepository.findById(key).map(AppSetting::getValue).orElse(null);
                List<QuestSubmission> mine = submissionRepository.findAllByUserOrderByCreatedAtDesc(user);
                if (mine.stream().anyMatch(s -> isCard(s) && isOpen(s))) continue;
                int step = 1;
                if (value == null) {
                    if (e.getValue().isAfter(now.minusDays(FIRST_DAYS)) || e.getValue().isBefore(nudgeLaunch.since())) continue; // подтверждённые до деплоя не догоняем
                } else {
                    String[] parts = value.split("\\|");
                    LocalDateTime first = LocalDateTime.parse(parts[1]);
                    if (!"1".equals(parts[0]) || first.isAfter(now.minusDays(SECOND_DAYS))) continue;
                    if (mine.stream().anyMatch(s -> isCard(s) && s.getCreatedAt() != null && s.getCreatedAt().isAfter(first))) continue;
                    step = 2;
                }
                long[] offer = bot.nextCardOffer(user);
                if (offer == null || !gate.canSend(user) || !gate.record(user, NudgeType.PROMO_NEXT_CARD)) continue;
                AppSetting mark = appSettingRepository.findById(key).orElseGet(AppSetting::new);
                mark.setKey(key);
                mark.setValue(step + "|" + now);
                appSettingRepository.save(mark); // сначала отметка: при сбое лучше пропустить, чем прислать дважды
                bot.sendNextCardReminder(user, step, cards.get(user.getId()), offer[0], offer[1]);
                sent++;
                Thread.sleep(60);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception ex) {
                log.warn("[NextCard] reminder failed for user {}", e.getKey(), ex);
            }
        }
    }

    /** Банковская карта (SIM Т-Мобайл - не карта). */
    private static boolean isCard(QuestSubmission s) {
        PartnerMission pm = s.getQuest() == null ? null : PartnerMissions.forQuest(s.getQuest());
        return pm != null && !"tmobile".equals(pm.key());
    }

    private boolean isOpen(QuestSubmission s) {
        return s.getStatus() != SubmissionStatus.APPROVED && s.getStatus() != SubmissionStatus.CANCELLED
                && s.getStatus() != SubmissionStatus.REJECTED && !questService.isExpired(s);
    }
}
