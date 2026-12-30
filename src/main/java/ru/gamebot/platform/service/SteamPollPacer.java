package ru.gamebot.platform.service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/** Кого из игроков Steam (CS2, Dota 2) опрашивать в этом проходе (30.12.2026). Кто сейчас играет или только что взял квест - «горячий»,
 *  опрашивается каждые 20 секунд, остальные - раз в 90 секунд. При росте числа игроков паузы растягиваются сами (2 секунды на игрока в
 *  каждой группе), чтобы CS2 и Dota вместе не вышли за суточный лимит ключа Steam в 100 000 запросов. */
@Component
public class SteamPollPacer {

    private static final long HOT_WINDOW_MS = Duration.ofMinutes(90).toMillis();
    private static final long HOT_MIN_MS = 20_000;
    private static final long IDLE_MIN_MS = 90_000;
    private static final long PER_PLAYER_MS = 2_000;
    /** Проход запускается раз в несколько секунд: без допуска пауза в 20 секунд превращалась бы в 25. */
    private static final long SLACK_MS = 2_000;

    private static final class State {
        volatile long polledAt;
        volatile long activeAt;
        volatile Long signature;
    }

    private final Map<String, State> states = new ConcurrentHashMap<>();

    /** urgent - игроки с квестом без базы или только что взятым: их не заставляем ждать. */
    public List<String> due(String game, Collection<String> keys, Set<String> urgent) {
        long now = System.currentTimeMillis();
        Set<String> unique = new HashSet<>(keys);
        for (String key : urgent) states.computeIfAbsent(key, k -> new State()).activeAt = now;
        states.keySet().removeIf(k -> k.startsWith(game + ":") && !unique.contains(k));
        long hot = states.values().stream().filter(s -> now - s.activeAt < HOT_WINDOW_MS).count();
        long idle = Math.max(0, states.size() - hot);
        long hotInterval = Math.max(HOT_MIN_MS, hot * PER_PLAYER_MS);
        long idleInterval = Math.max(IDLE_MIN_MS, idle * PER_PLAYER_MS);
        List<String> due = new ArrayList<>();
        for (String key : unique) {
            State s = states.computeIfAbsent(key, k -> new State());
            long interval = now - s.activeAt < HOT_WINDOW_MS ? hotInterval : idleInterval;
            if (now - s.polledAt >= interval - SLACK_MS) due.add(key);
        }
        return due;
    }

    /** signature меняется, когда у игрока появилось новое в статистике: значит, он сейчас играет. null - ответа нет. */
    public void polled(String key, Long signature) {
        State s = states.computeIfAbsent(key, k -> new State());
        long now = System.currentTimeMillis();
        s.polledAt = now;
        if (signature == null) return;
        if (s.signature != null && !s.signature.equals(signature)) s.activeAt = now;
        s.signature = signature;
    }
}
