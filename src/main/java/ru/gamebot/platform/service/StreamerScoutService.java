package ru.gamebot.platform.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import ru.gamebot.platform.domain.model.StreamerCandidate;
import ru.gamebot.platform.domain.repository.StreamerCandidateRepository;
import ru.gamebot.platform.event.StreamerScoutEvent;

/**
 * Поиск небольших русскоязычных стримеров на Twitch под стрим-пакет (решение владельца 26.12.2026: каждый день).
 * Каждые 2 часа запоминает, кто сейчас в эфире по нашим играм; раз в день (06:30 UTC) шлёт админам до 10 новых.
 * Каждый стример показывается один раз. Сообщения стримерам не отправляет - это делает владелец вручную.
 * Без TWITCH_CLIENT_ID и TWITCH_CLIENT_SECRET ничего не делает.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StreamerScoutService {

    private static final List<String> GAMES = List.of("Counter-Strike", "Dota 2", "PUBG: BATTLEGROUNDS", "Brawl Stars", "Clash Royale");
    private static final int MIN_VIEWERS = 30;
    private static final int MAX_VIEWERS = 400;
    private static final int MAX_PAGES = 5;
    private static final int FRESH_DAYS = 14;
    private static final Duration TIMEOUT = Duration.ofSeconds(15);
    /** Уже есть в списке outreach/outreach-2026-12-07.md - повторно не предлагаем. */
    private static final Set<String> ALREADY_LISTED = Set.of("morkovava", "blamixbs", "igor10d", "mamoyaan", "elninotv1",
            "khazardy22", "vadimdmish", "defllores", "sweetlean_bs2", "narkozzzik69", "pin0690", "cyberherobs",
            "kiita21x", "cleopatra_official", "bravecrowgt");
    private static final Pattern CONTACT = Pattern.compile(
            "([\\w.+-]+@[\\w-]+\\.[\\w.-]*\\w|(?:https?://)?t\\.me/[\\w+]+|(?<![\\w@.])@\\w{4,32})");

    private final StreamerCandidateRepository repository;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher eventPublisher;
    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();

    @Value("${app.twitch-client-id:}")
    private String clientId;

    @Value("${app.twitch-client-secret:}")
    private String clientSecret;

    private String token;
    private String lastError;

    public boolean configured() {
        return !clientId.isBlank() && !clientSecret.isBlank();
    }

    @Scheduled(cron = "0 10 */2 * * *")
    public void scheduledScan() {
        if (configured()) scan();
    }

    @Scheduled(cron = "0 30 6 * * *")
    public void daily() {
        if (!configured()) return;
        try {
            String html = digest();
            if (html != null) eventPublisher.publishEvent(new StreamerScoutEvent(this, html));
        } catch (Exception e) {
            log.error("Streamer scout digest failed", e);
        }
    }

    public synchronized void scan() {
        try {
            for (String game : GAMES) {
                JsonNode found = get("/games?name=" + enc(game)).path("data");
                if (found.isEmpty()) continue;
                String cursor = "";
                for (int page = 0; page < MAX_PAGES; page++) {
                    JsonNode resp = get("/streams?first=100&language=ru&game_id=" + found.get(0).path("id").asText()
                            + (cursor.isEmpty() ? "" : "&after=" + enc(cursor)));
                    JsonNode data = resp.path("data");
                    int lowest = 0;
                    for (JsonNode s : data) {
                        lowest = s.path("viewer_count").asInt();
                        if (lowest >= MIN_VIEWERS && lowest <= MAX_VIEWERS) remember(s, game);
                    }
                    cursor = resp.path("pagination").path("cursor").asText("");
                    // список отсортирован по зрителям: дальше порога идти незачем
                    if (cursor.isEmpty() || data.isEmpty() || lowest < MIN_VIEWERS) break;
                }
            }
            lastError = null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            lastError = e.getMessage();
            log.warn("Streamer scout scan failed", e);
        }
    }

    private void remember(JsonNode s, String game) {
        String login = s.path("user_login").asText("").toLowerCase();
        if (login.isEmpty() || ALREADY_LISTED.contains(login)) return;
        StreamerCandidate c = repository.findByLogin(login).orElseGet(StreamerCandidate::new);
        c.setLogin(login);
        c.setDisplayName(s.path("user_name").asText(login));
        c.setGame(game);
        c.setViewersSum(c.getViewersSum() + s.path("viewer_count").asInt());
        c.setSeenCount(c.getSeenCount() + 1);
        c.setLastSeenAt(LocalDateTime.now());
        repository.save(c);
    }

    /** Следующая порция (до 10) с отметкой «показано»; null - новых нет и ошибок нет. */
    public synchronized String digest() {
        LocalDateTime after = LocalDateTime.now().minusDays(FRESH_DAYS);
        List<StreamerCandidate> batch = repository.findTop10BySentAtIsNullAndLastSeenAtAfterOrderBySeenCountDescLastSeenAtDesc(after);
        if (batch.isEmpty()) {
            return lastError == null ? null : "⚠️ <b>Поиск стримеров не работает</b>\n\n" + esc(cut(lastError, 300));
        }
        Map<String, String> about = descriptions(batch);
        StringBuilder sb = new StringBuilder("🎙 <b>Новые стримеры</b>\n\n");
        int n = 1;
        for (StreamerCandidate c : batch) {
            sb.append(n++).append(". <a href=\"https://www.twitch.tv/").append(esc(c.getLogin())).append("\">")
              .append(esc(c.getDisplayName())).append("</a> - ").append(esc(c.getGame())).append(", ~")
              .append(c.getViewersSum() / Math.max(1, c.getSeenCount())).append(" зр.\n");
            String text = about.getOrDefault(c.getLogin(), "");
            Set<String> contacts = new LinkedHashSet<>();
            Matcher m = CONTACT.matcher(text);
            while (m.find() && contacts.size() < 3) contacts.add(m.group());
            sb.append("Контакт: ").append(contacts.isEmpty() ? "искать в профиле" : esc(cut(String.join(", ", contacts), 120))).append("\n\n");
        }
        long left = repository.countBySentAtIsNullAndLastSeenAtAfter(after) - batch.size();
        if (left > 0) sb.append("В очереди ещё: ").append(left).append(" (/scout - показать сейчас)\n\n");
        sb.append("<b>Текст сообщения</b>\n<code>Привет! Смотрел твои стримы.\n\n")
          .append("У нас Telegram-бот EGC: зрители берут игровые квесты и получают за них награды. ")
          .append("Предлагаю партнёрство с оплатой за результат: 50 ₽ за каждого активного зрителя по твоей ссылке. ")
          .append("Зрителю при этом идёт подарок 2 000 EXC.\n\n")
          .append("Активный - это 3 квеста и 3 дня в боте. Условия: egc-club.online/partners/streamers\n\nИнтересно?</code>");
        for (StreamerCandidate c : batch) c.setSentAt(LocalDateTime.now());
        repository.saveAll(batch);
        return sb.toString();
    }

    private Map<String, String> descriptions(List<StreamerCandidate> batch) {
        Map<String, String> result = new HashMap<>();
        try {
            List<String> params = new ArrayList<>();
            for (StreamerCandidate c : batch) params.add("login=" + enc(c.getLogin()));
            for (JsonNode u : get("/users?" + String.join("&", params)).path("data")) {
                result.put(u.path("login").asText(), u.path("description").asText(""));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.warn("Streamer scout: descriptions not loaded", e);
        }
        return result;
    }

    private JsonNode get(String path) throws Exception {
        for (int attempt = 0; ; attempt++) {
            if (token == null) requestToken();
            HttpResponse<String> resp = httpClient.send(HttpRequest.newBuilder(URI.create("https://api.twitch.tv/helix" + path))
                    .timeout(TIMEOUT).header("Client-Id", clientId.trim()).header("Authorization", "Bearer " + token)
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 200) return objectMapper.readTree(resp.body());
            if (resp.statusCode() == 401 && attempt == 0) {
                token = null;
                continue;
            }
            throw new IllegalStateException("Twitch ответил " + resp.statusCode());
        }
    }

    private void requestToken() throws Exception {
        String form = "client_id=" + enc(clientId.trim()) + "&client_secret=" + enc(clientSecret.trim()) + "&grant_type=client_credentials";
        HttpResponse<String> resp = httpClient.send(HttpRequest.newBuilder(URI.create("https://id.twitch.tv/oauth2/token"))
                .timeout(TIMEOUT).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)).build(), HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() != 200) {
            throw new IllegalStateException("Twitch не выдал токен (" + resp.statusCode() + "), проверьте ключи в .env");
        }
        token = objectMapper.readTree(resp.body()).path("access_token").asText(null);
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private static String cut(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }

    private static String esc(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
