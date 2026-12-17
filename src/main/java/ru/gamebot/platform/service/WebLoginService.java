package ru.gamebot.platform.service;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;

/**
 * Вход на сайт через бота без кодов подтверждения (владелец, 15.12.2026).
 * Сайт получает одноразовый код, человек открывает бота по ссылке ?start=wl_КОД и подтверждает вход кнопкой,
 * сайт в это время опрашивает статус и получает токен. Коды живут в памяти и 10 минут: при перезапуске бота
 * незавершённый вход просто нужно начать заново.
 */
@Service
public class WebLoginService {

    private static final long TTL_MS = 10 * 60 * 1000L;
    private static final int MAX_PENDING = 20_000;
    private static final SecureRandom RANDOM = new SecureRandom();

    private record Entry(long createdAt, Long telegramId) {}

    private final Map<String, Entry> entries = new ConcurrentHashMap<>();

    /** Новый одноразовый код (32 символа, только буквы, цифры, «-» и «_»: подходит для ?start=). */
    public String create() {
        purgeExpired();
        if (entries.size() >= MAX_PENDING) {
            throw new IllegalStateException("Too many pending web logins");
        }
        byte[] raw = new byte[24];
        RANDOM.nextBytes(raw);
        String code = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        entries.put(code, new Entry(System.currentTimeMillis(), null));
        return code;
    }

    /** Ссылка-вход (17.12.2026): код сразу подтверждён за этого игрока, сайт при открытии ?login=КОД получает токен без лишних шагов. Одноразовый, 10 минут. */
    public String createConfirmed(Long telegramId) {
        purgeExpired();
        if (entries.size() >= MAX_PENDING) {
            throw new IllegalStateException("Too many pending web logins");
        }
        byte[] raw = new byte[24];
        RANDOM.nextBytes(raw);
        String code = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        entries.put(code, new Entry(System.currentTimeMillis(), telegramId));
        return code;
    }

    /** Код существует, не просрочен и ещё не подтверждён. */
    public boolean isPending(String code) {
        Entry e = code == null ? null : entries.get(code);
        return e != null && e.telegramId() == null && !expired(e);
    }

    /** Человек подтвердил вход в боте. false - код неизвестен, просрочен или уже подтверждён. */
    public boolean confirm(String code, Long telegramId) {
        if (code == null || telegramId == null) return false;
        Entry e = entries.get(code);
        if (e == null || expired(e) || e.telegramId() != null) return false;
        return entries.replace(code, e, new Entry(e.createdAt(), telegramId));
    }

    /** Отмена в боте: код сразу гасится. */
    public void cancel(String code) {
        if (code != null) entries.remove(code);
    }

    /** Результат опроса сайта: telegramId подтвердившего (код при этом сгорает) или null, если ещё ждём. */
    public Long consumeConfirmed(String code) {
        Entry e = code == null ? null : entries.get(code);
        if (e == null || e.telegramId() == null || expired(e)) return null;
        return entries.remove(code, e) ? e.telegramId() : null;
    }

    /** Код неизвестен или просрочен: сайту пора показать «начни заново». */
    public boolean isGone(String code) {
        Entry e = code == null ? null : entries.get(code);
        return e == null || expired(e);
    }

    private static boolean expired(Entry e) {
        return System.currentTimeMillis() - e.createdAt() > TTL_MS;
    }

    private void purgeExpired() {
        entries.entrySet().removeIf(en -> expired(en.getValue()));
    }
}
