package ru.gamebot.platform.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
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
 * EXC идут отдельными типами TAP*: без XP, без 10% рефереру, вне аналитики «заработано». Вывод по-прежнему только в пределах лимита вывода.
 * Первая очередь «по образцу Hamster Kombat» (26.12.2026): улучшения за EXC (сила тапа, бак, восстановление), серия входов, шифр дня.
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
    public static final String KEY_UPG_BASE = "tap.upg.base";
    public static final String KEY_UPG_MULT = "tap.upg.mult";
    public static final String KEY_UPG_MAX = "tap.upg.max";
    public static final String KEY_CIPHER_WORD = "tap.cipher.word";
    public static final String KEY_CIPHER_EXC = "tap.cipher.exc";
    public static final String KEY_CIPHER_ID = "tap.cipher.id";
    public static final String KEY_CIPHER_DATE = "tap.cipher.date";

    public static final long DEFAULT_EXC_PER_TAP = 1;
    public static final long DEFAULT_MAX_ENERGY = 1000;
    /** Единиц энергии в секунду: 0,5 = полный бак за 2000 секунд (~33 минуты). */
    public static final double DEFAULT_REGEN = 0.5;
    /** За один запрос принимаем не больше стольких тапов: клиент шлёт пачку раз в несколько секунд. */
    public static final int MAX_BATCH = 300;

    /** Улучшения: прибавка за уровень. Цена первого уровня tap.upg.base, дальше умножается на tap.upg.mult. */
    public static final long UPG_BASE_DEFAULT = 2000;
    public static final double UPG_MULT_DEFAULT = 2.0;
    public static final int UPG_MAX_DEFAULT = 10;
    public static final long ENERGY_PER_LEVEL = 500;
    public static final double REGEN_PER_LEVEL = 0.1;
    public static final long TAP_PER_LEVEL = 1;

    /** Серия входов: награда EXC по дням цикла из 7 дней; каждый раз энергия восстанавливается полностью. */
    public static final long[] STREAK_REWARDS = {100, 200, 300, 400, 500, 700, 1000};
    public static final long CIPHER_EXC_DEFAULT = 500;
    public static final int CIPHER_MAX_TRIES_PER_DAY = 5;

    private final AppSettingRepository appSettingRepository;
    private final TapStateRepository stateRepository;
    private final ExcTransactionService excTx;

    public record Upgrade(String key, String title, int level, int maxLevel, long nextCost, String effect) {}

    public record Streak(int days, boolean claimedToday, long todayReward, long[] rewards, int dayInCycle) {}

    public record Cipher(boolean active, boolean claimed, long reward, int triesLeft) {}

    public record Status(boolean enabled, long energy, long maxEnergy, double regenPerSec, long excPerTap, long coins,
                         long totalTaps, long totalExc, long dailyMax, long dayExc,
                         List<Upgrade> upgrades, Streak streak, Cipher cipher) {}

    public record SyncResult(Status status, long accepted, long gained, String message) {}

    /** Ответ на действие (улучшение, серия, шифр): ok - получилось, message - что показать игроку. */
    public record ActionResult(boolean ok, String message, long delta, Status status) {}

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

    private double doubleSetting(String key, double def, double min) {
        try {
            String v = setting(key);
            return v == null || v.isEmpty() ? def : Math.max(min, Double.parseDouble(v.replace(',', '.')));
        } catch (Exception e) {
            return def;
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

    // ── Эффективные значения с учётом уровней улучшений ───────────────────────────────────────────────────────────
    private long maxEnergyOf(TapState st) {
        return longSetting(KEY_MAX_ENERGY, DEFAULT_MAX_ENERGY) + st.getLvlEnergy() * ENERGY_PER_LEVEL;
    }

    private double regenOf(TapState st) {
        return doubleSetting(KEY_REGEN, DEFAULT_REGEN, 0.01) + st.getLvlRegen() * REGEN_PER_LEVEL;
    }

    private long perTapOf(TapState st) {
        return Math.max(1, longSetting(KEY_EXC_PER_TAP, DEFAULT_EXC_PER_TAP)) + st.getLvlTap() * TAP_PER_LEVEL;
    }

    private int maxLevel() {
        return (int) Math.max(1, longSetting(KEY_UPG_MAX, UPG_MAX_DEFAULT));
    }

    /** Цена перехода с уровня level на level + 1. */
    long upgradeCost(int level) {
        long base = Math.max(1, longSetting(KEY_UPG_BASE, UPG_BASE_DEFAULT));
        double mult = doubleSetting(KEY_UPG_MULT, UPG_MULT_DEFAULT, 1.0);
        return Math.round(base * Math.pow(mult, level));
    }

    /** Текущая энергия с учётом восстановления с момента updatedAt. */
    private double energyNow(TapState st) {
        double seconds = Math.max(0, java.time.Duration.between(st.getUpdatedAt(), LocalDateTime.now()).toMillis() / 1000.0);
        return Math.min(maxEnergyOf(st), st.getEnergy() + seconds * regenOf(st));
    }

    // ── Серия и шифр ─────────────────────────────────────────────────────────────────────────────────────────────
    private int streakDaysToday(TapState st) {
        LocalDate today = LocalDate.now();
        if (st.getLastStreakDate() == null) return 0;
        if (st.getLastStreakDate().equals(today) || st.getLastStreakDate().equals(today.minusDays(1))) return st.getStreakDays();
        return 0; // серия прервалась
    }

    private Streak streakOf(TapState st) {
        boolean claimed = LocalDate.now().equals(st.getLastStreakDate());
        int days = streakDaysToday(st);
        int nextDay = claimed ? days : days + 1;
        int idx = (nextDay - 1) % STREAK_REWARDS.length;
        return new Streak(days, claimed, STREAK_REWARDS[idx], STREAK_REWARDS, idx + 1);
    }

    private boolean cipherActive() {
        String word = setting(KEY_CIPHER_WORD);
        if (word == null || word.isEmpty()) return false;
        try {
            String d = setting(KEY_CIPHER_DATE);
            return d != null && !LocalDate.parse(d).isBefore(LocalDate.now().minusDays(1)); // действует в день установки и на следующий
        } catch (Exception e) {
            return false;
        }
    }

    private Cipher cipherOf(TapState st) {
        boolean active = cipherActive();
        boolean claimed = active && st.getCipherId() != null && st.getCipherId().equals(setting(KEY_CIPHER_ID));
        int tries = LocalDate.now().equals(st.getCipherTriesDate()) ? st.getCipherTries() : 0;
        return new Cipher(active, claimed, longSetting(KEY_CIPHER_EXC, CIPHER_EXC_DEFAULT), Math.max(0, CIPHER_MAX_TRIES_PER_DAY - tries));
    }

    static String normalizeWord(String w) {
        return w == null ? "" : w.trim().toLowerCase(Locale.ROOT).replace('ё', 'е').replaceAll("\\s+", " ");
    }

    /** Админ: новый шифр дня (слово и награда); сбрасывает «уже забрали» у всех, потому что меняется идентификатор. */
    public void setCipher(String word, long exc) {
        put(KEY_CIPHER_WORD, normalizeWord(word));
        put(KEY_CIPHER_EXC, String.valueOf(Math.max(1, exc)));
        put(KEY_CIPHER_DATE, LocalDate.now().toString());
        put(KEY_CIPHER_ID, LocalDate.now() + "-" + (System.currentTimeMillis() % 100000));
    }

    public void clearCipher() {
        put(KEY_CIPHER_WORD, "");
    }

    // ── Статус ────────────────────────────────────────────────────────────────────────────────────────────────
    private List<Upgrade> upgradesOf(TapState st) {
        int max = maxLevel();
        return List.of(
                upgrade("tap", "Сила тапа", st.getLvlTap(), max, "+" + TAP_PER_LEVEL + " EXC за тап"),
                upgrade("energy", "Бак энергии", st.getLvlEnergy(), max, "+" + ENERGY_PER_LEVEL + " энергии"),
                upgrade("regen", "Восстановление", st.getLvlRegen(), max, "+" + REGEN_PER_LEVEL + " в секунду"));
    }

    private Upgrade upgrade(String key, String title, int level, int max, String effect) {
        return new Upgrade(key, title, level, max, level >= max ? 0 : upgradeCost(level), effect);
    }

    private Status statusOf(AppUser user, TapState st) {
        LocalDate today = LocalDate.now();
        long dayExc = today.equals(st.getDayDate()) ? st.getDayExc() : 0;
        return new Status(enabled(), (long) Math.floor(energyNow(st)), maxEnergyOf(st), regenOf(st), perTapOf(st), user.getCoins(),
                st.getTotalTaps(), st.getTotalExc(), longSetting(KEY_DAILY_MAX, 0), dayExc,
                upgradesOf(st), streakOf(st), cipherOf(st));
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

    /** null - можно действовать; иначе причина отказа. */
    private String blockReason(AppUser user) {
        if (!enabled()) return "Тапалка сейчас выключена.";
        if (user.isBlocked()) return "Аккаунт заблокирован.";
        if (!user.isRegistrationCompleted()) return "Сначала пройди регистрацию в боте.";
        return null;
    }

    /** Принять пачку тапов. Начисляет не больше, чем позволяет энергия (и суточный потолок, если задан). */
    @Transactional
    public SyncResult sync(AppUser user, long taps) {
        String block = blockReason(user);
        if (block != null) return new SyncResult(statusOf(user, stateFor(user)), 0, 0, block);
        excTx.refreshCoins(user); // блокирует строку игрока до конца транзакции: две вкладки не обгонят друг друга
        TapState st = stateFor(user);
        long perTap = perTapOf(st);
        double energy = energyNow(st);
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

    /** Купить следующий уровень улучшения: key = tap | energy | regen. Списывает EXC (тип TAP_UPGRADE). */
    @Transactional
    public ActionResult buyUpgrade(AppUser user, String key) {
        String block = blockReason(user);
        if (block != null) return new ActionResult(false, block, 0, statusOf(user, stateFor(user)));
        excTx.refreshCoins(user);
        TapState st = stateFor(user);
        int max = maxLevel();
        int level;
        switch (key == null ? "" : key) {
            case "tap" -> level = st.getLvlTap();
            case "energy" -> level = st.getLvlEnergy();
            case "regen" -> level = st.getLvlRegen();
            default -> {
                return new ActionResult(false, "Такого улучшения нет.", 0, statusOf(user, st));
            }
        }
        if (level >= max) return new ActionResult(false, "Максимальный уровень.", 0, statusOf(user, st));
        long cost = upgradeCost(level);
        if (user.getCoins() < cost) {
            return new ActionResult(false, "Не хватает EXC: нужно " + cost + ".", 0, statusOf(user, st));
        }
        // энергию фиксируем до смены уровней: прибавка к баку не должна «задним числом» менять накопленное
        double energy = energyNow(st);
        st.setEnergy(energy);
        st.setUpdatedAt(LocalDateTime.now());
        switch (key) {
            case "tap" -> st.setLvlTap(level + 1);
            case "energy" -> st.setLvlEnergy(level + 1);
            default -> st.setLvlRegen(level + 1);
        }
        excTx.creditExc(user, -cost, ExcTransactionService.TAP_UPGRADE, "Улучшение тапалки: " + key + " до уровня " + (level + 1));
        stateRepository.save(st);
        return new ActionResult(true, "Улучшено до уровня " + (level + 1) + ".", -cost, statusOf(user, st));
    }

    /** Забрать награду серии входов: раз в сутки, цикл 7 дней; энергия восстанавливается полностью. */
    @Transactional
    public ActionResult claimDaily(AppUser user) {
        String block = blockReason(user);
        if (block != null) return new ActionResult(false, block, 0, statusOf(user, stateFor(user)));
        excTx.refreshCoins(user);
        TapState st = stateFor(user);
        LocalDate today = LocalDate.now();
        if (today.equals(st.getLastStreakDate())) return new ActionResult(false, "Сегодня награда уже получена.", 0, statusOf(user, st));
        int days = streakDaysToday(st) + 1;
        long reward = STREAK_REWARDS[(days - 1) % STREAK_REWARDS.length];
        st.setStreakDays(days);
        st.setLastStreakDate(today);
        st.setEnergy(maxEnergyOf(st));
        st.setUpdatedAt(LocalDateTime.now());
        excTx.creditExc(user, reward, ExcTransactionService.TAP_DAILY, "Серия тапалки: день " + days);
        stateRepository.save(st);
        return new ActionResult(true, "День " + days + ": +" + reward + " EXC, энергия полная.", reward, statusOf(user, st));
    }

    /** Ввести шифр дня. Слово сверяется без регистра и «ё»; не больше 5 неверных попыток в сутки. */
    @Transactional
    public ActionResult submitCipher(AppUser user, String word) {
        String block = blockReason(user);
        if (block != null) return new ActionResult(false, block, 0, statusOf(user, stateFor(user)));
        excTx.refreshCoins(user);
        TapState st = stateFor(user);
        if (!cipherActive()) return new ActionResult(false, "Шифра сейчас нет.", 0, statusOf(user, st));
        String id = setting(KEY_CIPHER_ID);
        if (id != null && id.equals(st.getCipherId())) return new ActionResult(false, "Этот шифр ты уже ввёл.", 0, statusOf(user, st));
        LocalDate today = LocalDate.now();
        if (!today.equals(st.getCipherTriesDate())) {
            st.setCipherTriesDate(today);
            st.setCipherTries(0);
        }
        if (st.getCipherTries() >= CIPHER_MAX_TRIES_PER_DAY) {
            stateRepository.save(st);
            return new ActionResult(false, "Попытки на сегодня закончились.", 0, statusOf(user, st));
        }
        if (!normalizeWord(word).equals(setting(KEY_CIPHER_WORD))) {
            st.setCipherTries(st.getCipherTries() + 1);
            stateRepository.save(st);
            int left = CIPHER_MAX_TRIES_PER_DAY - st.getCipherTries();
            return new ActionResult(false, "Не то слово. Попыток осталось: " + left + ".", 0, statusOf(user, st));
        }
        long reward = longSetting(KEY_CIPHER_EXC, CIPHER_EXC_DEFAULT);
        st.setCipherId(id);
        excTx.creditExc(user, reward, ExcTransactionService.TAP_CIPHER, "Шифр дня");
        stateRepository.save(st);
        return new ActionResult(true, "Верно! +" + reward + " EXC.", reward, statusOf(user, st));
    }
}
