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

    /** Страны игрового квеста из его условий; пусто - квест не из партнёрских игр или страны не указаны. */
    static Set<String> countries(Quest quest) {
        if (quest == null || !"landing".equals(quest.getExternalNetwork()) || quest.getRequirements() == null) return Set.of();
        for (String line : quest.getRequirements().split("\n")) {
            int at = line.indexOf("🌍");
            int skip = "🌍".length();
            if (at < 0) {
                at = line.indexOf("Страны:");
                skip = "Страны:".length();
            }
            if (at < 0) {
                at = line.indexOf("Страна:");
                skip = "Страна:".length();
            }
            if (at < 0) continue;
            String text = line.substring(at + skip).split("·|\\. ")[0].replace(".", "").trim();
            Set<String> set = new HashSet<>();
            if (text.contains("СНГ")) set.addAll(CIS);
            if (text.contains("Балти")) set.addAll(BALTIC);
            for (String part : text.split(",| и ")) set.add(part.trim());
            return set;
        }
        return Set.of();
    }
}
