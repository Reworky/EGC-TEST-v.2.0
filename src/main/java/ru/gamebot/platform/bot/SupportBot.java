package ru.gamebot.platform.bot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import ru.gamebot.platform.domain.model.AppSetting;
import ru.gamebot.platform.domain.model.SupportDraft;
import ru.gamebot.platform.domain.model.SupportMessage;
import ru.gamebot.platform.domain.repository.AppSettingRepository;
import ru.gamebot.platform.domain.repository.SupportDraftRepository;
import ru.gamebot.platform.domain.repository.SupportMessageRepository;
import ru.gamebot.platform.service.AdminService;
import ru.gamebot.platform.service.SupportDraftService;

/**
 * Бот поддержки (28.12.2026), этап 1: подключён к аккаунту Экси как business-бот, на входящие в личке готовит
 * черновик и присылает админу с кнопками. Сам игроку ничего не пишет.
 * Своя библиотека не нужна: telegrambots 6.9.7.1 не знает business_message, поэтому Bot API вызывается напрямую.
 * Включается переменной SUPPORT_BOT_TOKEN. Основной бот не затрагивается.
 * Важно: адрес запроса содержит токен - его нельзя писать в лог.
 */
@Slf4j
@Component
public class SupportBot {

    private static final String OFFSET_KEY = "support.offset";
    private static final String OWNER_KEY = "support.owner";
    private static final String CONNECTION_KEY = "support.connection";
    private static final int DAILY_LIMIT = 200;
    private static final int QUIET_SECONDS = 40;
    private static final int REPLY_WINDOW_HOURS = 24;

    private final String token;
    private final SupportDraftService draftService;
    private final SupportDraftRepository drafts;
    private final SupportMessageRepository messages;
    private final AppSettingRepository settings;
    private final AdminService adminService;
    private final ObjectMapper mapper;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
    /** Смена статуса черновика: поток приёма обновлений и поток генерации не должны мешать друг другу. */
    private final Object lock = new Object();
    private volatile boolean running;
    private Thread poller;
    private LocalDateTime cleanedAt = LocalDateTime.now().minusDays(1);

    public SupportBot(@Value("${support.bot-token:${SUPPORT_BOT_TOKEN:}}") String token,
                      SupportDraftService draftService,
                      SupportDraftRepository drafts,
                      SupportMessageRepository messages,
                      AppSettingRepository settings,
                      AdminService adminService,
                      ObjectMapper mapper) {
        this.token = token == null ? "" : token.trim();
        this.draftService = draftService;
        this.drafts = drafts;
        this.messages = messages;
        this.settings = settings;
        this.adminService = adminService;
        this.mapper = mapper;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        if (token.isEmpty()) {
            log.info("Support bot is off: SUPPORT_BOT_TOKEN not set");
            return;
        }
        if (!draftService.isEnabled()) {
            log.warn("Support bot is off: CLAUDE_API_KEY not set");
            return;
        }
        running = true;
        // прерванные перезапуском генерации возвращаем в очередь
        for (SupportDraft d : drafts.findByStatusInOrderByIdAsc(List.of(SupportDraft.GENERATING))) {
            d.setStatus(SupportDraft.WAITING);
            drafts.save(d);
        }
        poller = new Thread(this::poll, "support-bot-poll");
        poller.setDaemon(true);
        poller.start();
        worker.scheduleWithFixedDelay(this::tick, 15, 10, TimeUnit.SECONDS);
        log.info("Support bot started");
    }

    @PreDestroy
    public void stop() {
        running = false;
        if (poller != null) poller.interrupt();
        worker.shutdownNow();
    }

    // ───────────── приём обновлений ─────────────

    private void poll() {
        long offset = parseLong(setting(OFFSET_KEY));
        while (running) {
            try {
                JsonNode response = call("getUpdates", Map.of("offset", offset, "timeout", 50,
                        "allowed_updates", List.of("message", "callback_query", "business_connection", "business_message")), 65);
                if (!response.path("ok").asBoolean()) {
                    log.warn("Support bot getUpdates failed: {}", response.path("description").asText());
                    Thread.sleep(10_000);
                    continue;
                }
                for (JsonNode update : response.path("result")) {
                    offset = update.path("update_id").asLong() + 1;
                    try {
                        handle(update);
                    } catch (Exception e) {
                        log.error("Support bot update {} failed", update.path("update_id").asLong(), e);
                    }
                    saveSetting(OFFSET_KEY, String.valueOf(offset));
                }
            } catch (InterruptedException e) {
                return;
            } catch (Exception e) {
                log.warn("Support bot poll error: {}", e.getClass().getSimpleName());
                try {
                    Thread.sleep(5_000);
                } catch (InterruptedException interrupted) {
                    return;
                }
            }
        }
    }

