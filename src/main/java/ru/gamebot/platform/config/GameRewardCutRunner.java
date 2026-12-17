package ru.gamebot.platform.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.gamebot.platform.domain.model.AppSetting;
import ru.gamebot.platform.domain.model.Quest;
import ru.gamebot.platform.domain.repository.AppSettingRepository;
import ru.gamebot.platform.domain.repository.QuestRepository;

/**
 * Разовый пересчёт наград игровых квестов, уже лежащих в базе. Обязан идти ДО сидеров (Order 1):
 * они затем перепишут свои квесты уже уменьшенными суммами, и двойного урезания не будет.
 */
@Slf4j
@Component
@Order(1)
@RequiredArgsConstructor
public class GameRewardCutRunner implements CommandLineRunner {

    private static final String MARKER_70 = "gamereward.cut70";
    private static final String MARKER_10 = "gamereward.cut10";
    /** Какой процент от прежних литералов сидеров сейчас лежит в базе (17.12.2026): по нему считается пересчёт к GameRewardCut.PERCENT. */
    private static final String MARKER = "gamereward.percent";

    private final QuestRepository questRepository;
    private final AppSettingRepository appSettingRepository;
    private final PlatformTransactionManager transactionManager;

    @Override
    public void run(String... args) {
        try {
            new TransactionTemplate(transactionManager).executeWithoutResult(status -> cutOnce());
        } catch (Exception e) {
            log.error("[GameRewardCut] Пересчёт не выполнен, повторится при следующем старте", e);
        }
    }

    /** Ноль остаётся нулём, ненулевая награда не падает ниже 1 EXC. */
    private static long scaled(long value, double factor) {
        return value <= 0 ? value : Math.max(1L, Math.round(value * factor));
    }

    /** Какой процент от прежних литералов лежит в базе сейчас: свой маркер, иначе по старым маркерам (10 или 70), иначе 100. */
    private int currentPercent() {
        return appSettingRepository.findById(MARKER)
                .map(AppSetting::getValue)
                .map(v -> {
                    try {
                        return Integer.parseInt(v.trim());
                    } catch (NumberFormatException e) {
                        return 100;
                    }
                })
                .orElseGet(() -> appSettingRepository.existsById(MARKER_10) ? 10 : appSettingRepository.existsById(MARKER_70) ? 70 : 100);
    }

    private void cutOnce() {
        int target = GameRewardCut.PERCENT;
        int current = currentPercent();
        if (current == target) {
            return;
        }
        double factor = target / (double) current;
        int changed = 0;
        for (Quest quest : questRepository.findAll()) {
            if (quest.isSponsored() || quest.isExternalAutoApprove() || quest.getExternalOfferId() != null
                    || quest.getChannelCheckChatId() != null || !GameRewardCut.isGame(quest.getGameName())) {
                continue;
            }
            quest.setRewardCoins(scaled(quest.getRewardCoins(), factor));
            if (quest.getTargetPeriodCeiling() != null) {
                quest.setTargetPeriodCeiling(scaled(quest.getTargetPeriodCeiling(), factor));
            }
            questRepository.save(quest);
            changed++;
        }
        AppSetting marker = new AppSetting();
        marker.setKey(MARKER);
        marker.setValue(String.valueOf(target));
        appSettingRepository.save(marker);
        log.info("[GameRewardCut] Награды игровых квестов приведены к {}% (было {}%): {}", target, current, changed);
    }
}
