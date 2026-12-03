package ru.gamebot.platform.service;

/** Код игрока вместо Telegram ID в ссылках к партнёрским сетям (03.12.2026, просьба владельца: по SubID не должно угадываться,
 *  что трафик из Telegram). Обратимое перемешивание 48-битного числа + контрольный символ, 11 знаков [0-9a-z].
 *  ТОЧНО ТА ЖЕ схема и константы - на афише игр (Desktop/games-landing/functions/api/refcode.js): менять только вместе.
 *  Это маскировка от менеджеров сетей, а не криптография. */
public final class RefCode {

    private static final long MASK = (1L << 48) - 1;
    private static final long K1 = 0x271722e41648L;
    private static final long K2 = 0x08b22e621ff0L;
    private static final long A = 0xe47a4c9b14d9L;   // нечётное: обратимо по модулю 2^48
    private static final long A_INV;
    private static final String DIGITS = "0123456789abcdefghijklmnopqrstuvwxyz";

    static {
        long inv = A;
        for (int i = 0; i < 6; i++) inv = (inv * (2 - A * inv)) & MASK;   // Ньютон: A*inv = 1 mod 2^48
        A_INV = inv;
    }

    private RefCode() {}

    /** Код для Telegram ID; null, если ID не помещается в схему (тогда ссылка остаётся со старой меткой). */
    public static String encode(long telegramId) {
        if (telegramId <= 0 || telegramId > MASK) return null;
        long v = (((telegramId ^ K1) * A) + K2) & MASK;
        StringBuilder sb = new StringBuilder(Long.toString(v, 36));
        while (sb.length() < 10) sb.insert(0, '0');
        sb.append(DIGITS.charAt(check(sb)));
        return sb.toString();
    }

    /** Telegram ID по коду; null, если это не наш код (не тот формат или не сошёлся контрольный символ). */
    public static Long decode(String code) {
        if (code == null) return null;
        String c = code.trim().toLowerCase();
        if (!c.matches("[0-9a-z]{11}")) return null;
        String body = c.substring(0, 10);
        if (DIGITS.charAt(check(body)) != c.charAt(10)) return null;
        long v = Long.parseLong(body, 36);
        if (v > MASK) return null;
        long tg = ((((v - K2) & MASK) * A_INV) & MASK) ^ K1;
        return tg > 0 ? tg : null;
    }

    /** Telegram ID из метки сети: наш код или (старые ссылки) само число. */
    public static Long telegramIdOf(String subid) {
        if (subid == null || subid.isBlank()) return null;
        Long decoded = decode(subid);
        if (decoded != null) return decoded;
        String s = subid.trim();
        if (!s.matches("\\d{5,15}")) return null;
        return Long.parseLong(s);
    }

    private static int check(CharSequence body) {
        int sum = 0;
        for (int i = 0; i < body.length(); i++) sum = (sum * 7 + DIGITS.indexOf(body.charAt(i)) + 1) % 36;
        return sum;
    }
}
