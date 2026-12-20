package ru.gamebot.platform.config;

import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import ru.gamebot.platform.domain.model.AppSetting;
import ru.gamebot.platform.domain.repository.AppSettingRepository;
import ru.gamebot.platform.domain.repository.QuestSubmissionRepository;
import ru.gamebot.platform.service.PartnerMission;
import ru.gamebot.platform.service.PartnerMissions;
import ru.gamebot.platform.service.ShopClosureService;
import ru.gamebot.platform.service.WithdrawBudgetService;

/**
 * Разовое включение схемы «фарм + вывод на карту банка-партнёра» при деплое (20.12.2026, владелец: «чтобы деплой сам всё включил»).
 * Выполняется ОДИН РАЗ (метка farm.rollout.v1 в app_settings), чтобы потом админ мог переключать /cardlock и /shopclose вручную:
 * 1) если бюджет за карту не задан в app_settings, берёт его из переменной окружения FARM_BUDGET_DEFAULT_RUB (в git сумма не хранится);
 * 2) если бюджет так и не задан - ничего не включает (иначе у всех закрылся бы вывод) и пробует снова при следующем старте;
 * 3) открывает бюджет игрокам, у которых банк УЖЕ подтвердил карту (по одному разу на банк);
 * 4) включает замок вывода (card.lock) и закрывает магазин (shop.closed).
 * Остальное (курс 1 000 EXC = 10 ₽, игры без стен, порядок игр) включено по умолчанию в коде.
 */
@Slf4j
@Component
@Order(30)
@RequiredArgsConstructor
public class FarmRolloutRunner implements CommandLineRunner {

    private static final String MARKER = "farm.rollout.v1";

    private final AppSettingRepository appSettingRepository;
    private final WithdrawBudgetService withdrawBudgetService;
    private final ShopClosureService shopClosureService;
    private final QuestSubmissionRepository questSubmissionRepository;

    @Value("${FARM_BUDGET_DEFAULT_RUB:0}")
    private String envBudgetRub;

    /** Бюджеты по банкам одной строкой «ключ:сумма,ключ:сумма» (например otp:860,vtb:1069); живёт только в .env на сервере. */
    @Value("${FARM_BUDGETS:}")
    private String envBudgets;

    @Override
    public void run(String... args) {
        try {
            if (appSettingRepository.findById(MARKER).isPresent()) return;
            if (envBudgets != null && !envBudgets.isBlank()) {
                for (String pair : envBudgets.split(",")) {
                    String[] kv = pair.trim().split(":");
                    if (kv.length != 2 || parse(kv[1]) <= 0 || PartnerMissions.ALL.stream().noneMatch(m -> m.key().equals(kv[0].trim()))) {
                        log.warn("Farm rollout: пропущена запись FARM_BUDGETS '{}'", pair);
                        continue;
                    }
                    String key = "card.budget." + kv[0].trim();
                    if (appSettingRepository.findById(key).isEmpty()) withdrawBudgetService.saveSetting(key, String.valueOf(parse(kv[1])));
                }
            }
            if (withdrawBudgetService.maxBudgetRub() <= 0) {
                long fromEnv = parse(envBudgetRub);
                if (fromEnv > 0) withdrawBudgetService.saveSetting("card.budget.default", String.valueOf(fromEnv));
            }
            if (withdrawBudgetService.maxBudgetRub() <= 0) {
                log.warn("Farm rollout отложен: бюджет за карту не задан (FARM_BUDGET_DEFAULT_RUB или /wbudget). Замок вывода и закрытие магазина НЕ включены.");
                return;
            }
            int granted = 0;
            for (PartnerMission pm : PartnerMissions.ALL) {
                List<Long> userIds = questSubmissionRepository.findApprovedUserIdsByGame(pm.gameName());
                for (Long userId : userIds) {
                    try {
                        if (withdrawBudgetService.grantForMission(userId, pm.gameName()) > 0) granted++;
                    } catch (Exception e) {
                        log.warn("Farm rollout: grant failed for {} / {}", userId, pm.gameName(), e);
                    }
                }
            }
            withdrawBudgetService.saveSetting("farm.rollout.at", java.time.LocalDateTime.now().toString()); // заявки, взятые до этого момента, идут по старой схеме наград
            withdrawBudgetService.saveSetting(WithdrawBudgetService.LOCK_KEY, "true");
            shopClosureService.set(true);
            AppSetting marker = new AppSetting();
            marker.setKey(MARKER);
            marker.setValue("done");
            appSettingRepository.save(marker);
            log.info("Farm rollout выполнен: замок вывода включён, магазин закрыт, бюджет открыт подтверждённым картам: {}", granted);
        } catch (Exception e) {
            log.error("Farm rollout failed", e);
        }
    }

    private static long parse(String s) {
        try { return s == null ? 0 : Long.parseLong(s.trim()); } catch (NumberFormatException e) { return 0; }
    }
}
