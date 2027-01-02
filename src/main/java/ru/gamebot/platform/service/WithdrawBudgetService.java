package ru.gamebot.platform.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.repository.AppSettingRepository;
import ru.gamebot.platform.domain.repository.WithdrawBudgetLogRepository;
import ru.gamebot.platform.domain.model.WithdrawBudgetLog;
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
    private final WithdrawBudgetLogRepository logRepository;

    public java.util.List<WithdrawBudgetLog> history(Long userId) {
        return logRepository.findTop20ByUserIdOrderByIdDesc(userId);
    }

    public static final String JOURNAL_START_KEY = "wbudget.journal.start";

    /** Момент, с которого проверка лимита может сверять начисления с квестами: фиксируется один раз при первом запуске. */
    @jakarta.annotation.PostConstruct
    void markJournalStart() {
        try {
            if (setting(JOURNAL_START_KEY) == null || String.valueOf(setting(JOURNAL_START_KEY)).isBlank()) {
                saveSetting(JOURNAL_START_KEY, java.time.LocalDateTime.now().toString());
            }
        } catch (Exception e) {
            log.warn("Failed to mark withdraw budget journal start", e);
        }
    }

    public java.time.LocalDateTime journalStart() {
        try {
            return java.time.LocalDateTime.parse(setting(JOURNAL_START_KEY));
        } catch (Exception e) {
            return java.time.LocalDateTime.now();
        }
    }

    public java.util.List<WithdrawBudgetLog> fullHistory(Long userId) {
        return logRepository.findByUserIdOrderByIdAsc(userId);
    }

    private void journal(Long userId, long units, String reason) {
        journal(userId, units, reason, null);
    }

    private void journal(Long userId, long units, String reason, Long submissionId) {
        if (units == 0) return;
        WithdrawBudgetLog row = new WithdrawBudgetLog();
        row.setUserId(userId);
        row.setUnits(units);
        row.setReason(reason.length() > 250 ? reason.substring(0, 250) : reason);
        row.setSubmissionId(submissionId);
        row.setBalanceAfter(budgetUnits(userId));
        logRepository.save(row);
    }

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
        appUserRepository.addWithdrawBudget(userId, rub * 100L);
        journal(userId, rub * 100L, "Карта банка: " + gameName);
        log.info("Withdraw budget +{} RUB for user {} ({})", rub, userId, gameName);
        return rub;
    }

    public static final String SPONSOR_QUEST_KEY = "card.budget.sponsorquests";

    /** Писать ли игроку, что лимит вывода вырос за партнёрский квест: замок вывода включён и начисление лимита не выключено. */
    public boolean sponsorLimitShown() {
        return lockOn() && !"false".equalsIgnoreCase(String.valueOf(setting(SPONSOR_QUEST_KEY)).trim());
    }

    /** Квест партнёра (игры, подписки, сервисы) увеличивает только лимит вывода, рубли на баланс не начисляются (25.12.2026, владелец).
     *  Баланс рублей пополняется обменом EXC. Банковские миссии живут по своим правилам (grantForMission). Без замка вывода - как раньше, деньгами. */
    public boolean limitOnly(ru.gamebot.platform.domain.model.Quest quest) {
        return quest != null && quest.isExternalAutoApprove() && PartnerMissions.forQuest(quest) == null && sponsorLimitShown();
    }

    /** Рубли за спонсорские квесты в лимит вывода 1:1 (22.12.2026, владелец): деньги платит партнёр, поэтому заработанное на спонсорских можно вывести.
     *  Включено по умолчанию; выключатель app_settings 'card.budget.sponsorquests' = false. Квесты банковских карт сюда не входят: их бюджет открывает grantForMission.
     *  Только для новых начислений, задним числом лимит не выдаётся. units - в единицах баланса (100 = 1 ₽). */
    @Transactional
    public long grantForSponsorQuest(Long userId, String gameName, long units) {
        return grantForSponsorQuest(userId, gameName, units, null);
    }

    @Transactional
    public long grantForSponsorQuest(Long userId, String gameName, long units, Long submissionId) {
        if (units <= 0 || "false".equalsIgnoreCase(String.valueOf(setting(SPONSOR_QUEST_KEY)).trim())) return 0; // по умолчанию включено, выключает только явное false
        boolean bank = gameName != null && PartnerMissions.ALL.stream().anyMatch(m -> gameName.equals(m.gameName()));
        if (bank) return 0;
        appUserRepository.addWithdrawBudget(userId, units);
        journal(userId, units, gameName == null ? "Этап или задание партнёра" : "Партнёрский квест: " + gameName, submissionId);
        log.info("Withdraw budget +{} units for user {} (sponsor quest {})", units, userId, gameName);
        return units;
    }

    /** Принятый UGC-ролик поднимает лимит вывода 1:1 (01.01.2027, владелец). Не зависит от выключателя спонсорских квестов. */
    @Transactional
    public void grantForUgc(Long userId, long units) {
        if (units <= 0) return;
        appUserRepository.addWithdrawBudget(userId, units);
        journal(userId, units, "UGC-ролик");
        log.info("Withdraw budget +{} units for user {} (UGC video)", units, userId);
    }

    /** 50 ₽ стримеру за активного зрителя поднимают лимит вывода на ту же сумму (02.01.2027, владелец): иначе при замке вывода вознаграждение не вывести. */
    @Transactional
    public void grantForStreamer(Long userId, long units) {
        if (units <= 0) return;
        appUserRepository.addWithdrawBudget(userId, units);
        journal(userId, units, "Активный зритель стрима");
        log.info("Withdraw budget +{} units for user {} (streamer reward)", units, userId);
    }

    /** Ручная выдача/списание бюджета админом, ₽ (может быть отрицательным; ниже нуля не уходит). Возвращает новый остаток в единицах. */
    @Transactional
    public long adjust(Long userId, long rub) {
        if (rub >= 0) {
            appUserRepository.addWithdrawBudget(userId, rub * 100L);
            journal(userId, rub * 100L, "Вручную (админ или кэшбэк за VPN)");
        } else {
            long taken = Math.min(budgetUnits(userId), -rub * 100L);
            appUserRepository.addWithdrawBudget(userId, -taken);
            journal(userId, -taken, "Списано админом");
        }
        return budgetUnits(userId);
    }

    public long budgetUnits(Long userId) {
        Long v = appUserRepository.withdrawBudgetOf(userId);
        return v == null ? 0 : Math.max(0, v);
    }

    /** Списать бюджет; не хватает - исключение с текстом для игрока. Атомарно, без зависимости от копии игрока. */
    @Transactional
    public void spend(AppUser user, long units) {
        if (units <= 0) return;
        if (appUserRepository.spendWithdrawBudget(user.getId(), units) == 0) {
            throw new IllegalArgumentException("Сейчас можно вывести не больше " + RubleText.rub(budgetUnits(user.getId()))
                    + ". Остальное станет доступно, когда увеличишь лимит.");
        }
        journal(user.getId(), -units, "Вывод или покупка");
    }

    @Transactional
    public void refund(AppUser user, long units) {
        if (units <= 0) return;
        appUserRepository.addWithdrawBudget(user.getId(), units);
        journal(user.getId(), units, "Возврат по отменённой или отклонённой заявке");
    }

    public static IllegalArgumentException closedMethod() {
        return new IllegalArgumentException("Вывод и покупки теперь работают в пределах лимита вывода. Накопленные рубли остаются у тебя.");
    }

    private static long parse(String s) {
        try { return s == null ? 0 : Long.parseLong(s.trim()); } catch (NumberFormatException e) { return 0; }
    }
}