    private void handle(JsonNode update) {
        if (update.has("business_connection")) onConnection(update.get("business_connection"));
        else if (update.has("business_message")) onBusinessMessage(update.get("business_message"));
        else if (update.has("callback_query")) onButton(update.get("callback_query"));
        else if (update.has("message")) onOwnerMessage(update.get("message"));
    }

    /** Подключить бота к себе может кто угодно, поэтому аккаунт разрешает только админ кнопкой. */
    private void onConnection(JsonNode connection) {
        String id = connection.path("id").asText();
        if (!connection.path("is_enabled").asBoolean()) {
            if (id.equals(approvedConnectionId())) {
                saveSetting(CONNECTION_KEY, "");
                notifyOwner("Бот отключён от аккаунта, черновики остановлены.", null);
            }
            return;
        }
        long accountId = connection.path("user").path("id").asLong();
        boolean canReply = connection.path("rights").path("can_reply").asBoolean();
        String approved = setting(CONNECTION_KEY);
        if (approved.endsWith(":" + accountId)) { // тот же аккаунт переподключил или поменял права
            saveSetting(CONNECTION_KEY, id + ":" + accountId);
            if (!canReply) notifyOwner("У бота нет права отвечать. Включите его в настройках аккаунта.", null);
            return;
        }
        saveSetting("support.pending", id + ":" + accountId);
        notifyOwner("Бота подключил аккаунт: " + name(connection.path("user")) + " (" + accountId + ")."
                + (canReply ? "" : "\nПрава отвечать пока нет.") + "\nГотовить черновики для его лички?",
                keyboard(List.of(List.of(button("Разрешить", "acc:ok"), button("Нет", "acc:no")))));
    }

    private void onBusinessMessage(JsonNode message) {
        String connectionId = message.path("business_connection_id").asText();
        String approved = setting(CONNECTION_KEY);
        int colon = approved.lastIndexOf(':');
        if (colon < 0 || !approved.substring(0, colon).equals(connectionId)) return;
        long accountId = parseLong(approved.substring(colon + 1));
        if (!"private".equals(message.path("chat").path("type").asText())) return;
        long chatId = message.path("chat").path("id").asLong();
        String body = body(message);
        boolean fromPlayer = message.path("from").path("id").asLong() != accountId;
        if (message.has("sender_business_bot")) return; // наше же отправленное сообщение уже в истории
        saveMessage(chatId, fromPlayer, body);
        synchronized (lock) {
            List<SupportDraft> open = drafts.findByChatIdAndStatusIn(chatId,
                    List.of(SupportDraft.WAITING, SupportDraft.GENERATING, SupportDraft.READY));
            if (!fromPlayer) { // владелец ответил сам - черновик не нужен
                open.forEach(d -> close(d, SupportDraft.CANCELLED, "Вы ответили сами"));
                return;
            }
            if (message.path("from").path("is_bot").asBoolean()) return;
            SupportDraft waiting = open.stream().filter(d -> SupportDraft.WAITING.equals(d.getStatus())).findFirst().orElse(null);
            open.stream().filter(d -> !SupportDraft.WAITING.equals(d.getStatus()))
                    .forEach(d -> close(d, SupportDraft.CANCELLED, "Игрок написал ещё, будет новый черновик"));
            if (waiting == null) {
                waiting = new SupportDraft();
                waiting.setChatId(chatId);
                waiting.setCreatedAt(LocalDateTime.now());
                waiting.setStatus(SupportDraft.WAITING);
                waiting.setQuestion(cut(body, 4000));
            } else {
                waiting.setQuestion(cut(waiting.getQuestion() + "\n" + body, 4000));
            }
            waiting.setConnectionId(connectionId);
            waiting.setPlayerName(cut(name(message.path("from")), 255));
            waiting.setLastIncomingAt(LocalDateTime.now());
            drafts.save(waiting);
        }
    }

