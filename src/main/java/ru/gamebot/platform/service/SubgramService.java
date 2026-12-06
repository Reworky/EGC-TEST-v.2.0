package ru.gamebot.platform.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.gamebot.platform.domain.model.SubgramCompletion;
import ru.gamebot.platform.domain.repository.SubgramCompletionRepository;

/**
 * Партнёры SubGram в VPN-боте (06.12.2026): раздел «Партнёры» показывает каналы и боты спонсоров (POST https://api.subgram.org/get-sponsors, заголовок Auth),
 * подписки учитываются в subgram_completions. Ключ бота SubGram - переменная SUBGRAM_API_KEY, выдаётся после модерации бота; пока она пустая, раздел скрыт.
 * Игрок не получает за подписку ничего в VPN-боте (решение владельца). Сетевые запросы идут вне транзакций; при ошибке сети/API игрока пропускаем.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SubgramService {

    /** Название раздела: одно и то же в VPN-боте и в основном боте (решение владельца 06.12.2026). */
    public static final String SECTION_LABEL = "🤝 Партнёры";
    /** Сколько спонсоров показывать за раз (3 или 5 - решим после модерации). */
    public static final int MAX_SPONSORS = 5;
    private static final String API = "https://api.subgram.org/get-sponsors";
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    private final SubgramCompletionRepository completionRepository;
    private final ru.gamebot.platform.domain.repository.SubgramOpenRepository openRepository;
    private final ObjectMapper objectMapper;

    @Value("${app.subgram-api-key:}")
    private String key;

    public boolean enabled() {
        return key != null && !key.isBlank();
    }

    /** Ресурс спонсора. Показывать и требовать подписку только при unsubscribed и availableNow (правило из документации SubGram). */
    public record Sponsor(String resourceId, String link, String name, String buttonText, String type, String status, boolean availableNow) {
        public boolean pending() {
            return "unsubscribed".equalsIgnoreCase(status) && availableNow && link != null && !link.isBlank();
        }

        public boolean done() {
            return "subscribed".equalsIgnoreCase(status);
        }
    }

    /** Ответ get-sponsors: ok - показывать нечего (всё выполнено или спонсоров нет), warning - есть невыполненные, error - сбой (игрока пропускаем). */
    public record Offer(String status, List<Sponsor> sponsors) {
        public static Offer error() {
            return new Offer("error", List.of());
        }
    }

    public Offer fetch(Long telegramId, String firstName, String username, String languageCode, boolean premium) {
        if (!enabled() || telegramId == null) return Offer.error();
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("user_id", telegramId);
            body.put("chat_id", telegramId);
            body.put("action", "subscribe");
            body.put("max_sponsors", MAX_SPONSORS);
            body.put("get_links", 1);
            body.put("is_premium", premium);
            if (firstName != null && !firstName.isBlank()) body.put("first_name", firstName);
            if (username != null && !username.isBlank()) body.put("username", username);
            if (languageCode != null && !languageCode.isBlank()) body.put("language_code", languageCode);
            HttpRequest req = HttpRequest.newBuilder(URI.create(API))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json")
                    .header("Auth", key)
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                    .build();
            HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
            JsonNode root = objectMapper.readTree(resp.body());
            String status = root.path("status").asText("");
            if ("error".equalsIgnoreCase(status) || status.isBlank()) {
                log.warn("[SubGram] get-sponsors error for {}: HTTP {} {}", telegramId, resp.statusCode(), root.path("message").asText(""));
                return Offer.error();
            }
            List<Sponsor> sponsors = new ArrayList<>();
            for (JsonNode s : root.path("additional").path("sponsors")) {
                sponsors.add(new Sponsor(s.path("resource_id").asText(""), s.path("link").asText(""), s.path("resource_name").asText(""),
                        s.path("button_text").asText(""), s.path("type").asText(""), s.path("status").asText(""), s.path("available_now").asBoolean(false)));
            }
            return new Offer(status.toLowerCase(), sponsors);
        } catch (Exception e) {
            log.warn("[SubGram] get-sponsors failed for {}: {}", telegramId, e.getMessage());
            return Offer.error();
        }
    }

    /** Открытие раздела игроком (для сводки в аналитике). Сбой записи раздел не ломает. */
    public void recordOpen(Long telegramId, int shown) {
        try {
            ru.gamebot.platform.domain.model.SubgramOpen o = new ru.gamebot.platform.domain.model.SubgramOpen();
            o.setTelegramId(telegramId);
            o.setShownCount(shown);
            o.setOpenedAt(LocalDateTime.now());
            openRepository.save(o);
        } catch (Exception e) {
            log.warn("[SubGram] recordOpen failed for {}: {}", telegramId, e.getMessage());
        }
    }

    /** Запоминает выполненные подписки (status=subscribed), по одной строке на пару «игрок + ресурс». Возвращает, сколько новых. */
    @Transactional
    public int recordDone(Long telegramId, List<Sponsor> sponsors) {
        int added = 0;
        for (Sponsor s : sponsors) {
            if (!s.done() || s.resourceId().isBlank() || completionRepository.existsByTelegramIdAndResourceId(telegramId, s.resourceId())) continue;
            SubgramCompletion c = new SubgramCompletion();
            c.setTelegramId(telegramId);
            c.setResourceId(s.resourceId().length() > 128 ? s.resourceId().substring(0, 128) : s.resourceId());
            c.setResourceType(s.type() == null || s.type().isBlank() ? null : s.type().length() > 32 ? s.type().substring(0, 32) : s.type());
            c.setResourceName(s.name() == null || s.name().isBlank() ? null : s.name().length() > 255 ? s.name().substring(0, 255) : s.name());
            c.setCompletedAt(LocalDateTime.now());
            completionRepository.save(c);
            added++;
        }
        return added;
    }
}
