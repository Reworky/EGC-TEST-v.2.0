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
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.model.FlyerTaskReward;
import ru.gamebot.platform.domain.model.FlyerVisit;
import ru.gamebot.platform.domain.repository.AppUserRepository;
import ru.gamebot.platform.domain.repository.FlyerTaskRewardRepository;
import ru.gamebot.platform.domain.repository.FlyerVisitRepository;

/**
 * «Задания партнёров» через Flyer FlyWebTasks (решение владельца 05.12.2026): без токена нашего бота. Игрок выполняет задания в мини-аппе
 * Flyer по умной ссылке, мы забираем выполненные по API (POST /get_completed_tasks) и за каждое задание со статусом complete начисляем
 * {@link #REWARD_EXC} EXC - один раз на signature. Ключ бота Flyer - переменная окружения APP_FLYER_KEY; пока она пустая, раздел скрыт.
 * Сетевой запрос (fetchCompleted) идёт вне транзакции, начисление (creditNew) - отдельной транзакцией: вызывать оба метода снаружи бина.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class FlyerService {

    /** Доля от цены задания (то, что платит нам Flyer), которую получает игрок на рублёвый баланс (владелец: 30% 06.12.2026, затем 50%). */
    public static final int PLAYER_SHARE_PERCENT = 50;
    private static final String API = "https://api.flyerhubs.com/get_completed_tasks";
    private static final String CHECK_API = "https://api.flyerhubs.com/check_task";
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    private final FlyerTaskRewardRepository rewardRepository;
    private final FlyerVisitRepository visitRepository;
    private final ru.gamebot.platform.domain.repository.FlyerPendingTaskRepository pendingRepository;
    private final AppUserRepository appUserRepository;
    private final ru.gamebot.platform.domain.repository.AppSettingRepository appSettingRepository;
    private final UserService userService;
    private final ExcTransactionService excTx;
    private final SponsorBalanceService sponsorBalanceService;
    private final WithdrawBudgetService withdrawBudgetService;
    private final ObjectMapper objectMapper;

    @Value("${app.flyer-key:}")
    private String key;

    @Value("${app.flyer-tasks-url:tg://resolve?domain=FlyWebTasksBot&appname=app&startapp=fgPB5aw}")
    private String tasksUrl;

    public boolean enabled() {
        return key != null && !key.isBlank();
    }

    /** 29.12.2026 (владелец): раздел скрыт от игроков - задания не увеличивали лимит как надо. Начисления за уже
     *  выполненные задания (вебхук, фоновые проверки) идут по enabled(). Вернуть раздел: APP_FLYER_VISIBLE=true. */
    @Value("${app.flyer-visible:false}")
    private boolean visible;

    public boolean visibleToPlayers() {
        return visible && enabled();
    }

    public String tasksUrl() {
        return tasksUrl;
    }

    /** Та же умная ссылка в форме t.me: её открывает мини-апп EGC через openTelegramLink (tg:// мини-апп открыть не может). */
    @Value("${app.flyer-tasks-web-url:https://t.me/FlyWebTasksBot/app?startapp=fgPB5aw}")
    private String tasksWebUrl;

    public String tasksWebUrl() {
        return tasksWebUrl;
    }

    public static final int REMIND_EVERY_DAYS = 3;
    public static final int REMIND_WINDOW_DAYS = 14;

    /** Кому пора напомнить про задания: открывали за последние 14 дней и после последнего открытия/напоминания прошло 3 дня.
     *  Сразу после открытия напоминание не приходит (отсчёт идёт от открытия), поэтому бэклога при запуске нет. */
    public List<Long> remindCandidates() {
        LocalDateTime now = LocalDateTime.now();
        List<Long> out = new ArrayList<>();
        for (FlyerVisit v : visitRepository.findByOpenedAtGreaterThanEqual(now.minusDays(REMIND_WINDOW_DAYS))) {
            LocalDateTime last = v.getLastRemindedAt() != null && v.getLastRemindedAt().isAfter(v.getOpenedAt()) ? v.getLastRemindedAt() : v.getOpenedAt();
            if (!last.plusDays(REMIND_EVERY_DAYS).isAfter(now)) out.add(v.getTelegramId());
        }
        return out;
    }

    @Transactional
    public void markReminded(Long telegramId) {
        visitRepository.findById(telegramId).ifPresent(v -> {
            v.setLastRemindedAt(LocalDateTime.now());
            visitRepository.save(v);
        });
    }

    /** Выполненное задание из ответа Flyer. */
    public record CompletedTask(String signature, String task, double price, String status) {}

    @Transactional
    public void recordOpen(Long telegramId) {
        FlyerVisit v = visitRepository.findById(telegramId).orElseGet(FlyerVisit::new);
        v.setTelegramId(telegramId);
        v.setOpenedAt(LocalDateTime.now());
        visitRepository.save(v);
    }

    /** Кого проверять в фоне: открывали задания за окно напоминаний плюс 3 суток. Кнопка-ссылка из напоминания открытие не отмечает,
     *  а само напоминание приходит не раньше чем через 3 дня - при окне в 3 суток такие игроки не получали ни денег, ни сообщения (08.12.2026). */
    public List<Long> recentVisitors() {
        return visitRepository.findTop200ByOpenedAtGreaterThanEqualOrderByOpenedAtDesc(LocalDateTime.now().minusDays(REMIND_WINDOW_DAYS + 3))
                .stream().map(FlyerVisit::getTelegramId).toList();
    }

    /** Открывшие задания за последние 40 минут: Flyer отдаёт выполненное только пока действует закрепление (около часа) и стирает при повторном заходе игрока, поэтому их опрашиваем каждую минуту. */
    public List<Long> hotVisitors() {
        return visitRepository.findTop200ByOpenedAtGreaterThanEqualOrderByOpenedAtDesc(LocalDateTime.now().minusMinutes(40))
                .stream().map(FlyerVisit::getTelegramId).toList();
    }

    public static final String SCAN_CURSOR_KEY = "flyer.scan.cursor";
    /** Если в app_settings есть эта запись - сплошная проверка отключена (аварийный выключатель). */
    public static final String SCAN_OFF_KEY = "flyer.scan.off";

    /** Сплошная проверка (10.12.2026): задания можно открыть не только нашей кнопкой (Избранное, ссылка у Flyer), такие игроки не попадают в список открывавших,
     *  и Flyer платит нам, а мы им нет. Поэтому по кругу, порциями по 100, опрашиваем всех не заблокированных игроков: отметка места хранится в app_settings.
     *  Пустой список - круг закончен (отметка сброшена, следующая порция начнёт сначала) или проверка выключена. */
    @Transactional
    public List<Long> nextScanBatch() {
        if (!enabled() || appSettingRepository.findById(SCAN_OFF_KEY).isPresent()) return List.of();
        long cursor = appSettingRepository.findById(SCAN_CURSOR_KEY).map(s -> {
            try {
                return Long.parseLong(s.getValue().trim());
            } catch (Exception e) {
                return 0L;
            }
        }).orElse(0L);
        List<AppUser> page = appUserRepository.findTop100ByIdGreaterThanAndBlockedFalseOrderByIdAsc(cursor);
        ru.gamebot.platform.domain.model.AppSetting mark = appSettingRepository.findById(SCAN_CURSOR_KEY).orElseGet(ru.gamebot.platform.domain.model.AppSetting::new);
        mark.setKey(SCAN_CURSOR_KEY);
        mark.setValue(page.isEmpty() ? "0" : String.valueOf(page.get(page.size() - 1).getId()));
        appSettingRepository.save(mark);
        return page.stream().map(AppUser::getTelegramId).toList();
    }

    /** Выполненные задания игрока у Flyer. Пустой список при ошибке сети/API (ошибка в логе). */
    public List<CompletedTask> fetchCompleted(Long telegramId) {
        List<CompletedTask> out = new ArrayList<>();
        if (!enabled() || telegramId == null) return out;
        try {
            String body = objectMapper.writeValueAsString(Map.of("key", key, "user_id", telegramId));
            HttpRequest req = HttpRequest.newBuilder(URI.create(API))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
            JsonNode root = objectMapper.readTree(resp.body());
            JsonNode error = root.path("error");
            if (!error.isMissingNode() && !error.isNull() && !error.asText().isBlank()) {
                // «У игрока нет заданий» - обычный ответ для большинства игроков (сотни строк за проход): не засоряем лог предупреждениями
                if (error.asText().toLowerCase().contains("does not have any tasks")) {
                    log.debug("[Flyer] no tasks for {}", telegramId);
                } else {
                    log.warn("[Flyer] get_completed_tasks error for {}: {}", telegramId, error.asText());
                }
                return out;
            }
            for (JsonNode t : root.path("result").path("completed_tasks")) {
                String sig = t.path("signature").asText(null);
                if (sig == null || sig.isBlank()) continue;
                CompletedTask ct = new CompletedTask(sig, t.path("task").asText(null), t.path("price").asDouble(0), t.path("status").asText(""));
                out.add(ct);
                logUnusualOnce(telegramId, ct);
                if ("waiting".equalsIgnoreCase(ct.status())) rememberWaiting(telegramId, ct);
            }
        } catch (Exception e) {
            log.warn("[Flyer] get_completed_tasks failed for {}: {}", telegramId, e.getMessage());
        }
        return out;
    }

    private final java.util.Set<String> loggedStatuses = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** 22.12.2026: задания, за которые игрок не получит рубли сейчас (не complete или нулевая цена), пишем в лог один раз на подпись и статус:
     *  по логу видно, какие типы заданий Flyer (посты, просмотры, буст) он отдаёт и почему награда не пришла. */
    private void logUnusualOnce(Long telegramId, CompletedTask ct) {
        try {
            boolean complete = "complete".equalsIgnoreCase(ct.status());
            if (complete && ct.price() > 0) return;
            if (loggedStatuses.size() > 5000) loggedStatuses.clear();
            if (loggedStatuses.add(ct.signature() + "|" + ct.status())) {
                log.info("[Flyer] task not paid now: user={} status={} price={} task='{}' sig={}", telegramId, ct.status(), ct.price(), ct.task(), ct.signature());
            }
        } catch (Exception ignored) {
            // логирование не должно ломать проверку
        }
    }

    /** Ожидающее задание (подписка на канал платится через сутки) - запоминаем, чтобы довести до оплаты по check_task. Сбой записи не должен мешать проверке. */
    private void rememberWaiting(Long telegramId, CompletedTask t) {
        try {
            if (pendingRepository.existsBySignature(t.signature()) || rewardRepository.existsBySignature(t.signature())) return;
            ru.gamebot.platform.domain.model.FlyerPendingTask p = new ru.gamebot.platform.domain.model.FlyerPendingTask();
            p.setSignature(t.signature());
            p.setTelegramId(telegramId);
            p.setTask(t.task() == null ? null : t.task().length() > 64 ? t.task().substring(0, 64) : t.task());
            p.setPriceRub(t.price());
            pendingRepository.save(p);
            log.info("[Flyer] waiting task remembered for {}: {} {} rub", telegramId, t.task(), t.price());
        } catch (Exception e) {
            log.debug("[Flyer] remember waiting failed for {}: {}", telegramId, e.getMessage());
        }
    }

    private volatile boolean checkTaskForbidden = false;

    /** Статус одного задания по signature (check_task): complete / waiting / abort / incomplete / unavailable; null - ошибка запроса. */
    public String checkTaskStatus(String signature) {
        if (checkTaskForbidden) return null;
        try {
            String body = objectMapper.writeValueAsString(Map.of("key", key, "signature", signature));
            HttpRequest req = HttpRequest.newBuilder(URI.create(CHECK_API))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
            JsonNode root = objectMapper.readTree(resp.body());
            JsonNode err = root.path("error");
            if (!err.isMissingNode() && !err.isNull() && !err.asText().isBlank()) {
                if (err.asText().toLowerCase(java.util.Locale.ROOT).contains("prohibited method")) {
                    // 18.12.2026: для нашего типа ключа (webapp) Flyer запрещает check_task; больше не стучимся (оплаченные подписки приходят через get_completed_tasks)
                    checkTaskForbidden = true;
                    log.info("[Flyer] check_task is prohibited for this key type, pending checks via check_task disabled: {}", err.asText());
                    return null;
                }
                log.warn("[Flyer] check_task error for {}: {}", signature, err.asText());
                return null;
            }
            JsonNode r = root.path("result");
            return r.isNull() || r.isMissingNode() ? null : r.asText();
        } catch (Exception e) {
            log.warn("[Flyer] check_task failed for {}: {}", signature, e.getMessage());
            return null;
        }
    }

    /** Ожидавшее задание, которое Flyer теперь считает оплаченным: его надо начислить через creditNew (вызывать снаружи, чтобы сработала транзакция). */
    public record ReadyTask(Long telegramId, CompletedTask task) {}

    /** 18.12.2026: Flyer прислал вебхук new_status=complete по подписи. Если мы её запоминали (waiting) и ещё не начисляли - отдаём на начисление
     *  по записанной цене (get_completed_tasks мог её уже не показывать после повторного открытия заданий). null - нечего начислять. */
    public ReadyTask pendingReady(String signature) {
        if (signature == null || signature.isBlank()) return null;
        try {
            if (rewardRepository.existsBySignature(signature)) return null;
            return pendingRepository.findBySignature(signature)
                    .map(p -> new ReadyTask(p.getTelegramId(), new CompletedTask(p.getSignature(), p.getTask(), p.getPriceRub(), "complete")))
                    .orElse(null);
        } catch (Exception e) {
            log.warn("[Flyer] pendingReady failed for {}: {}", signature, e.getMessage());
            return null;
        }
    }

    /** Убрать задание из ожидающих (после начисления). */
    public void dropPending(String signature) {
        try {
            pendingRepository.findAll().stream().filter(p -> signature.equals(p.getSignature())).findFirst().ifPresent(pendingRepository::delete);
        } catch (Exception e) {
            log.warn("[Flyer] drop pending failed for {}: {}", signature, e.getMessage());
        }
    }

    /** Довод ожидающих заданий (17.12.2026): по каждому signature спрашиваем check_task. complete - отдаём на начисление (creditNew, один раз на signature, как обычно);
     *  waiting/abort - оставляем (abort: игрок мог подписаться снова); incomplete/unavailable/нет ответа Flyer по заданию - убираем;
     *  старше 4 суток - убираем. Сеть вне транзакции, начисление - creditNew. */
    public List<ReadyTask> resolvePending() {
        List<ReadyTask> done = new ArrayList<>();
        if (!enabled() || checkTaskForbidden) return done;
        LocalDateTime now = LocalDateTime.now();
        try {
            pendingRepository.deleteAll(pendingRepository.findByFirstSeenAtLessThan(now.minusDays(4)));
        } catch (Exception e) {
            log.warn("[Flyer] pending cleanup failed: {}", e.getMessage());
        }
        for (ru.gamebot.platform.domain.model.FlyerPendingTask p : pendingRepository.findTop200ByFirstSeenAtGreaterThanEqualOrderByFirstSeenAtAsc(now.minusDays(4))) {
            try {
                if (rewardRepository.existsBySignature(p.getSignature())) {
                    pendingRepository.delete(p);
                    continue;
                }
                String st = checkTaskStatus(p.getSignature());
                if (st == null) continue;
                if ("complete".equalsIgnoreCase(st)) {
                    log.info("[Flyer] pending task {} for {} is complete", p.getSignature(), p.getTelegramId());
                    done.add(new ReadyTask(p.getTelegramId(), new CompletedTask(p.getSignature(), p.getTask(), p.getPriceRub(), "complete")));
                } else if ("incomplete".equalsIgnoreCase(st) || "unavailable".equalsIgnoreCase(st)) {
                    log.info("[Flyer] pending task {} for {} dropped, status {}", p.getSignature(), p.getTelegramId(), st);
                    pendingRepository.delete(p);
                } else {
                    p.setLastCheckedAt(now);
                    pendingRepository.save(p);
                }
                Thread.sleep(100);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            } catch (Exception e) {
                log.warn("[Flyer] pending check failed for {}: {}", p.getSignature(), e.getMessage());
            }
        }
        return done;
    }

    /** Ответ Flyer как есть (для /flyercheck по одному игроку): ошибки и статусы заданий видны без логов сервера. Ключа в ответе нет. */
    public String rawCompleted(Long telegramId) {
        try {
            String body = objectMapper.writeValueAsString(Map.of("key", key, "user_id", telegramId));
            HttpRequest req = HttpRequest.newBuilder(URI.create(API))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
            return "HTTP " + resp.statusCode() + " " + resp.body().replace(key, "***");
        } catch (Exception e) {
            return "Запрос не прошёл: " + e.getClass().getSimpleName() + " " + e.getMessage();
        }
    }

    /** Когда игрок последний раз открывал задания (null - не открывал). */
    public LocalDateTime lastOpenedAt(Long telegramId) {
        return visitRepository.findById(telegramId).map(FlyerVisit::getOpenedAt).orElse(null);
    }

    /** Сколько заданий оплачено и на какую сумму (единицы рублёвого баланса, 100 = 1 ₽). */
    public record Credit(int count, long units, List<String> signatures) {
        public Credit(int count, long units) {
            this(count, units, List.of());
        }
    }

    /** Все, кто хоть раз открывал задания (для ручной сверки начислений командой /flyercheck). */
    public List<Long> allVisitors() {
        return visitRepository.findAll().stream().map(FlyerVisit::getTelegramId).toList();
    }

    /** Все начисления за задания. */
    public List<FlyerTaskReward> allRewards() {
        return rewardRepository.findAll();
    }

    /** Начисления без отметки об отправленном сообщении. */
    public List<FlyerTaskReward> unnotifiedRewards() {
        return rewardRepository.findByNotifiedAtIsNull();
    }

    @Transactional
    public void markNotified(List<String> signatures) {
        if (signatures == null || signatures.isEmpty()) return;
        LocalDateTime now = LocalDateTime.now();
        for (FlyerTaskReward r : rewardRepository.findBySignatureIn(signatures)) {
            r.setNotifiedAt(now);
            rewardRepository.save(r);
        }
    }

    /** Начисляет игроку 50% от цены каждого нового задания со статусом complete: при замке вывода - в лимит вывода, без него - на рублёвый баланс. Рублёвый баланс выключен - ничего не начисляем
     *  (задания не помечаются оплаченными и будут оплачены позже). */
    @Transactional
    public Credit creditNew(Long telegramId, List<CompletedTask> tasks) {
        if (tasks == null || tasks.isEmpty() || !sponsorBalanceService.enabled()) return new Credit(0, 0);
        AppUser user = appUserRepository.findByTelegramId(telegramId).orElse(null);
        if (user == null || user.isBlocked()) return new Credit(0, 0);
        int credited = 0;
        long totalUnits = 0;
        List<String> signatures = new ArrayList<>();
        for (CompletedTask t : tasks) {
            if (!"complete".equalsIgnoreCase(t.status()) || rewardRepository.existsBySignature(t.signature())) continue;
            long units = Math.round(t.price() * PLAYER_SHARE_PERCENT);
            FlyerTaskReward r = new FlyerTaskReward();
            r.setSignature(t.signature());
            r.setTelegramId(telegramId);
            r.setTask(t.task() == null ? null : t.task().length() > 64 ? t.task().substring(0, 64) : t.task());
            r.setPriceRub(t.price());
            r.setRewardUnits(units);
            r.setCreatedAt(LocalDateTime.now());
            rewardRepository.save(r);
            if (units > 0 && withdrawBudgetService.sponsorLimitShown()) {
                // 27.12.2026 (владелец): задания увеличивают только лимит вывода, рубли на баланс не идут (как остальные партнёрские квесты).
                // Без try/catch: не выдался лимит - откатываем всё начисление, задание оплатится при следующей проверке.
                withdrawBudgetService.grantForSponsorQuest(user.getId(), null, units);
            } else if (units > 0) {
                excTx.creditSponsor(user, units, ExcTransactionService.FLYER_TASK, "Задание партнёра" + (t.task() == null ? "" : ": " + t.task()));
                try {
                    withdrawBudgetService.grantForSponsorQuest(user.getId(), null, units); // рубли за задание партнёра - и в лимит вывода (22.12.2026)
                } catch (Exception e) {
                    log.warn("Flyer task withdraw budget grant failed for {}", telegramId, e);
                }
            }
            credited++;
            totalUnits += units;
            signatures.add(t.signature());
        }
        return new Credit(credited, totalUnits, signatures);
    }
}