    private void onButton(JsonNode query) {
        String callbackId = query.path("id").asText();
        if (!adminService.resolvedAdminIds().contains(query.path("from").path("id").asLong())) {
            answerButton(callbackId, "Только для админов");
            return;
        }
        String data = query.path("data").asText();
        if (data.startsWith("acc:")) {
            String pending = setting("support.pending");
            if ("acc:ok".equals(data) && !pending.isEmpty()) {
                saveSetting(CONNECTION_KEY, pending);
                notifyOwner("Аккаунт разрешён. Черновики будут приходить сюда.", null);
            }
            saveSetting("support.pending", "");
            answerButton(callbackId, "Готово");
            return;
        }
        int colon = data.indexOf(':');
        if (colon < 0) return;
        String action = data.substring(0, colon);
        synchronized (lock) {
            SupportDraft draft = drafts.findById(parseLong(data.substring(colon + 1))).orElse(null);
            if (draft == null || !SupportDraft.READY.equals(draft.getStatus())) {
                answerButton(callbackId, "Черновик уже закрыт");
                return;
            }
            switch (action) {
                case "send" -> answerButton(callbackId, send(draft, draft.getAnswer()) ? "Отправлено" : "Не отправилось");
                case "skip" -> {
                    close(draft, SupportDraft.SKIPPED, "Пропущено");
                    answerButton(callbackId, "Пропущено");
                }
                case "edit" -> {
                    answerButton(callbackId, "");
                    notifyOwner("Ответьте на сообщение с черновиком своим текстом - он уйдёт игроку "
                            + draft.getPlayerName() + ".", null);
                }
                default -> answerButton(callbackId, "");
            }
        }
    }

    /** Личка самого бота: /start админа запоминает, куда слать черновики; ответ на карточку - свой текст игроку. */
    private void onOwnerMessage(JsonNode message) {
        if (!"private".equals(message.path("chat").path("type").asText())) return;
        long fromId = message.path("from").path("id").asLong();
        if (!adminService.resolvedAdminIds().contains(fromId)) return;
        String text = message.path("text").asText("").trim();
        if (text.startsWith("/start")) {
            saveSetting(OWNER_KEY, String.valueOf(fromId));
            notifyOwner("Черновики ответов будут приходить сюда.\n\nПодключите этого бота в настройках аккаунта Экси "
                    + "(автоматизация чатов) с правом отвечать.\n/stats - сколько черновиков за сутки.", null);
            return;
        }
        if (text.equals("/stats")) {
            LocalDateTime day = LocalDateTime.now().minusHours(24);
            notifyOwner("За сутки черновиков: " + drafts.countByCreatedAtAfter(day)
                    + "\nОтправлено: " + drafts.countByStatusAndCreatedAtAfter(SupportDraft.SENT, day)
                    + "\nПропущено: " + drafts.countByStatusAndCreatedAtAfter(SupportDraft.SKIPPED, day), null);
            return;
        }
        long replyTo = message.path("reply_to_message").path("message_id").asLong();
        if (replyTo == 0 || text.isEmpty()) return;
        synchronized (lock) {
            SupportDraft draft = drafts.findByCardMessageId(replyTo).stream().findFirst().orElse(null);
            if (draft == null || !SupportDraft.READY.equals(draft.getStatus())) {
                notifyOwner("Этот черновик уже закрыт, текст не отправлен.", null);
                return;
            }
            if (send(draft, text)) notifyOwner("Ваш текст отправлен: " + draft.getPlayerName(), null);
        }
    }

    // ───────────── генерация ─────────────

    private void tick() {
        try {
            if (cleanedAt.isBefore(LocalDateTime.now().minusHours(12))) {
                cleanedAt = LocalDateTime.now();
                messages.deleteByCreatedAtBefore(LocalDateTime.now().minusDays(30));
            }
            expireOld();
            for (SupportDraft candidate : drafts.findByStatusInOrderByIdAsc(List.of(SupportDraft.WAITING))) {
                if (candidate.getLastIncomingAt().isAfter(LocalDateTime.now().minusSeconds(QUIET_SECONDS))) continue;
                prepare(candidate.getId());
            }
        } catch (Exception e) {
            log.error("Support bot tick failed", e);
        }
    }

