package ru.gamebot.platform.config;

import java.util.List;

/**
 * Урезание наград игровых квестов (11.12.2026 - до 70%, 17.12.2026 - ещё в 7 раз (10%), в тот же день решение владельца: 30% от прежних литералов):
 * суммы, прописанные в сидерах, записываются в базу уменьшенными, поэтому в базе, у игрока и у админа одна и та же цифра.
 * Квесты, созданные админом в боте, не пересчитываются.
 */
public final class GameRewardCut {

    static final int PERCENT = 30;
    private static final List<String> GAMES = List.of(
            "Brawl Stars", "Clash Royale", "Clash of Clans", "CS2", "Dota 2", "PUBG PC", "PUBG Mobile");

    private GameRewardCut() {
    }

    public static boolean isGame(String gameName) {
        return gameName != null && GAMES.stream().anyMatch(gameName::equalsIgnoreCase);
    }

    static long apply(String gameName, long coins) {
        return isGame(gameName) ? Math.round(coins * PERCENT / 100.0) : coins;
    }
}
