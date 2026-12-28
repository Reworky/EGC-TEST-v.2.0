package ru.gamebot.platform.service;

import java.util.HashMap;
import java.util.Map;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.model.Quest;

/** War Thunder, Enlisted и Crossout (Admitad, 28.12.2026): партнёр не принимает трафик из России и СНГ и платит по стране.
 *  Квест виден и берётся только игроком, у которого страна по номеру телефона есть в таблице; награда - 30% выплаты за его страну по курсу 90 ₽ за евро.
 *  Числа в таблице - выплата партнёра в евроцентах (тарифы кабинета на 28.12.2026). */
public final class ForeignGames {

    private static final long RUB_PER_EUR = 90;
    private static final Map<String, Map<String, Integer>> PAYOUT_CENTS = new HashMap<>();

    private static void add(String offer, String... groups) {
        Map<String, Integer> byCountry = new HashMap<>();
        for (String group : groups) {
            String[] parts = group.split(":", 2);
            for (String country : parts[1].split(",")) byCountry.put(country, Integer.parseInt(parts[0]));
        }
        PAYOUT_CENTS.put(offer, byCountry);
    }

    static {
        add("warthunder",
            "1538:Южная Корея,Швеция,Швейцария,Франция,Финляндия,США,Норвегия,Новая Зеландия,Нидерланды,Люксембург,Канада,Дания,Гонконг,Германия,Великобритания,Австрия,Австралия",
            "1154:Тайвань,Пуэрто-Рико,Монако,Ирландия,Израиль,Бельгия",
            "615:Эстония,Чехия,Словения,Словакия,Италия,Греция,Венгрия",
            "462:Хорватия,Румыния,Португалия,Польша,Литва,Латвия,Испания",
            "308:Сербия,ЮАР",
            "231:Таиланд,Босния и Герцеговина,Болгария",
            "154:Египет");
        add("enlisted",
            "960:Южная Корея,Швеция,Швейцария,Франция,Финляндия,США,Норвегия,Новая Зеландия,Нидерланды,Люксембург,Канада,Дания,Гонконг,Германия,Великобритания,Австрия,Австралия",
            "800:Израиль,Бельгия",
            "720:Тайвань,Пуэрто-Рико,Монако,Ирландия",
            "480:Эстония,Чехия,Словения,Словакия,Италия,Греция,Венгрия",
            "400:Хорватия,Румыния,Португалия,Польша,Литва,Латвия,Испания",
            "240:Сербия,ЮАР",
            "160:Таиланд,Босния и Герцеговина,Болгария",
            "80:Египет");
        add("crossout",
            "1200:Южная Корея,Швеция,Швейцария,Франция,Финляндия,США,Норвегия,Новая Зеландия,Нидерланды,Люксембург,Канада,Дания,Гонконг,Германия,Великобритания,Австрия,Австралия",
            "960:Тайвань,Монако,Израиль,Бельгия",
            "800:Пуэрто-Рико,Ирландия",
            "480:Эстония,Чехия,Словения,Словакия,Италия,Греция,Венгрия",
            "400:Хорватия,Румыния,Португалия,Польша,Литва,Латвия,Испания",
            "240:Сербия,ЮАР",
            "160:Таиланд,Босния и Герцеговина,Болгария",
            "80:Египет");
    }

    private ForeignGames() {}

    public static boolean isForeign(Quest quest) {
        return quest != null && "landing".equals(quest.getExternalNetwork()) && quest.getExternalOfferId() != null
                && PAYOUT_CENTS.containsKey(quest.getExternalOfferId());
    }

    /** Награда игроку в EXC (100 = 1 ₽); 0 - из страны игрока партнёр не принимает или страна не подтверждена номером. */
    public static long units(AppUser user, String offer) {
        String country = user == null ? null : CountryNormalizer.canonical(user.getCountry());
        Integer cents = country == null ? null : PAYOUT_CENTS.getOrDefault(offer, Map.of()).get(country);
        return cents == null ? 0 : (cents * 30L * RUB_PER_EUR / 10_000L) * 100L;
    }

    /** Обычный квест - всем; из этих трёх - только игроку из разрешённой страны. */
    public static boolean allowed(AppUser user, Quest quest) {
        return !isForeign(quest) || units(user, quest.getExternalOfferId()) > 0;
    }
}