    private void expireOld() {
        synchronized (lock) {
            LocalDateTime border = LocalDateTime.now().minusHours(REPLY_WINDOW_HOURS);
            drafts.findByStatusInOrderByIdAsc(List.of(SupportDraft.WAITING, SupportDraft.READY)).stream()
                    .filter(d -> d.getLastIncomingAt().isBefore(border))
                    .forEach(d -> close(d, SupportDraft.EXPIRED, "Прошло 24 часа, ответить через бота уже нельзя"));
        }
    }

    private void prepare(Long draftId) {
        SupportDraft draft;
        synchronized (lock) {
            draft = drafts.findById(draftId).orElse(null);
            if (draft == null || !SupportDraft.WAITING.equals(draft.getStatus())) return;
            draft.setStatus(SupportDraft.GENERATING);
            drafts.save(draft);
        }
        SupportDraftService.Answer answer = null;
        boolean overLimit = drafts.countByCreatedAtAfter(LocalDateTime.now().minusHours(24)) > DAILY_LIMIT;
        if (!overLimit) {
            try {
                answer = draftService.generate(draft.getChatId(), messages.findTop20ByChatIdOrderByIdDesc(draft.getChatId()));
            } catch (Exception e) {
                log.error("Support draft {} generation failed", draftId, e);
            }
        }
        synchronized (lock) {
            draft = drafts.findById(draftId).orElse(null);
            if (draft == null || !SupportDraft.GENERATING.equals(draft.getStatus())) return; // пока думали, черновик отменили
            if (answer == null) {
                close(draft, SupportDraft.SKIPPED, null);
                notifyOwner(draft.getPlayerName() + " пишет:\n" + cut(draft.getQuestion(), 1500) + "\n\nЧерновика нет: "
                        + (overLimit ? "исчерпан дневной лимит." : "Claude не ответил.") + " Ответьте вручную.", null);
                return;
            }
            draft.setAnswer(cut(answer.reply(), 4000));
            draft.setTopic(cut(answer.topic(), 64));
            draft.setBasis(cut(answer.basis(), 500));
            draft.setNeedsHuman(answer.needsHuman());
            draft.setStatus(SupportDraft.READY);
            Long cardId = notifyOwner(card(draft), keyboard(List.of(
                    List.of(button("Отправить", "send:" + draftId)),
                    List.of(button("Изменить", "edit:" + draftId), button("Пропустить", "skip:" + draftId)))));
            if (cardId == null) draft.setStatus(SupportDraft.SKIPPED);
            draft.setCardMessageId(cardId);
            drafts.save(draft);
        }
    }

    private String card(SupportDraft draft) {
        return (Boolean.TRUE.equals(draft.getNeedsHuman()) ? "⚠️ Нужно ваше решение\n" : "")
                + draft.getPlayerName() + " (" + draft.getChatId() + ")\n\n"
                + "Вопрос:\n" + cut(draft.getQuestion(), 1200) + "\n\n"
                + "Черновик:\n" + cut(draft.getAnswer(), 2000) + "\n\n"
                + "Тема: " + draft.getTopic() + "\nОснование: " + draft.getBasis();
    }

    // ───────────── отправка ─────────────

    /** Вызывать под lock: статус уже проверен, повторное нажатие не отправит второй раз. */
    private boolean send(SupportDraft draft, String text) {
        String approved = setting(CONNECTION_KEY);
        String connectionId = approved.contains(":") ? approved.substring(0, approved.lastIndexOf(':')) : "";
        if (connectionId.isEmpty()) {
            notifyOwner("Аккаунт не подключён, сообщение не отправлено.", null);
            return false;
        }
        try {
            JsonNode response = call("sendMessage", Map.of("business_connection_id", connectionId,
                    "chat_id", draft.getChatId(), "text", cut(text, 4000)), 20);
            if (!response.path("ok").asBoolean()) {
                notifyOwner("Не отправилось: " + response.path("description").asText(), null);
                return false;
            }
        } catch (Exception e) {
            log.warn("Support send failed: {}", e.getClass().getSimpleName());
            notifyOwner("Связь с Telegram оборвалась. Проверьте чат игрока перед повторной отправкой.", null);
            return false;
        }
        draft.setAnswer(cut(text, 4000));
        saveMessage(draft.getChatId(), false, text);
        close(draft, SupportDraft.SENT, "Отправлено");
        return true;
    }

