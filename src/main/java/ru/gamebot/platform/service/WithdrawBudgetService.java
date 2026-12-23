package ru.gamebot.platform.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.repository.AppSettingRepository;
import ru.gamebot.platform.domain.repository.AppUserRepository;

/** Бюджет вывода рублей (20.12.2026, схема «фарм + вывод на карту банка-партнёра»): рубли выводятся только в пределах бюджета, который
 *  открывает подтверждённая банком карта (админ отмечает выплату банка). Суммы по банкам - в app_settings (card.budget.<ключ миссии>,
 *  card.budget.default), в код и git не зашиты. Выключатель замка: app_settings 'card.lock' = true (по умолчанию выключен: тогда ничего не меняется,
 *  бюджет при этом копится). Единицы - как у спонсорского баланса: 100 = 1 ₽. */
@Slf4j
@Service
@RequiredArgsConstructor
public class WithdrawBudgetService {

    private final AppSettingRepository appSettingRepository;
    private final AppUserRepository appUserRepository;
    private final ru.gamebot.platform.domain.repository.QuestSubmissionRepository questSubmissionRepository;

    public static final String LOCK_KEY = "card.lock";

    public String setting(String key) {
        return appSettingRepository.findById(key).map(ru.gamebot.platform.domain.model.AppSetting::getValue).orElse(null);
    }

    public void saveSetting(String key, String value) {
        ru.gamebot.platform.domain.model.AppSetting s = new ru.gamebot.platform.domain.model.AppSetting();
        s.setKey(key);
        s.setValue(value);
        appSettingRepository.save(s);
    }

    public boolean lockOn() {
        return "true".equalsIgnoreCase(String.valueOf(setting(LOCK_KEY)).trim());
    }

    /** Бюджет за карту миссии, ₽ (0 - не задан). */
    public long missionBudgetRub(PartnerMission pm) {
        if (pm == null || ("tmobile".equals(pm.key()) || "mtsmoney".equals(pm.key()))) return 0; // SIM Т-Мобайл - не карта, бюджет вывода не открывает (20.12.2026)
        long v = parse(setting("card.budget." + pm.key()));
        if (v <= 0) v = parse(setting("card.budget.default"));
        v = Math.max(0, v);
        // 20.12.2026 (владелец): суммы для игрока круглые - до ближайших 50 ₽; тем же числом бюджет и открывается
        return v < 50 ? v : Math.round(v / 50.0) * 50L;
    }

    /** Самый большой бюджет за карту среди банков, ₽ - для строки «откроется до N ₽». */
    public long maxBudgetRub() {
        long max = 0;
        for (PartnerMission pm : PartnerMissions.ALL) max = Math.max(max, missionBudgetRub(pm));
        return max;
    }

    /** Открыть бюджет за подтверждённую карту. Возвращает открытые рубли (0 - бюджет за этот банк не задан). */
    @Transactional
    public long grantForMission(Long userId, String gameName) {
        PartnerMission pm = PartnerMissions.ALL.stream().filter(m -> m.gameName().equals(gameName)).findFirst().orElse(null);
        long rub = missionBudgetRub(pm);
        if (rub <= 0) return 0;
        String currency = currencyFor(userId, gameName);
        add(userId, rub * 100L, currency);
        log.info("Withdraw budget +{} RUB for user {} ({}, {})", rub, userId, gameName, currency);
        return rub;
    }

    public static final String SPONSOR_QUEST_KEY = "card.budget.sponsorquests";

    /** Рубли за спонсорские квесты в лимит вывода 1:1 (22.12.2026, владелец): деньги платит партнёр, поэтому заработанное на спонсорских можно вывести.
     *  Включено по умолчанию; выключатель app_settings 'card.budget.sponsorquests' = false. Квесты банковских карт сюда не входят: их бюджет открывает grantForMission.
     *  Только для новых начислений, задним числом лимит не выдаётся. units - в единицах баланса (100 = 1 ₽). */
    @Transactional
    public long grantForSponsorQuest(Long userId, String gameName, long units) {
        if (units <= 0 || "false".equalsIgnoreCase(String.valueOf(setting(SPONSOR_QUEST_KEY)).trim())) return 0; // по умолчанию включено, выключает только явное false
        boolean bank = gameName != null && PartnerMissions.ALL.stream().anyMatch(m -> gameName.equals(m.gameName()));
        if (bank) return 0;
        appUserRepository.addWithdrawBudget(userId, units);
        log.info("Withdraw budget +{} units for user {} (sponsor quest {})", units, userId, gameName);
        return units;
    }

