package ru.gamebot.platform.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Официальный API Clash Royale (developer.clashroyale.com) — тот же издатель Supercell, тот же паттерн
 * ключа (привязан к статическому IP сервера), что и Brawl Stars / Clash of Clans.
 */
@Slf4j
@Service
public class ClashRoyaleApiService {

    private static final String PLAYER_URL = "https://api.clashroyale.com/v1/players/%s";
    // 25.10.2026: было 3 попытки по 15 с (~45 с ожидания): при сбое Supercell кнопка «протухала» (query is too old). Теперь 2 по 8 с (~17 с)
    private static final int MAX_ATTEMPTS = 2;
    private static final long BASE_BACKOFF_MS = 500;
    /** Тот же фикс, см. BrawlStarsApiService/ClashOfClansApiService (коммиты 9950579, 7d060ad) —
     *  HttpClient.newHttpClient() без таймаута может зависнуть на TCP-уровне навсегда и заблокировать
     *  весь последовательный батч ClashRoyaleQuestVerificationService.checkInProgressSubmissions. */
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(8);

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final String apiToken;
    private final boolean enabled;

    public ClashRoyaleApiService(@Value("${clashroyale.api-token:}") String apiToken, ObjectMapper objectMapper) {
        this.apiToken = apiToken;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build();
        this.enabled = apiToken != null && !apiToken.isBlank();
        if (!enabled) {
            log.warn("ClashRoyaleApiService disabled: CLASH_ROYALE_API_TOKEN not set");
        }
    }

    public boolean isEnabled() {
        return enabled;
    }

    /**
     * trophies/wins/threeCrownWins/warDayWins/totalDonations/battleCount — top-level поля ответа
     * /players/{tag}. Подтверждено дважды (2026-09-22, аудит после тикета поддержки #213): и живым
     * ответом API (все поля на верхнем уровне, ровно с этими именами), и историей одобрений в БД
     * (240+ APPROVED суммарно по всем 6 типам верификации). totalDonations выбран намеренно вместо
     * "donations" — тот сбрасывается посезонно (та же ловушка, что сломала attackWins/defenseWins
     * у Clash of Clans), totalDonations — накопительный за всю историю аккаунта.
     */
    public record PlayerInfo(String tag, String name, int trophies, int wins, int threeCrownWins,
                              int warDayWins, int totalDonations, int battleCount,
                              int collectionLevel, int kingTowerLevel) {}

    public static class ClashRoyaleApiTransientException extends Exception {
        public ClashRoyaleApiTransientException(String message) { super(message); }
        public ClashRoyaleApiTransientException(String message, Throwable cause) { super(message, cause); }
    }

    /**
     * Returns empty for a definitive "tag not found / malformed" result (404/400) — do not retry that.
     * Throws ClashRoyaleApiTransientException after exhausting retries on network error / 429 / 5xx,
     * or immediately on 403 (token not authorized for this IP).
     */
    public Optional<PlayerInfo> fetchPlayer(String rawTag) throws ClashRoyaleApiTransientException {
        if (!enabled) {
            throw new IllegalStateException("ClashRoyaleApiService is disabled (no API token configured)");
        }
        String normalizedTag = normalizeTag(rawTag);
        String url = String.format(PLAYER_URL, URLEncoder.encode("#" + normalizedTag, StandardCharsets.UTF_8));

        ClashRoyaleApiTransientException lastError = null;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                HttpRequest req = HttpRequest.newBuilder()
                        .uri(URI.create(url))
                        .header("Authorization", "Bearer " + apiToken)
                        .timeout(REQUEST_TIMEOUT)
                        .GET().build();
                HttpResponse<String> resp = HttpDeadline.send(httpClient, req, HttpResponse.BodyHandlers.ofString());

                if (resp.statusCode() == 200) {
                    return Optional.of(parsePlayer(resp.body(), "#" + normalizedTag));
                }
                if (resp.statusCode() == 404 || resp.statusCode() == 400) {
                    return Optional.empty();
                }
                if (resp.statusCode() == 403) {
                    log.error("Clash Royale API 403 Forbidden — check token/IP allowlist registration in Supercell developer portal");
                    throw new ClashRoyaleApiTransientException("403 Forbidden — token/IP not authorized");
                }
                lastError = new ClashRoyaleApiTransientException("HTTP " + resp.statusCode() + ": " + resp.body());
            } catch (IOException | InterruptedException e) {
                if (e instanceof InterruptedException) Thread.currentThread().interrupt();
                lastError = new ClashRoyaleApiTransientException("Network error calling Clash Royale API", e);
            }
            if (attempt < MAX_ATTEMPTS) {
                sleepBackoff(attempt);
            }
        }
        throw lastError;
    }

    private PlayerInfo parsePlayer(String body, String selfTag) throws ClashRoyaleApiTransientException {
        try {
            JsonNode node = objectMapper.readTree(body);
            return new PlayerInfo(
                    node.path("tag").asText(selfTag),
                    node.path("name").asText(""),
                    node.path("trophies").asInt(0),
                    node.path("wins").asInt(0),
                    node.path("threeCrownWins").asInt(0),
                    node.path("warDayWins").asInt(0),
                    node.path("totalDonations").asInt(0),
                    node.path("battleCount").asInt(0),
                    node.path("collectionLevel").asInt(0),
                    node.path("kingTowerLevel").asInt(0));
        } catch (Exception e) {
            throw new ClashRoyaleApiTransientException("Failed to parse Clash Royale player response", e);
        }
    }

    private void sleepBackoff(int attempt) {
        try {
            Thread.sleep(BASE_BACKOFF_MS * (1L << (attempt - 1)));
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }

    private String normalizeTag(String tag) {
        String t = tag.trim().toUpperCase();
        return t.startsWith("#") ? t.substring(1) : t;
    }
}
