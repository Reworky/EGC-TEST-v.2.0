package ru.gamebot.platform.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.gamebot.platform.domain.model.AppSetting;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.model.TapState;
import ru.gamebot.platform.domain.repository.AppSettingRepository;
import ru.gamebot.platform.domain.repository.TapStateRepository;

/**
 * Тапалка для фарма EXC (владелец, 22.12.2026). Энергия и начисление считаются ТОЛЬКО на сервере: клиент присылает число тапов,
 * сервер ограничивает его текущей энергией, так что скорость фарма не зависит от клиента (автокликер упирается в восстановление энергии).
 * EXC идут отдельным типом TAP: без XP, без 10% рефереру, вне аналитики «заработано». Вывод по-прежнему только в пределах лимита вывода.
 * Выключено по умолчанию (tap.enabled = true включает, команда /tap on).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TapService {

    public static final String KEY_ENABLED = "tap.enabled";
    public static final String KEY_EXC_PER_TAP = "tap.exc";
    public static final String KEY_MAX_ENERGY = "tap.energy.max";
    public static final String KEY_REGEN = "tap.regen";
    public static final String KEY_DAILY_MAX = "tap.daily.max";

    public static final long DEFAULT_EXC_PER_TAP = 1;
    public static final long DEFAULT_MAX_ENERGY = 1000;
    /** Единиц энергии в секунду: 0,5 = полный бак за 2000 секунд (~33 минуты). */
    public static final double DEFAULT_REGEN = 0.5;
    /** За один запрос принимаем не больше стольких тапов: клиент шлёт пачку раз в несколько секунд. */
    public static final int MAX_BATCH = 300;

    private final AppSettingRepository appSettingRepository;
    private final TapStateRepository stateRepository;
    private final ExcTransactionService excTx;

    public record Status(boolean enabled, long energy, long maxEnergy, double regenPerSec, long excPerTap, long coins,
                         long totalTaps, long totalExc, long dailyMax, long dayExc) {}

    public record SyncResult(Status status, long accepted, long gained, String message) {}

    private String setting(String key) {
        try {
            return appSettingRepository.findById(key).map(AppSetting::getValue).map(String::trim).orElse(null);
        } catch (Exception e) {
            return null;
        }
    }

    private long longSetting(String key, long def) {
        try {
            String v = setting(key);
            return v == null || v.isEmpty() ? def : Math.max(0, Long.parseLong(v));
        } catch (Exception e) {
            return def;
        }
    }

    private double regen() {
        try {
            String v = setting(KEY_REGEN);
            return v == null || v.isEmpty() ? DEFAULT_REGEN : Math.max(0.01, Double.parseDouble(v.replace(',', '.')));
        } catch (Exception e) {
            return DEFAULT_REGEN;
        }
    }

    public boolean enabled() {
        return "true".equalsIgnoreCase(setting(KEY_ENABLED));
    }

    public void put(String key, String value) {
        AppSetting s = appSettingRepository.findById(key).orElseGet(AppSetting::new);
        s.setKey(key);
        s.setValue(value);
        appSettingRepository.save(s);
    }

    /** Текущая энергия с учётом восстановления с момента updatedAt. */
    private double energyNow(TapState st, double max, double regen) {
        double seconds = Math.max(0, java.time.Duration.between(st.getUpdatedAt(), LocalDateTime.now()).toMillis() / 1000.0);
        return Math.min(max, st.getEnergy() + seconds * regen);
    }

    private Status statusOf(AppUser user, TapState st) {
        long max = longSetting(KEY_MAX_ENERGY, DEFAULT_MAX_ENERGY);
        double regen = regen();
        LocalDate today = LocalDate.now();
        long dayExc = today.equals(st.getDayDate()) ? st.getDayExc() : 0;
        return new Status(enabled(), (long) Math.floor(energyNow(st, max, regen)), max, regen,
                longSetting(KEY_EXC_PER_TAP, DEFAULT_EXC_PER_TAP), user.getCoins(), st.getTotalTaps(), st.getTotalExc(),
                longSetting(KEY_DAILY_MAX, 0), dayExc);
    }

    private TapState stateFor(AppUser user) {
        return stateRepository.findById(user.getId()).orElseGet(() -> {
            TapState st = new TapState();
            st.setUserId(user.getId());
            st.setEnergy(longSetting(KEY_MAX_ENERGY, DEFAULT_MAX_ENERGY));
            st.setUpdatedAt(LocalDateTime.now());
            return st;
        });
    }

    @Transactional
    public Status status(AppUser user) {
        return statusOf(user, stateFor(user));
    }

    /** Принять пачку тапов. Начисляет не больше, чем позволяет энергия (и суточный потолок, если задан). */
    @Transactional
    public SyncResult sync(AppUser user, long taps) {
        if (!enabled()) return new SyncResult(statusOf(user, stateFor(user)), 0, 0, "Тапалка сейчас выключена.");
        if (user.isBlocked()) return new SyncResult(statusOf(user, stateFor(user)), 0, 0, "Аккаунт заблокирован.");
        if (!user.isRegistrationCompleted()) return new SyncResult(statusOf(user, stateFor(user)), 0, 0, "Сначала пройди регистрацию в боте.");
        excTx.refreshCoins(user); // блокирует строку игрока до конца транзакции: две вкладки не обгонят друг друга
        TapState st = stateFor(user);
        long max = longSetting(KEY_MAX_ENERGY, DEFAULT_MAX_ENERGY);
        long perTap = Math.max(1, longSetting(KEY_EXC_PER_TAP, DEFAULT_EXC_PER_TAP));
        double energy = energyNow(st, max, regen());
        long requested = Math.max(0, Math.min(taps, MAX_BATCH));
        long accepted = Math.min(requested, (long) Math.floor(energy));
        String message = null;
        LocalDate today = LocalDate.now();
        if (!today.equals(st.getDayDate())) {
            st.setDayDate(today);
            st.setDayExc(0);
        }
        long dailyMax = longSetting(KEY_DAILY_MAX, 0);
        if (dailyMax > 0) {
            long room = Math.max(0, dailyMax - st.getDayExc());
            long byRoom = room / perTap;
            if (accepted > byRoom) {
                accepted = byRoom;
                message = "На сегодня лимит тапалки исчерпан.";
            }
        }
        long gained = accepted * perTap;
        st.setEnergy(Math.max(0, energy - accepted));
        st.setUpdatedAt(LocalDateTime.now());
        if (accepted > 0) {
            st.setTotalTaps(st.getTotalTaps() + accepted);
            st.setTotalExc(st.getTotalExc() + gained);
            st.setDayExc(st.getDayExc() + gained);
            excTx.creditExc(user, gained, ExcTransactionService.TAP, "Тапалка: " + accepted + " тапов");
        }
        stateRepository.save(st);
        return new SyncResult(statusOf(user, st), accepted, gained, message);
    }
}
