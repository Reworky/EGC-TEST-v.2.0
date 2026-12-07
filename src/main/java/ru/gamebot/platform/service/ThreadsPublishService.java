package ru.gamebot.platform.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import ru.gamebot.platform.domain.model.AppSetting;
import ru.gamebot.platform.domain.model.ThreadsPostLog;
import ru.gamebot.platform.domain.repository.AppSettingRepository;
import ru.gamebot.platform.domain.repository.ThreadsPostLogRepository;
import ru.gamebot.platform.event.ThreadsAlertEvent;

/**
 * Автопубликация месячного контент-плана в Threads (решение владельца 23.11.2026: всё на автомате, без согласования каждого поста).
 *
 * Два аккаунта: проекта (MAIN, threads_posts.json, THREADS_*) и личный владельца (OWNER, threads_owner_posts.json,
 * THREADS_OWNER_*), у каждого свой выключатель, токен и зазор между постами. Посты в ресурсе: key, at (UTC), rubric, text, необязательные tag (тематический тег Threads, один на пост, до 50 символов, без точки и &), reply (ответ-ссылка под своим постом,
 * публикуется со следующего тика, то есть через ~5 минут) и image (публичный URL картинки). Токены {{LINK}}, {{CHANNEL}}, {{PAYOUTS}} в text/reply
 * заменяются ссылками. Без картинок бот ничего не генерирует и не стоит кредитов.
 *
 * Безопасность по бэклогу: выключено по умолчанию (THREADS_ENABLED или app_settings threads.enabled); за один тик уходит не больше одного поста;
 * между постами не меньше 3 часов; пост, опоздавший больше чем на 12 часов, пропускается (SKIPPED), а не выходит пачкой. Запись в журнал
 * (PENDING) создаётся до обращения к API, поэтому при сбое пост не задваивается: зависший PENDING помечается FAILED и админам приходит алерт.
 * Токен Threads живёт 60 дней и продлевается сам (th_refresh_token); при сбоях админы предупреждаются.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ThreadsPublishService {

    private static final String API = "https://graph.threads.net/v1.0";
    private static final Duration MAX_OVERDUE = Duration.ofHours(12);
    private static final Duration MIN_GAP = Duration.ofHours(3);
    private static final Duration STUCK_AFTER = Duration.ofMinutes(15);
    private static final int MAX_ATTEMPTS = 3;
    private static final int NOTIFY_FIRST = 3;

    /** Аккаунт проекта (EGC) и личный аккаунт владельца: свой план, свой токен, свой выключатель. */
    public static final String MAIN = "main";
    public static final String OWNER = "owner";
    public static final List<String> ACCOUNTS = List.of(MAIN, OWNER);

    private final ThreadsPostLogRepository logRepository;
    private final AppSettingRepository settingRepository;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher eventPublisher;

    @Value("${THREADS_ENABLED:false}")
    private boolean envEnabled;
    @Value("${THREADS_USER_ID:}")
    private String userId;
    @Value("${THREADS_ACCESS_TOKEN:}")
    private String envToken;
    @Value("${THREADS_OWNER_ENABLED:false}")
    private boolean ownerEnvEnabled;
    @Value("${THREADS_OWNER_USER_ID:}")
    private String ownerUserId;
    @Value("${THREADS_OWNER_ACCESS_TOKEN:}")
    private String ownerEnvToken;
    @Value("${THREADS_LINK:https://t.me/invitetogamebot}")
    private String botLink;
    @Value("${THREADS_CHANNEL_LINK:https://t.me/exgamingclub}")
    private String channelLink;
    @Value("${THREADS_PAYOUTS_LINK:https://t.me/egc_payouts}")
    private String payoutsLink;
    @Value("${THREADS_VPN_LINK:https://t.me/egc_vpn_bot}")
    private String vpnLink;

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final Map<String, Integer> attempts = new HashMap<>();
    private final Map<String, List<JsonNode>> cachedPosts = new HashMap<>();

    public record Plan(String key, LocalDateTime at, String rubric, String text, String reply, String image, String tag) {}

    // ---------------------------------------------------------------- аккаунты и настройки

    private static String acc(String a) {
        return OWNER.equals(a) ? OWNER : MAIN;
    }

    /** Префикс ключей app_settings: у аккаунта проекта прежние threads.*, у личного threads.owner.* */
    private static String k(String a, String name) {
        return (OWNER.equals(acc(a)) ? "threads.owner." : "threads.") + name;
    }

    private static String resource(String a) {
        return OWNER.equals(acc(a)) ? "/threads_owner_posts.json" : "/threads_posts.json";
    }

    public String title(String a) {
        return OWNER.equals(acc(a)) ? "Личный аккаунт" : "Аккаунт проекта";
    }

    private String uid(String a) {
        return OWNER.equals(acc(a)) ? ownerUserId : userId;
    }

    private String envHint(String a) {
        return OWNER.equals(acc(a)) ? "THREADS_OWNER_USER_ID или THREADS_OWNER_ACCESS_TOKEN" : "THREADS_USER_ID или THREADS_ACCESS_TOKEN";
    }

    public boolean isEnabled(String a) {
        String v = getSetting(k(a, "enabled"));
        if (v != null && !v.isBlank()) return Boolean.parseBoolean(v.trim());
        return OWNER.equals(acc(a)) ? ownerEnvEnabled : envEnabled;
    }

    public void setEnabled(String a, boolean on) {
        putSetting(k(a, "enabled"), String.valueOf(on));
    }

    public boolean isConfigured(String a) {
        String u = uid(a), t = token(a);
        return u != null && !u.isBlank() && t != null && !t.isBlank();
    }

    private String token(String a) {
        String t = getSetting(k(a, "token"));
        if (t != null && !t.isBlank()) return t.trim();
        return OWNER.equals(acc(a)) ? ownerEnvToken : envToken;
    }

    private String getSetting(String key) {
        return settingRepository.findById(key).map(AppSetting::getValue).orElse(null);
    }

    private void putSetting(String key, String value) {
        AppSetting s = settingRepository.findById(key).orElseGet(() -> {
            AppSetting n = new AppSetting();
            n.setKey(key);
            return n;
        });
        s.setValue(value);
        settingRepository.save(s);
    }

    // ---------------------------------------------------------------- план

    public synchronized List<Plan> plans(String a) {
        List<Plan> out = new ArrayList<>();
        String res = resource(a);
        try {
            List<JsonNode> cached = cachedPosts.get(res);
            if (cached == null) {
                try (InputStream is = getClass().getResourceAsStream(res)) {
                    if (is == null) {
                        log.warn("[Threads] resource {} not found", res);
                        return out;
                    }
                    List<JsonNode> list = new ArrayList<>();
                    objectMapper.readTree(is).forEach(list::add);
                    cachedPosts.put(res, list);
                    cached = list;
                }
            }
            for (JsonNode n : cached) {
                if (n.path("disabled").asBoolean(false)) continue;
                String key = n.path("key").asText("");
                String text = n.path("text").asText("");
                String at = n.path("at").asText("");
                if (key.isBlank() || text.isBlank() || at.isBlank()) continue;
                String reply = n.path("reply").asText("");
                String image = n.path("image").asText("");
                String tag = n.path("tag").asText("");
                out.add(new Plan(key, LocalDateTime.parse(at), n.path("rubric").asText(""),
                        subst(text), reply.isBlank() ? null : subst(reply), image.isBlank() ? null : image, tag.isBlank() ? null : tag));
            }
        } catch (Exception e) {
            log.warn("[Threads] failed to read plan {}: {}", res, e.getMessage());
        }
        out.sort(Comparator.comparing(Plan::at));
        return out;
    }

    private java.util.Set<String> planKeys(String a) {
        java.util.Set<String> keys = new java.util.HashSet<>();
        plans(a).forEach(p -> keys.add(p.key()));
        return keys;
    }

    /** Журнал только этого аккаунта: записи, чьи ключи есть в его плане (ключи планов не пересекаются: td-, to-). */
    private List<ThreadsPostLog> logs(String a) {
        java.util.Set<String> keys = planKeys(a);
        return logRepository.findAll().stream().filter(l -> keys.contains(l.getPostKey())).toList();
    }

    private String subst(String s) {
        return s.replace("{{LINK}}", botLink).replace("{{CHANNEL}}", channelLink).replace("{{PAYOUTS}}", payoutsLink).replace("{{VPN}}", vpnLink);
    }

    // ---------------------------------------------------------------- тик

    @Scheduled(fixedDelay = 300_000, initialDelay = 240_000)
    public void tick() {
        for (String a : ACCOUNTS) {
            try {
                if (!isEnabled(a) || !isConfigured(a)) continue;
                refreshTokenIfNeeded(a);
                failStuck(a);
                publishPendingReplies(a);
                publishNextPost(a);
            } catch (Exception e) {
                log.warn("[Threads:{}] tick failed: {}", a, e.getMessage());
            }
        }
    }

    private void failStuck(String a) {
        LocalDateTime limit = LocalDateTime.now().minus(STUCK_AFTER);
        java.util.Set<String> keys = planKeys(a);
        for (ThreadsPostLog l : logRepository.findByStatus(ThreadsPostLog.PENDING)) {
            if (keys.contains(l.getPostKey()) && l.getCreatedAt().isBefore(limit)) {
                l.setStatus(ThreadsPostLog.FAILED);
                l.setError("Зависла в PENDING: неизвестно, ушёл ли пост. Проверьте ленту Threads, повторно сам не отправлю.");
                logRepository.save(l);
                alert("⚠️ <b>Threads (" + esc(title(a)) + "): пост " + esc(l.getPostKey()) + " завис</b>\n\nНе знаю, вышел ли он. Посмотрите ленту аккаунта: если поста нет, опубликуйте его вручную. Повторно бот его не отправит.");
            }
        }
    }

    private void publishNextPost(String a) {
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        List<ThreadsPostLog> all = logs(a);
        Map<String, ThreadsPostLog> byKey = new HashMap<>();
        LocalDateTime lastPublished = null;
        for (ThreadsPostLog l : all) {
            byKey.put(l.getPostKey(), l);
            if (ThreadsPostLog.PUBLISHED.equals(l.getStatus()) && l.getPublishedAt() != null
                    && (lastPublished == null || l.getPublishedAt().isAfter(lastPublished))) {
                lastPublished = l.getPublishedAt();
            }
        }
        // PENDING без завершения: не начинаем новый пост, пока не разобрались
        if (all.stream().anyMatch(l -> ThreadsPostLog.PENDING.equals(l.getStatus()))) return;

        Plan next = null;
        for (Plan p : plans(a)) {
            if (byKey.containsKey(p.key())) continue;
            if (p.at().isAfter(now)) break;
            if (Duration.between(p.at(), now).compareTo(MAX_OVERDUE) > 0) {
                ThreadsPostLog skipped = new ThreadsPostLog();
                skipped.setPostKey(p.key());
                skipped.setStatus(ThreadsPostLog.SKIPPED);
                skipped.setError("Опоздал больше чем на 12 часов");
                logRepository.save(skipped);
                continue;
            }
            next = p;
            break;
        }
        if (next == null) return;
        if (lastPublished != null && Duration.between(lastPublished, LocalDateTime.now()).compareTo(MIN_GAP) < 0) return;

        ThreadsPostLog entry = new ThreadsPostLog();
        entry.setPostKey(next.key());
        entry = logRepository.save(entry);
        String who = esc(title(a));
        try {
            String id = createAndPublish(a, next.text(), next.image(), null, next.tag());
            entry.setStatus(ThreadsPostLog.PUBLISHED);
            entry.setThreadsId(id);
            entry.setPublishedAt(LocalDateTime.now());
            entry.setReplyPending(next.reply() != null);
            logRepository.save(entry);
            attempts.remove(next.key());
            long published = logs(a).stream().filter(l -> ThreadsPostLog.PUBLISHED.equals(l.getStatus())).count();
            log.info("[Threads:{}] published {} -> {}", a, next.key(), id);
            if (published <= NOTIFY_FIRST) {
                alert("🧵 <b>Threads (" + who + "): опубликован пост " + esc(next.key()) + "</b> (" + esc(next.rubric()) + ")\n\n" + esc(shorten(next.text(), 200))
                        + "\n\nПервые " + NOTIFY_FIRST + " публикации показываю, дальше молча, об ошибках сообщу.");
            }
        } catch (ThreadsException e) {
            int n = attempts.merge(next.key(), 1, Integer::sum);
            if (e.unknownOutcome()) {
                entry.setStatus(ThreadsPostLog.FAILED);
                entry.setError(truncate(e.getMessage()));
                logRepository.save(entry);
                alert("⚠️ <b>Threads (" + who + "): пост " + esc(next.key()) + ", неясный результат</b>\n\n" + esc(truncate(e.getMessage()))
                        + "\n\nПроверьте ленту. Повторно бот не отправит.");
            } else if (n >= MAX_ATTEMPTS) {
                entry.setStatus(ThreadsPostLog.FAILED);
                entry.setError(truncate(e.getMessage()));
                logRepository.save(entry);
                alert("⚠️ <b>Threads (" + who + "): пост " + esc(next.key()) + " не ушёл после " + MAX_ATTEMPTS + " попыток</b>\n\n" + esc(truncate(e.getMessage()))
                        + "\n\nЧаще всего это просроченный токен. Остальные посты продолжат выходить по плану.");
            } else {
                // пост точно не вышел (ошибка до публикации): снимаем запись, следующий тик повторит
                logRepository.delete(entry);
                log.warn("[Threads:{}] attempt {} for {} failed: {}", a, n, next.key(), e.getMessage());
            }
        }
    }

    private void publishPendingReplies(String a) {
        Map<String, Plan> plans = new HashMap<>();
        for (Plan p : plans(a)) plans.put(p.key(), p);
        for (ThreadsPostLog l : logRepository.findByReplyPendingTrue()) {
            Plan p = plans.get(l.getPostKey());
            if (p == null) continue; // запись другого аккаунта
            l.setReplyPending(false); // одна попытка: ответ-ссылка не должен задвоиться
            logRepository.save(l);
            if (p.reply() == null || l.getThreadsId() == null) continue;
            try {
                createAndPublish(a, p.reply(), null, l.getThreadsId(), null);
            } catch (ThreadsException e) {
                alert("⚠️ <b>Threads (" + esc(title(a)) + "): ответ со ссылкой под постом " + esc(l.getPostKey()) + " не вышел</b>\n\n" + esc(truncate(e.getMessage()))
                        + "\n\nСам пост опубликован. При желании добавьте ссылку вручную:\n" + esc(p.reply()));
            }
        }
    }

    // ---------------------------------------------------------------- API

    private static class ThreadsException extends Exception {
        private final boolean unknownOutcome;
        ThreadsException(String msg, boolean unknownOutcome) {
            super(msg);
            this.unknownOutcome = unknownOutcome;
        }
        boolean unknownOutcome() { return unknownOutcome; }
    }

    /** Создаёт контейнер и публикует его. Ошибка на создании контейнера: пост точно не вышел; ошибка на публикации: исход неизвестен. */
    private String createAndPublish(String a, String text, String imageUrl, String replyToId, String topicTag) throws ThreadsException {
        Map<String, String> p = new HashMap<>();
        if (imageUrl != null) {
            p.put("media_type", "IMAGE");
            p.put("image_url", imageUrl);
        } else {
            p.put("media_type", "TEXT");
        }
        p.put("text", text);
        if (replyToId != null) p.put("reply_to_id", replyToId);
        if (topicTag != null) p.put("topic_tag", topicTag);
        String containerId = call(a, "POST", API + "/" + uid(a) + "/threads", p, false).path("id").asText("");
        if (containerId.isBlank()) throw new ThreadsException("Threads не вернул id контейнера", false);

        // текст готов сразу, картинке нужно время: ждём статус FINISHED (до ~60 секунд)
        waitForContainer(a, containerId, imageUrl != null ? 12 : 1);

        Map<String, String> pub = new HashMap<>();
        pub.put("creation_id", containerId);
        String id = call(a, "POST", API + "/" + uid(a) + "/threads_publish", pub, true).path("id").asText("");
        if (id.isBlank()) throw new ThreadsException("Threads не вернул id опубликованного поста", true);
        return id;
    }

    private void waitForContainer(String a, String containerId, int tries) throws ThreadsException {
        for (int i = 0; i < tries; i++) {
            try {
                Thread.sleep(5000);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new ThreadsException("Прервано", false);
            }
            JsonNode st = call(a, "GET", API + "/" + containerId + "?fields=status,error_message", Map.of(), false);
            String status = st.path("status").asText("");
            if ("FINISHED".equals(status)) return;
            if ("ERROR".equals(status) || "EXPIRED".equals(status)) {
                throw new ThreadsException("Контейнер " + status + ": " + st.path("error_message").asText(""), false);
            }
        }
    }

    private JsonNode call(String a, String method, String url, Map<String, String> params, boolean publishStep) throws ThreadsException {
        try {
            StringBuilder form = new StringBuilder();
            for (Map.Entry<String, String> e : params.entrySet()) {
                if (form.length() > 0) form.append('&');
                form.append(URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8)).append('=')
                        .append(URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8));
            }
            if (form.length() > 0) form.append('&');
            form.append("access_token=").append(URLEncoder.encode(token(a), StandardCharsets.UTF_8));
            HttpRequest.Builder b = HttpRequest.newBuilder().timeout(Duration.ofSeconds(30));
            if ("POST".equals(method)) {
                b.uri(URI.create(url)).header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString(form.toString()));
            } else {
                b.uri(URI.create(url + (url.contains("?") ? "&" : "?") + form)).GET();
            }
            HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
            JsonNode body = objectMapper.readTree(r.body() == null || r.body().isBlank() ? "{}" : r.body());
            if (r.statusCode() / 100 != 2) {
                String msg = body.path("error").path("message").asText(truncate(r.body()));
                throw new ThreadsException("HTTP " + r.statusCode() + ": " + msg, publishStep && r.statusCode() >= 500);
            }
            return body;
        } catch (ThreadsException e) {
            throw e;
        } catch (java.io.IOException e) {
            throw new ThreadsException("Сеть: " + e.getClass().getSimpleName() + " " + e.getMessage(), publishStep);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ThreadsException("Прервано", publishStep);
        }
    }

    // ---------------------------------------------------------------- токен

    private void refreshTokenIfNeeded(String a) {
        long now = System.currentTimeMillis();
        long lastOk = parseLong(getSetting(k(a, "token.refreshed")));
        long lastTry = parseLong(getSetting(k(a, "token.attempt")));
        long okAgeDays = (now - lastOk) / 86_400_000L;
        long tryAgeHours = (now - lastTry) / 3_600_000L;
        boolean due = lastOk == 0 ? tryAgeHours >= 24 : okAgeDays >= 25 && tryAgeHours >= 24;
        if (!due) return;
        putSetting(k(a, "token.attempt"), String.valueOf(now));
        try {
            HttpRequest req = HttpRequest.newBuilder().timeout(Duration.ofSeconds(30))
                    .uri(URI.create("https://graph.threads.net/refresh_access_token?grant_type=th_refresh_token&access_token="
                            + URLEncoder.encode(token(a), StandardCharsets.UTF_8)))
                    .GET().build();
            HttpResponse<String> r = http.send(req, HttpResponse.BodyHandlers.ofString());
            JsonNode body = objectMapper.readTree(r.body() == null || r.body().isBlank() ? "{}" : r.body());
            String fresh = body.path("access_token").asText("");
            if (r.statusCode() / 100 == 2 && !fresh.isBlank()) {
                putSetting(k(a, "token"), fresh);
                putSetting(k(a, "token.refreshed"), String.valueOf(now));
                putSetting(k(a, "token.fails"), "0");
                log.info("[Threads:{}] token refreshed", a);
                return;
            }
            onRefreshFailed(a, body.path("error").path("message").asText("HTTP " + r.statusCode()), lastOk == 0);
        } catch (Exception e) {
            onRefreshFailed(a, e.getClass().getSimpleName() + " " + e.getMessage(), lastOk == 0);
        }
    }

    private void onRefreshFailed(String a, String reason, boolean firstTime) {
        int fails = (int) parseLong(getSetting(k(a, "token.fails"))) + 1;
        putSetting(k(a, "token.fails"), String.valueOf(fails));
        log.warn("[Threads:{}] token refresh failed ({}): {}", a, fails, reason);
        // первый раз Meta может отказать, если токен моложе суток: не тревожим сразу
        if (fails >= 3 || (!firstTime && fails >= 2)) {
            alert("⚠️ <b>Threads (" + esc(title(a)) + "): не удаётся продлить токен</b> (" + fails + " раза подряд)\n\n" + esc(truncate(reason))
                    + "\n\nТокен живёт 60 дней. Если он истечёт, публикации остановятся. Нужен новый токен в окружении бота ("
                    + (OWNER.equals(acc(a)) ? "THREADS_OWNER_ACCESS_TOKEN" : "THREADS_ACCESS_TOKEN") + ").");
        }
    }

    // ---------------------------------------------------------------- статус для админки и /threads

    public String statusText(String a) {
        StringBuilder sb = new StringBuilder("🧵 <b>Threads: ").append(esc(title(a))).append("</b>\n\n");
        sb.append("Режим: ").append(isEnabled(a) ? "✅ включена" : "⏸ выключена").append('\n');
        sb.append("Доступ: ").append(isConfigured(a) ? "токен и ID заданы" : "⚠️ нет " + envHint(a)).append('\n');
        long refreshed = parseLong(getSetting(k(a, "token.refreshed")));
        long ok = (System.currentTimeMillis() - refreshed) / 86_400_000L;
        sb.append("Токен продлён: ").append(refreshed == 0 ? "ещё не продлевался ботом" : ok + " дн. назад").append("\n\n");
        List<ThreadsPostLog> all = logs(a);
        long pub = all.stream().filter(l -> ThreadsPostLog.PUBLISHED.equals(l.getStatus())).count();
        long fail = all.stream().filter(l -> ThreadsPostLog.FAILED.equals(l.getStatus())).count();
        long skip = all.stream().filter(l -> ThreadsPostLog.SKIPPED.equals(l.getStatus())).count();
        sb.append("Опубликовано: ").append(pub).append(", ошибок: ").append(fail).append(", пропущено: ").append(skip).append('\n');
        java.util.Set<String> done = new java.util.HashSet<>();
        all.forEach(l -> done.add(l.getPostKey()));
        long left = plans(a).stream().filter(p -> !done.contains(p.key())).count();
        sb.append("В плане осталось: ").append(left);
        return sb.toString();
    }

    /** Ближайшие N постов плана (ещё не попавших в журнал): время UTC+7, рубрика, начало текста. */
    public String upcomingText(String a, int n) {
        java.util.Set<String> done = new java.util.HashSet<>();
        logs(a).forEach(l -> done.add(l.getPostKey()));
        StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (Plan p : plans(a)) {
            if (done.contains(p.key())) continue;
            if (shown++ >= n) break;
            sb.append("• ").append(p.at().plusHours(7).format(java.time.format.DateTimeFormatter.ofPattern("dd.MM HH:mm")))
                    .append(" (").append(esc(p.rubric())).append(p.reply() != null ? ", со ссылкой" : "").append(")\n")
                    .append(esc(shorten(p.text(), 90))).append("\n\n");
        }
        return sb.length() == 0 ? "План закончился." : sb.toString().trim();
    }

    /** Посты плана для админ-списка: published=true - уже опубликованные (свежие сверху), false - ещё не вышедшие (ближайшие сверху). */
    public List<Plan> listPlans(String a, boolean published) {
        Map<String, ThreadsPostLog> byKey = new HashMap<>();
        logs(a).forEach(l -> byKey.put(l.getPostKey(), l));
        List<Plan> res = new ArrayList<>();
        for (Plan p : plans(a)) {
            ThreadsPostLog l = byKey.get(p.key());
            boolean isPub = l != null && ThreadsPostLog.PUBLISHED.equals(l.getStatus());
            if (published ? isPub : l == null) res.add(p);
        }
        if (published) java.util.Collections.reverse(res);
        return res;
    }

    /** Карточка поста для админа (HTML): время, статус, рубрика, полный текст и ответ-ссылка. null, если ключа нет в плане. */
    public String postCard(String a, String key) {
        Plan p = plans(a).stream().filter(x -> x.key().equals(key)).findFirst().orElse(null);
        if (p == null) return null;
        ThreadsPostLog l = logRepository.findByPostKey(key).orElse(null);
        java.time.format.DateTimeFormatter f = java.time.format.DateTimeFormatter.ofPattern("dd.MM HH:mm");
        String status;
        if (l == null) status = "🗓 в плане";
        else if (ThreadsPostLog.PUBLISHED.equals(l.getStatus())) status = "✅ опубликован"
                + (l.getPublishedAt() != null ? " " + l.getPublishedAt().plusHours(7).format(f) + " (UTC+7)" : "");
        else if (ThreadsPostLog.FAILED.equals(l.getStatus())) status = "❌ ошибка: " + esc(truncate(l.getError()));
        else if (ThreadsPostLog.SKIPPED.equals(l.getStatus())) status = "🚫 пропущен" + (l.getError() != null ? ": " + esc(truncate(l.getError())) : "");
        else status = "⏳ публикуется";
        StringBuilder sb = new StringBuilder("🧵 <b>").append(esc(title(a))).append(", пост ").append(esc(p.key())).append("</b>\n\n");
        sb.append("По плану: ").append(p.at().plusHours(7).format(f)).append(" (UTC+7)\n");
        sb.append("Статус: ").append(status).append('\n');
        sb.append("Рубрика: ").append(esc(p.rubric())).append('\n');
        if (p.tag() != null) sb.append("Тег: ").append(esc(p.tag())).append('\n');
        sb.append('\n');
        sb.append("<blockquote>").append(esc(p.text())).append("</blockquote>");
        if (p.reply() != null) sb.append("\n\n<b>Ответ под постом:</b>\n<blockquote>").append(esc(p.reply())).append("</blockquote>");
        if (p.image() != null) sb.append("\n\nКартинка: ").append(esc(p.image()));
        return sb.toString();
    }

    /** Снимает ближайший пост с плана (запись SKIPPED). Возвращает его ключ или null, если постов не осталось. */
    public String skipNext(String a) {
        java.util.Set<String> done = new java.util.HashSet<>();
        logs(a).forEach(l -> done.add(l.getPostKey()));
        for (Plan p : plans(a)) {
            if (done.contains(p.key())) continue;
            ThreadsPostLog l = new ThreadsPostLog();
            l.setPostKey(p.key());
            l.setStatus(ThreadsPostLog.SKIPPED);
            l.setError("Снят админом");
            logRepository.save(l);
            return p.key();
        }
        return null;
    }

    // ---------------------------------------------------------------- утилиты

    private void alert(String html) {
        try {
            eventPublisher.publishEvent(new ThreadsAlertEvent(this, html));
        } catch (Exception e) {
            log.warn("[Threads] alert failed: {}", e.getMessage());
        }
    }

    private static long parseLong(String s) {
        try {
            return s == null ? 0 : Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String esc(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static String shorten(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }

    private static String truncate(String s) {
        if (s == null) return "";
        return s.length() <= 400 ? s : s.substring(0, 400);
    }
}
