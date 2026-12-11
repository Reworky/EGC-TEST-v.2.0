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

    private static final String MARKER = "gamereward.cut70";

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

    private void cutOnce() {
        if (appSettingRepository.existsById(MARKER)) {
            return;
        }
        int changed = 0;
        for (Quest quest : questRepository.findAll()) {
            if (quest.isSponsored() || quest.isExternalAutoApprove() || quest.getExternalOfferId() != null
                    || quest.getChannelCheckChatId() != null || !GameRewardCut.isGame(quest.getGameName())) {
                continue;
            }
            quest.setRewardCoins(GameRewardCut.apply(quest.getGameName(), quest.getRewardCoins()));
            if (quest.getTargetPeriodCeiling() != null) {
                quest.setTargetPeriodCeiling(GameRewardCut.apply(quest.getGameName(), quest.getTargetPeriodCeiling()));
            }
            questRepository.save(quest);
            changed++;
        }
        AppSetting marker = new AppSetting();
        marker.setKey(MARKER);
        marker.setValue(String.valueOf(changed));
        appSettingRepository.save(marker);
        log.info("[GameRewardCut] Уменьшены награды игровых квестов: {}", changed);
    }
}