    private void close(SupportDraft draft, String status, String note) {
        draft.setStatus(status);
        drafts.save(draft);
        long owner = parseLong(setting(OWNER_KEY));
        if (note == null || draft.getCardMessageId() == null || owner == 0) return;
        try {
            call("editMessageText", Map.of("chat_id", owner, "message_id", draft.getCardMessageId(),
                    "text", cut(card(draft), 3900) + "\n\n" + note), 20);
        } catch (Exception e) {
            log.warn("Support card edit failed: {}", e.getClass().getSimpleName());
        }
    }

    // ───────────── служебное ─────────────

    /** Сообщение админу в личку бота (кто нажал /start). Возвращает id сообщения или null. */
    private Long notifyOwner(String text, Map<String, Object> keyboard) {
        long owner = parseLong(setting(OWNER_KEY));
        if (owner == 0) {
            log.warn("Support bot: no owner yet, an admin must press /start");
            return null;
        }
        try {
            Map<String, Object> body = new java.util.HashMap<>();
            body.put("chat_id", owner);
            body.put("text", cut(text, 4000));
            if (keyboard != null) body.put("reply_markup", keyboard);
            JsonNode response = call("sendMessage", body, 20);
            if (response.path("ok").asBoolean()) return response.path("result").path("message_id").asLong();
            log.warn("Support notify failed: {}", response.path("description").asText());
        } catch (Exception e) {
            log.warn("Support notify failed: {}", e.getClass().getSimpleName());
        }
        return null;
    }

    private void answerButton(String callbackId, String text) {
        try {
            call("answerCallbackQuery", Map.of("callback_query_id", callbackId, "text", text), 10);
        } catch (Exception e) {
            log.warn("Support answerCallbackQuery failed: {}", e.getClass().getSimpleName());
        }
    }

    private JsonNode call(String method, Map<String, Object> body, int timeoutSeconds) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("https://api.telegram.org/bot" + token + "/" + method))
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)))
                .build();
        return mapper.readTree(http.send(request, HttpResponse.BodyHandlers.ofString()).body());
    }

    private static Map<String, Object> keyboard(List<List<Map<String, String>>> rows) {
        return Map.of("inline_keyboard", rows);
    }

    private static Map<String, String> button(String text, String data) {
        return Map.of("text", text, "callback_data", data);
    }

    private String approvedConnectionId() {
        String approved = setting(CONNECTION_KEY);
        return approved.contains(":") ? approved.substring(0, approved.lastIndexOf(':')) : "";
    }

    private void saveMessage(long chatId, boolean fromPlayer, String body) {
        SupportMessage m = new SupportMessage();
        m.setChatId(chatId);
        m.setFromPlayer(fromPlayer);
        m.setBody(cut(body, 4000));
        m.setCreatedAt(LocalDateTime.now());
        messages.save(m);
    }

    private String setting(String key) {
        return settings.findById(key).map(AppSetting::getValue).orElse("");
    }

    private void saveSetting(String key, String value) {
        AppSetting s = settings.findById(key).orElseGet(AppSetting::new);
        s.setKey(key);
        s.setValue(value);
        settings.save(s);
    }

    private static String body(JsonNode message) {
        if (message.has("text")) return message.path("text").asText();
        String kind = message.has("photo") ? "[фото]" : message.has("voice") ? "[голосовое]"
                : message.has("video") ? "[видео]" : message.has("sticker") ? "[стикер]" : "[вложение]";
        String caption = message.path("caption").asText("");
        return caption.isEmpty() ? kind : kind + " " + caption;
    }

    private static String name(JsonNode user) {
        String full = (user.path("first_name").asText("") + " " + user.path("last_name").asText("")).trim();
        String username = user.path("username").asText("");
        return username.isEmpty() ? full : full + " @" + username;
    }

    private static String cut(String s, int max) {
        if (s == null) return "";
        if (s.length() <= max) return s;
        int end = Character.isHighSurrogate(s.charAt(max - 1)) ? max - 1 : max;
        return s.substring(0, end);
    }

    private static long parseLong(String s) {
        try {
            return s == null || s.isBlank() ? 0 : Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
