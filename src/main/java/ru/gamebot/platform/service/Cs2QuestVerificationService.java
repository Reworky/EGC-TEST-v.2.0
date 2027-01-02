package ru.gamebot.platform.service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.gamebot.platform.domain.enums.Cs2VerifyType;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.model.Quest;
import ru.gamebot.platform.domain.model.QuestSubmission;
import ru.gamebot.platform.domain.repository.AppUserRepository;
import ru.gamebot.platform.domain.repository.QuestSubmissionRepository;
import ru.gamebot.platform.event.Cs2QuestAutoVerifiedEvent;

/**
 * Автоматическая верификация квестов CS2 через официальный Steam Web API вместо ручного скриншота.
 * Два механизма в одном сервисе (см. LAST_MATCH_TYPES): кумулятивные типы — дельта career-счётчика
 * с момента взятия квеста (как ClashRoyaleQuestVerificationService); LAST_MATCH_* типы — условие
 * последнего сыгранного матча (own last_match_* поля Steam API), ближе к Dota2-паттерну "один
 * подходящий матч", но без полной истории — виден только самый свежий матч на момент опроса.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class Cs2QuestVerificationService {

    private static final long BATCH_DELAY_MS = 180;

    private final Cs2ApiService cs2ApiService;
    private final QuestSubmissionRepository questSubmissionRepository;
    private final AppUserRepository appUserRepository;
    private final QuestService questService;
    private final ApplicationEventPublisher eventPublisher;
    private final QuestProgressNotifier questProgressNotifier;
    private final SteamPollPacer pacer;

    public record AccountLookupResult(boolean success, String error, Long steamId64, long matchesPlayed) {}

    /** Принимает SteamID64 или ссылку на профиль Steam: steamcommunity.com/profiles/<id> и steamcommunity.com/id/<имя>. */
    public AccountLookupResult lookupAccount(String rawInput) {
        if (!cs2ApiService.isEnabled()) {
            return new AccountLookupResult(false, "Привязка аккаунта временно недоступна. Попробуйте позже.", null, 0);
        }
        try {
            Long steamId64 = parseSteamId64(rawInput);
            java.util.regex.Matcher vanity = VANITY_LINK.matcher(rawInput);
            if (steamId64 == null && vanity.find()) {
                steamId64 = cs2ApiService.resolveVanity(vanity.group(1)).orElse(null);
            }
            if (steamId64 == null) {
                // Текст уходит в сообщение с parseMode=HTML: без угловых скобок
                return new AccountLookupResult(false,
                        "Не нашёл такой профиль Steam. Пришли ссылку на него целиком: "
                                + "steamcommunity.com/id/… или steamcommunity.com/profiles/….", null, 0);
            }
            Optional<Cs2ApiService.PlayerStats> stats = cs2ApiService.fetchStats(steamId64);
            if (stats.isEmpty()) {
                return new AccountLookupResult(false,
                        "Не удалось получить статистику CS2. Убедитесь, что в настройках приватности Steam "
                                + "включено «Игровая статистика: Все» (Public) и что сыграна хотя бы одна игра.",
                        null, 0);
            }
            return new AccountLookupResult(true, null, steamId64, stats.get().matchesPlayed());
        } catch (Cs2ApiService.Cs2ApiTransientException e) {
            log.warn("CS2 account lookup transient failure for input={}", rawInput, e);
            return new AccountLookupResult(false, "Сервис Steam временно недоступен. Попробуйте ещё раз чуть позже.", null, 0);
        }
    }

    private static final java.util.regex.Pattern VANITY_LINK =
            java.util.regex.Pattern.compile("steamcommunity\\.com/id/([A-Za-z0-9_-]{2,64})", java.util.regex.Pattern.CASE_INSENSITIVE);

    private Long parseSteamId64(String rawInput) {
        String trimmed = rawInput.trim().split("[?#]")[0];
        if (trimmed.contains("/")) {
            String[] parts = trimmed.split("/");
            trimmed = parts[parts.length - 1].isBlank() ? parts[parts.length - 2] : parts[parts.length - 1];
        }
        try {
            long value = Long.parseLong(trimmed);
            return Cs2ApiService.looksLikeSteamId64(value) ? value : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @Transactional
    public void linkAccount(AppUser user, long steamId64) {
        Long previous = user.getCs2SteamId64();
        user.setCs2SteamId64(steamId64);
        user.setCs2LinkedAt(LocalDateTime.now());
        appUserRepository.save(user);
        // Другой Steam-аккаунт (19.11.2026, жалоба игрока 1459489472: база 124 матча от старого аккаунта, у нового ~1 - матч «25 убийств» не засчитывался, а при более сильном новом аккаунте
        // накопительные квесты засчитались бы сразу): базу открытых заявок CS2 сбрасываем - следующий опрос снимет её заново уже по новому аккаунту.
        if (previous != null && !previous.equals(steamId64) && user.getId() != null) {
            for (QuestSubmission s : questSubmissionRepository.findInProgressCs2AutoVerify()) {
                if (s.getUser() != null && user.getId().equals(s.getUser().getId())) {
                    s.setCs2BaselineValue(null);
                    s.setCs2ProgressCount(0);
                    questSubmissionRepository.save(s);
                }
            }
        }
    }

    /** Точка входа шедулера. Не @Transactional — последовательные сетевые вызовы, как у остальных Steam/Clash-сервисов. */
    public void checkInProgressSubmissions() {
        List<QuestSubmission> pending = questSubmissionRepository.findInProgressCs2AutoVerify();
        java.util.Map<String, List<QuestSubmission>> byPlayer = new java.util.LinkedHashMap<>();
        java.util.Set<String> urgent = new java.util.HashSet<>();
        for (QuestSubmission submission : pending) {
            String key = "cs2:" + submission.getUser().getCs2SteamId64();
            byPlayer.computeIfAbsent(key, k -> new java.util.ArrayList<>()).add(submission);
            if (submission.getCs2BaselineValue() == null) urgent.add(key);
        }
        for (String key : pacer.due("cs2", byPlayer.keySet(), urgent)) {
            List<QuestSubmission> submissions = byPlayer.get(key);
            Long signature = null;
            try {
                // Один запрос на игрока, сколько бы квестов у него ни было
                Optional<Cs2ApiService.PlayerStats> stats = cs2ApiService.fetchStats(submissions.get(0).getUser().getCs2SteamId64());
                if (stats.isEmpty()) {
                    log.debug("[Cs2AutoVerify] {} - no data (private stats), skipping", key);
                } else {
                    signature = (long) stats.get().all().hashCode();
                    for (QuestSubmission submission : submissions) {
                        try {
                            checkOne(submission, stats.get());
                        } catch (Exception e) {
                            log.warn("CS2 auto-verify check failed for submission {}", submission.getId(), e);
                        }
                    }
                }
            } catch (Exception e) {
                log.warn("CS2 auto-verify stats request failed for {}", key, e);
            }
            pacer.polled(key, signature);
            sleepBetweenCalls();
        }
    }

    private static final java.util.Set<Cs2VerifyType> LAST_MATCH_TYPES = java.util.EnumSet.of(
            Cs2VerifyType.LAST_MATCH_KILLS, Cs2VerifyType.LAST_MATCH_DEATHS_MAX,
            Cs2VerifyType.LAST_MATCH_MVPS, Cs2VerifyType.LAST_MATCH_SCORE, Cs2VerifyType.LAST_MATCH_KD_RATIO,
            Cs2VerifyType.LAST_MATCH_DAMAGE);

    private void checkOne(QuestSubmission submission, Cs2ApiService.PlayerStats stats) {
        Quest quest = submission.getQuest();
        if (LAST_MATCH_TYPES.contains(quest.getCs2VerifyType())) {
            checkLastMatch(submission, quest, stats);
        } else {
            checkCumulative(submission, quest, stats);
        }
    }

    private void checkCumulative(QuestSubmission submission, Quest quest, Cs2ApiService.PlayerStats stats) {
        long current = switch (quest.getCs2VerifyType()) {
            case WINS -> stats.matchesWon();
            case MVPS -> stats.mvps();
            case HEADSHOTS -> stats.headshots();
            case BOMBS_PLANTED -> stats.bombsPlanted();
            case BOMBS_DEFUSED -> stats.bombsDefused();
            case MATCHES_PLAYED -> stats.matchesPlayed();
            case STAT_DELTA -> sumStats(stats, quest.getCs2StatKeys());
            default -> stats.kills(); // KILLS
        };

        if (submission.getCs2BaselineValue() == null) {
            submission.setCs2BaselineValue(current);
            questSubmissionRepository.save(submission);
            return; // первый опрос только фиксирует базу, ничего не засчитывает
        }
        long delta = current - submission.getCs2BaselineValue();
        submission.setCs2ProgressCount((int) Math.max(0, Math.min(Integer.MAX_VALUE, delta)));
        questProgressNotifier.onProgress(submission, quest, submission.getCs2ProgressCount(), quest.getCs2TargetCount());
        questSubmissionRepository.save(submission);
        if (delta >= quest.getCs2TargetCount()) {
            completeSubmission(submission);
        }
    }

    /** cs2BaselineValue переиспользован под другой смысл для LAST_MATCH_* типов: не "стартовое значение
     *  счётчика", а "total_matches_played на момент последней проверки" — курсор, чтобы понять, появился
     *  ли НОВЫЙ матч с прошлого опроса (last_match_* иначе показывал бы один и тот же матч раз за разом).
     *  Если между опросами (раз в 20-90 секунд) сыграно НЕСКОЛЬКО матчей — виден только последний, промежуточные
     *  подходящие матчи можно пропустить; это принятое ограничение открытого API (нет истории матчей). */
    private void checkLastMatch(QuestSubmission submission, Quest quest, Cs2ApiService.PlayerStats stats) {
        // Новый матч определяем по «отпечатку» только last_match_*. Общие счётчики матчей и раундов в отпечаток не входят
        // (30.11.2026): если менялись только они, а last_match_* оставались старыми, засчитывался матч, сыгранный до взятия квеста.
        // Отпечаток хранится в cs2BaselineValue числом ниже -FINGERPRINT_OFFSET; всё, что выше, - старые форматы → тихо пересчитываем базу.
        long fingerprint = lastMatchFingerprint(stats);
        Long stored = submission.getCs2BaselineValue();
        if (stored == null || stored > -FINGERPRINT_OFFSET) {
            submission.setCs2BaselineValue(fingerprint);
            questSubmissionRepository.save(submission);
            log.info("[Cs2AutoVerify] submission={} quest='{}' type={} - baseline captured: matchesPlayed={} lastMatchKills={} lastMatchDeaths={} lastMatchScore={}",
                    submission.getId(), quest.getTitle(), quest.getCs2VerifyType(), stats.matchesPlayed(),
                    stats.lastMatchKills(), stats.lastMatchDeaths(), stats.lastMatchScore());
            return;
        }
        if (fingerprint == stored) {
            log.debug("[Cs2AutoVerify] submission={} quest='{}' - no new match yet: matchesPlayed={} lastMatchKills={}",
                    submission.getId(), quest.getTitle(), stats.matchesPlayed(), stats.lastMatchKills());
            return; // last_match_* не изменились с прошлой проверки
        }
        boolean qualifies = switch (quest.getCs2VerifyType()) {
            case LAST_MATCH_KILLS -> stats.lastMatchKills() >= quest.getCs2TargetCount();
            case LAST_MATCH_DEATHS_MAX -> stats.lastMatchDeaths() <= quest.getCs2TargetCount();
            case LAST_MATCH_MVPS -> stats.lastMatchMvps() >= quest.getCs2TargetCount();
            case LAST_MATCH_SCORE -> stats.lastMatchScore() >= quest.getCs2TargetCount();
            case LAST_MATCH_DAMAGE -> stats.lastMatchDamage() >= quest.getCs2TargetCount();
            // Цель хранится как отношение×100 (200 = K/D 2.0): kills/deaths >= target/100 ⇔ kills*100 >= target*deaths.
            case LAST_MATCH_KD_RATIO -> stats.lastMatchDeaths() == 0
                    ? stats.lastMatchKills() > 0
                    : stats.lastMatchKills() * 100 >= (long) quest.getCs2TargetCount() * stats.lastMatchDeaths();
            default -> false;
        };
        log.info("[Cs2AutoVerify] submission={} quest='{}' type={} target={} — new match detected: "
                        + "matchesPlayed {}→{}, lastMatchKills={} lastMatchDeaths={} lastMatchMvps={} lastMatchScore={} "
                        + "qualifies={}",
                submission.getId(), quest.getTitle(), quest.getCs2VerifyType(), quest.getCs2TargetCount(),
                stored, stats.matchesPlayed(), stats.lastMatchKills(), stats.lastMatchDeaths(),
                stats.lastMatchMvps(), stats.lastMatchScore(), qualifies);
        submission.setCs2BaselineValue(fingerprint);
        // Матч сыгран: напоминание «прогресса пока нет» по этой заявке уже не нужно
        if (submission.getNoPlayNudgeSentAt() == null) submission.setNoPlayNudgeSentAt(LocalDateTime.now());
        questSubmissionRepository.save(submission);
        if (qualifies) {
            completeSubmission(submission);
        }
    }

    private static final long FINGERPRINT_OFFSET = 1L << 40;

    /** Отпечаток последнего матча: все last_match_*; всегда ниже -FINGERPRINT_OFFSET (см. checkLastMatch). */
    private static long lastMatchFingerprint(Cs2ApiService.PlayerStats stats) {
        java.util.TreeMap<String, Long> parts = new java.util.TreeMap<>();
        for (java.util.Map.Entry<String, Long> e : stats.all().entrySet()) {
            if (e.getKey().startsWith("last_match_")) parts.put(e.getKey(), e.getValue());
        }
        long h = parts.toString().hashCode() & 0x7fffffffL;
        return -FINGERPRINT_OFFSET - h - 1;
    }

    /** Сумма career-счётчиков Steam по именам из Quest.cs2StatKeys (нулевые Steam не отдаёт - считаем 0). */
    private static long sumStats(Cs2ApiService.PlayerStats stats, String keys) {
        if (keys == null || keys.isBlank()) return 0;
        long sum = 0;
        for (String key : keys.split(",")) {
            sum += stats.all().getOrDefault(key.trim(), 0L);
        }
        return sum;
    }

    private void completeSubmission(QuestSubmission submission) {
        QuestSubmission approved;
        synchronized (AutoApproveLock.MONITOR) {
            approved = questService.approveSubmission(submission.getId());
        }
        eventPublisher.publishEvent(new Cs2QuestAutoVerifiedEvent(this, approved.getId()));
    }

    private void sleepBetweenCalls() {
        try { Thread.sleep(BATCH_DELAY_MS); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
    }
}
