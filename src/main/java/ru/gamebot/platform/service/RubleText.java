package ru.gamebot.platform.service;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Спонсорский баланс игроку показывается рублями (владелец, 01.12.2026); в базе без изменений: 100 единиц = 1 ₽. Админские экраны по-прежнему пишут EXCASH. */
public final class RubleText {

    private RubleText() {
    }

    /** «150 ₽», «150,50 ₽», «1 500 ₽» по сумме в единицах спонсорского баланса. */
    public static String rub(long units) {
        long abs = Math.abs(units);
        String whole = String.format("%,d", abs / 100).replace(',', ' ').replace(' ', ' ');
        String kopecks = abs % 100 == 0 ? "" : "," + String.format("%02d", abs % 100);
        return (units < 0 ? "−" : "") + whole + kopecks + " ₽";
    }

    private static final String NUM = "\\d[\\d \\u00A0]*";
    private static final Pattern WITH_RUB = Pattern.compile("(?:💎 ?)?(<b>)?(\\+?)" + NUM + " EXCASH(</b>)? \\(≈ ?(" + NUM + "(?:,\\d+)?) ?₽\\)");
    private static final Pattern RUB_IN = Pattern.compile("(₽(?:</b>)?) в EXCASH");
    private static final Pattern UNITS = Pattern.compile("(?:💎 ?)?(\\+?)(" + NUM + ") EXCASH");

    /** Приводит готовый текст (описания квестов из сидеров и миграций) к рублям. Повторный вызов ничего не меняет. */
    public static String normalize(String text) {
        if (text == null || !text.contains("EXCASH")) return text;
        String result = WITH_RUB.matcher(text).replaceAll(m -> Matcher.quoteReplacement(
                "💰 " + group(m.group(1)) + m.group(2) + m.group(4).trim() + " ₽" + group(m.group(3))));
        result = RUB_IN.matcher(result).replaceAll("$1 на баланс");
        result = UNITS.matcher(result).replaceAll(m -> Matcher.quoteReplacement(
                "💰 " + m.group(1) + rub(Long.parseLong(m.group(2).replaceAll("[^0-9]", "")))));
        return result.replace("Рубли начислим в EXCASH", "Рубли начислим на баланс")
                .replace("в EXCASH", "на баланс")
                .replace("EXCASH", "рубли");
    }

    private static String group(String value) {
        return value == null ? "" : value;
    }
}