    /** Ручная выдача/списание бюджета админом, ₽ (может быть отрицательным; ниже нуля не уходит). Возвращает новый остаток в единицах. */
    @Transactional
    public long adjust(Long userId, long rub) {
        if (rub >= 0) {
            appUserRepository.addWithdrawBudget(userId, rub * 100L);
        } else {
            long cur = budgetUnits(userId);
            appUserRepository.addWithdrawBudget(userId, -Math.min(cur, -rub * 100L));
        }
        return budgetUnits(userId);
    }

    /** Рублёвый лимит (карты без выбранной валюты, спонсорские квесты, ручная выдача, покупки за рубли). */
    public long budgetUnits(Long userId) {
        Long v = appUserRepository.withdrawBudgetOf(userId);
        return v == null ? 0 : Math.max(0, v);
    }

    /** Лимит валюты rub, gram или stars - всегда в рублёвых единицах. Лимиты раздельные (23.12.2026, владелец). */
    public long budgetUnits(Long userId, String currency) {
        if ("gram".equals(currency)) {
            Long v = appUserRepository.withdrawBudgetGramOf(userId);
            return v == null ? 0 : Math.max(0, v);
        }
        if ("stars".equals(currency)) {
            Long v = appUserRepository.withdrawBudgetStarsOf(userId);
            return v == null ? 0 : Math.max(0, v);
        }
        return budgetUnits(userId);
    }

    public long totalUnits(Long userId) {
        return budgetUnits(userId) + budgetUnits(userId, "gram") + budgetUnits(userId, "stars");
    }

    /** В какой валюте открывать лимит за карту: та, что игрок выбрал, когда брал её (из самой свежей заявки). */
    public String currencyFor(Long userId, String gameName) {
        ru.gamebot.platform.domain.model.QuestSubmission latest = null;
        for (ru.gamebot.platform.domain.model.QuestSubmission q : questSubmissionRepository.findNotCancelledByUserAndGame(userId, gameName)) {
            if (latest == null || (q.getCreatedAt() != null && latest.getCreatedAt() != null && q.getCreatedAt().isAfter(latest.getCreatedAt()))) latest = q;
        }
        String cur = latest == null ? null : latest.getLimitCurrency();
        return "gram".equals(cur) || "stars".equals(cur) ? cur : "rub";
    }

    private void add(Long userId, long units, String currency) {
        if ("gram".equals(currency)) appUserRepository.addWithdrawBudgetGram(userId, units);
        else if ("stars".equals(currency)) appUserRepository.addWithdrawBudgetStars(userId, units);
        else appUserRepository.addWithdrawBudget(userId, units);
    }

    /** Списать рублёвый лимит; не хватает - исключение с текстом для игрока. */
    @Transactional
    public void spend(AppUser user, long units) {
        spend(user, units, "rub");
    }

    /** Списать лимит своей валюты. Атомарно, без зависимости от копии игрока. */
    @Transactional
    public void spend(AppUser user, long units, String currency) {
        if (units <= 0) return;
        int done = "gram".equals(currency) ? appUserRepository.spendWithdrawBudgetGram(user.getId(), units)
                : "stars".equals(currency) ? appUserRepository.spendWithdrawBudgetStars(user.getId(), units)
                : appUserRepository.spendWithdrawBudget(user.getId(), units);
        if (done == 0) {
            long left = budgetUnits(user.getId(), currency);
            throw new IllegalArgumentException(("gram".equals(currency) ? "Лимита на вывод GRAM не хватает для этой суммы."
                    : "stars".equals(currency) ? "Сейчас можно вывести не больше " + (left / RewardService.STAR_RUB_UNITS) + " ⭐."
                    : "Сейчас можно вывести не больше " + RubleText.rub(left) + ".")
                    + " Остальное станет доступно после оформления карты банка-партнёра.");
        }
    }

    @Transactional
    public void refund(AppUser user, long units) {
        refund(user, units, "rub");
    }

    @Transactional
    public void refund(AppUser user, long units, String currency) {
        if (units > 0) add(user.getId(), units, currency);
    }

    public static IllegalArgumentException closedMethod() {
        return new IllegalArgumentException("Вывод и покупки теперь работают только через карту банка-партнёра. Накопленные рубли остаются у тебя.");
    }

    private static long parse(String s) {
        try { return s == null ? 0 : Long.parseLong(s.trim()); } catch (NumberFormatException e) { return 0; }
    }
}
