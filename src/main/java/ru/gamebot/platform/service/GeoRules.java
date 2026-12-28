package ru.gamebot.platform.service;

import java.util.HashSet;
import java.util.Set;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.model.Quest;

/** Кому показывать способы увеличить лимит (28.12.2026, владелец): страна по номеру телефона или выбранная самим игроком.
 *  Карты банков - Россия; игры партнёров - страны из строки «🌍 …» / «Страны: …» условий квеста; War Thunder, Enlisted, Crossout - ForeignGames.
 *  Всё остальное (VPN, задания партнёров, прочие квесты) от страны не зависит. */
public final class GeoRules {

    private static final Set<String> CIS = Set.of("Россия", "Беларусь", "Казахстан", "Кыргызстан", "Таджикистан", "Узбекистан",
            "Туркменистан", "Армения", "Азербайджан", "Молдова");
    private static final Set<String> BALTIC = Set.of("Латвия", "Литва", "Эстония");

    private GeoRules() {}

    /** Страна по номеру телефона, а без него - выбранная игроком; null - неизвестна. */
    public static String country(AppUser user) {
        if (user == null) return null;
        String fromPhone = PhoneCountry.fromPhone(user.getPhoneNumber());
        return fromPhone != null ? fromPhone : user.getGeoCountry();
    }

    public static boolean needsCountry(AppUser user) {
        return country(user) == null;
    }

    public static boolean dependsOnCountry(Quest quest) {
        return quest != null && (ForeignGames.isForeign(quest) || PartnerMissions.forQuest(quest) != null || !countries(quest).isEmpty());
    }

    public static boolean allowed(AppUser user, Quest quest) {
        if (ForeignGames.isForeign(quest)) return ForeignGames.allowed(user, quest);
        if (!dependsOnCountry(quest)) return true;
        String country = country(user);
        if (country == null) return false;
        return PartnerMissions.forQuest(quest) != null ? "Россия".equals(country) : countries(quest).contains(country);
    }

    /** Страны игрового квеста: строка из условий, а без неё - из платформы («ПК · Android · Россия»); пусто - не партнёрская игра или без ограничений. */
    static Set<String> countries(Quest quest) {
        if (quest == null || !"landing".equals(quest.getExternalNetwork())) return Set.of();
        if ("yandexplus".equals(quest.getExternalOfferId())) return Set.of("Россия"); // владелец 28.12.2026: только Россия, в тексте квеста стран нет
        if (quest.getRequirements() != null) {
            for (String line : quest.getRequirements().split("\n")) {
                for (String mark : new String[] {"🌍", "Страны:", "Страна:"}) {
                    int at = line.indexOf(mark);
                    if (at >= 0) return parse(line.substring(at + mark.length()));
                }
            }
        }
        if (quest.getPlatform() != null) {
            for (String part : quest.getPlatform().split("·")) {
                if (part.contains("Россия")) return parse(part);
            }
        }
        return Set.of();
    }

    private static Set<String> parse(String raw) {
        String text = raw.split("·|\\. ")[0].replace(".", "").trim();
        Set<String> set = new HashSet<>();
        if (text.contains("СНГ")) set.addAll(CIS);
        if (text.contains("Балти")) set.addAll(BALTIC);
        for (String part : text.split(",| и ")) set.add(part.trim());
        return set;
    }
}
