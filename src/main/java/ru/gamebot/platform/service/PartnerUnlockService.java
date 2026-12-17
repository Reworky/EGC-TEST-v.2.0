package ru.gamebot.platform.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import ru.gamebot.platform.domain.model.AppSetting;
import ru.gamebot.platform.domain.repository.AppSettingRepository;
import ru.gamebot.platform.domain.repository.QuestSubmissionRepository;

/**
 * Условие открытия обмена EXC на рубли и вывода в звёзды (17.12.2026, владелец): игрок выполнил N квестов от партнёров
 * (спонсорские и игровые партнёры; без подписок на каналы и без заданий Flyer) либо оформил карту банка-партнёра.
 * Число N - app_settings 'exc.unlock.partner.quests', по умолчанию 3. Ничего не начисляет и не списывает.
 */
@Service
@RequiredArgsConstructor
public class PartnerUnlockService {

    private static final String COUNT_KEY = "exc.unlock.partner.quests";
    private static final int DEFAULT_REQUIRED = 3;

    private final QuestSubmissionRepository questSubmissionRepository;
    private final AppSettingRepository appSettingRepository;

    /** Сколько квестов от партнёров нужно выполнить. */
    public int required() {
        return appSettingRepository.findById(COUNT_KEY)
                .map(AppSetting::getValue)
                .map(v -> {
                    try {
                        return Math.max(1, Integer.parseInt(v.trim()));
                    } catch (NumberFormatException e) {
                        return DEFAULT_REQUIRED;
                    }
                })
                .orElse(DEFAULT_REQUIRED);
    }

    /** Сколько разных квестов от партнёров игрок уже выполнил. */
    public long done(Long userId) {
        return questSubmissionRepository.countApprovedPartnerQuests(userId);
    }

    /** Карта банка-партнёра оформлена и бонус банка выплачен. */
    public boolean bankBonusPaid(Long userId) {
        for (WithdrawalPartners.Bank bank : WithdrawalPartners.ALL) {
            if (questSubmissionRepository.countBonusPaid(userId, bank.mission().gameName()) > 0) return true;
        }
        return false;
    }

    /** Вывод открыт: карта банка-партнёра или нужное число квестов от партнёров. */
    public boolean isUnlocked(Long userId) {
        return bankBonusPaid(userId) || done(userId) >= required();
    }

    /** Текст-пояснение для игрока: сколько выполнено из скольких. */
    public String progressText(Long userId) {
        return "выполнено " + Math.min(done(userId), required()) + " из " + required();
    }
}
