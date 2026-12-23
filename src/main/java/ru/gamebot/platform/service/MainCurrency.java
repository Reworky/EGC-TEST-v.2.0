package ru.gamebot.platform.service;

import java.util.ArrayList;
import java.util.List;

/** Основная валюта игрока (23.12.2026, владелец): выбирается первым обменом EXC и определяется по балансам -
 *  пока на балансе есть одна валюта, бот показывает всё в ней. Мелкий остаток (копейки, доли GRAM) второй валютой не считается.
 *  Несколько валют сразу бывает только у старых игроков или после возврата заявки - тогда показываем все их. */
public final class MainCurrency {

    private static final long MIN_RUB_UNITS = 200; // 2 ₽: остаток после перевода в звёзды меньше одной звезды
    private static final long MIN_GRAM_UNITS = 300; // 0,03 GRAM

    private MainCurrency() {
    }

    /** Валюты на балансе: "rub", "gram", "stars". */
    public static List<String> held(long rubUnits, long gramUnits, long stars) {
        List<String> held = new ArrayList<>();
        if (rubUnits >= MIN_RUB_UNITS) held.add("rub");
        if (gramUnits >= MIN_GRAM_UNITS) held.add("gram");
        if (stars > 0) held.add("stars");
        return held;
    }

    /** Основная валюта или null: балансы пустые либо валют несколько. */
    public static String of(long rubUnits, long gramUnits, long stars) {
        List<String> held = held(rubUnits, gramUnits, stars);
        return held.size() == 1 ? held.get(0) : null;
    }

    public static String name(String currency) {
        return "gram".equals(currency) ? "GRAM" : "stars".equals(currency) ? "звёзды" : "рубли";
    }
}
