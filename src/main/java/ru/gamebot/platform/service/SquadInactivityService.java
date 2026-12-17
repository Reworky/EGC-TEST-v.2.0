package ru.gamebot.platform.service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.model.Squad;
import ru.gamebot.platform.domain.repository.AppUserRepository;
import ru.gamebot.platform.domain.repository.QuestSubmissionRepository;
import ru.gamebot.platform.domain.repository.SquadRepository;
import ru.gamebot.platform.event.SquadInactivityEvent;

/** Автокик афк из отряда (решение владельца 17.12.2026): 30 дней без активности - исключение, за 3 дня до него игроку уходит предупреждение.
 *  Активность = самая поздняя из дат: вход через /start, любое действие по квестам, вступление в отряд. Капитана не исключаем.
 *  Накопленный бэклог (давно спящие) идёт той же схемой: сначала предупреждение (не больше WARN_PER_RUN за прогон), исключение - через 3 суток
 *  (не больше KICK_PER_RUN за прогон), поэтому первый запуск после деплоя никого не исключает в тот же день. */
@Slf4j
@Service
@RequiredArgsConstructor
public class SquadInactivityService {

    public static final int INACTIVE_DAYS = 30;
    public static final int WARN_BEFORE_DAYS = 3;
    private static final int WARN_PER_RUN = 60;
    private static final int KICK_PER_RUN = 40;

    private final AppUserRepository appUserRepository;
    private final SquadRepository squadRepository;
    private final QuestSubmissionRepository submissionRepository;
    private final ApplicationEventPublisher eventPublisher;

    @Scheduled(cron = "0 0 4 * * *")
    public void run() {
        try {
            process(LocalDateTime.now());
        } catch (Exception e) {
            log.error("Squad inactivity check failed", e);
        }
    }

    void process(LocalDateTime now) {
        List<AppUser> members = appUserRepository.findAllBySquadIdIsNotNull();
        if (members.isEmpty()) return;
        Map<Long, Squad> squads = squadRepository.findAllByStatus("ACTIVE").stream().collect(Collectors.toMap(Squad::getId, Function.identity()));
        Map<Long, LocalDateTime> lastQuestAt = new HashMap<>();
        for (Object[] row : submissionRepository.findLastActivityByUserIds(members.stream().map(AppUser::getId).toList())) {
            if (row[1] != null) lastQuestAt.put(((Number) row[0]).longValue(), (LocalDateTime) row[1]);
        }
        int warned = 0;
        int kicked = 0;
        Map<Long, List<String>> kickedBySquad = new HashMap<>();
        Set<Long> kickedIds = new HashSet<>();
        // 1) обычные участники
        for (AppUser user : members) {
            try {
                Squad squad = squads.get(user.getSquadId());
                if (squad == null || user.isBlocked() || user.getTelegramId().equals(squad.getCaptainTelegramId())) continue;
                LocalDateTime last = lastActivity(user, lastQuestAt.get(user.getId()));
                if (last == null) continue; // даты неизвестны - не трогаем
                boolean inactive = last.plusDays(INACTIVE_DAYS - WARN_BEFORE_DAYS).isBefore(now);
                if (!inactive) {
                    if (user.getSquadInactivityWarnedAt() != null) { // вернулся - предупреждение снимаем
                        user.setSquadInactivityWarnedAt(null);
                        appUserRepository.save(user);
                    }
                    continue;
                }
                LocalDateTime warnedAt = user.getSquadInactivityWarnedAt();
                if (warnedAt == null || warnedAt.isBefore(last)) {
                    if (warned >= WARN_PER_RUN) continue;
                    user.setSquadInactivityWarnedAt(now);
                    appUserRepository.save(user);
                    eventPublisher.publishEvent(new SquadInactivityEvent(this, SquadInactivityEvent.Kind.WARNING, user.getTelegramId(), squad.getName(), List.of()));
                    warned++;
                } else if (!last.plusDays(INACTIVE_DAYS).isAfter(now) && warnedAt.plusHours(WARN_BEFORE_DAYS * 24L - 2).isBefore(now)) {
                    if (kicked >= KICK_PER_RUN) continue;
                    user.setSquadId(null);
                    user.setSquadJoinedAt(null);
                    user.setSquadInactivityWarnedAt(null);
                    appUserRepository.save(user);
                    kickedIds.add(user.getId());
                    kickedBySquad.computeIfAbsent(squad.getId(), k -> new ArrayList<>()).add(displayName(user));
                    eventPublisher.publishEvent(new SquadInactivityEvent(this, SquadInactivityEvent.Kind.KICKED, user.getTelegramId(), squad.getName(), List.of()));
                    kicked++;
                }
            } catch (Exception e) {
                log.warn("Squad inactivity check failed for user {}", user.getTelegramId(), e);
            }
        }
        // 2) капитаны: после обычных участников, чтобы преемника выбирать из тех, кто остался; афк-капитана исключаем так же и передаём капитанство
        Map<Long, AppUser> byTelegramId = members.stream().collect(Collectors.toMap(AppUser::getTelegramId, Function.identity(), (x, y) -> x));
        Set<Long> disbanded = new HashSet<>();
        for (Squad squad : squads.values()) {
            AppUser captain = byTelegramId.get(squad.getCaptainTelegramId());
            try {
                if (captain == null || captain.isBlocked() || !squad.getId().equals(captain.getSquadId())) continue;
                LocalDateTime last = lastActivity(captain, lastQuestAt.get(captain.getId()));
                if (last == null) continue;
                if (!last.plusDays(INACTIVE_DAYS - WARN_BEFORE_DAYS).isBefore(now)) {
                    if (captain.getSquadInactivityWarnedAt() != null) {
                        captain.setSquadInactivityWarnedAt(null);
                        appUserRepository.save(captain);
                    }
                    continue;
                }
                LocalDateTime warnedAt = captain.getSquadInactivityWarnedAt();
                if (warnedAt == null || warnedAt.isBefore(last)) {
                    if (warned >= WARN_PER_RUN) continue;
                    captain.setSquadInactivityWarnedAt(now);
                    appUserRepository.save(captain);
                    eventPublisher.publishEvent(new SquadInactivityEvent(this, SquadInactivityEvent.Kind.WARNING_CAPTAIN, captain.getTelegramId(), squad.getName(), List.of()));
                    warned++;
                } else if (!last.plusDays(INACTIVE_DAYS).isAfter(now) && warnedAt.plusHours(WARN_BEFORE_DAYS * 24L - 2).isBefore(now)) {
                    if (kicked >= KICK_PER_RUN) continue;
                    List<AppUser> rest = members.stream()
                            .filter(m -> squad.getId().equals(m.getSquadId()) && !m.getId().equals(captain.getId()) && !kickedIds.contains(m.getId()))
                            .toList();
                    // преемник: самый активный в отряде (сначала те, кто сам не афк, затем по XP за неделю и общему XP)
                    AppUser successor = rest.stream().filter(m -> !m.isBlocked())
                            .max(Comparator.<AppUser, Boolean>comparing(m -> isRecentlyActive(m, lastQuestAt.get(m.getId()), now))
                                    .thenComparingLong(AppUser::getWeeklyXp).thenComparingLong(AppUser::getXp))
                            .orElse(null);
                    captain.setSquadId(null);
                    captain.setSquadJoinedAt(null);
                    captain.setSquadInactivityWarnedAt(null);
                    appUserRepository.save(captain);
                    kickedIds.add(captain.getId());
                    kicked++;
                    if (successor == null) { // некому передать - отряд расформировывается, как при выходе последнего капитана
                        for (AppUser m : rest) {
                            m.setSquadId(null);
                            m.setSquadJoinedAt(null);
                            appUserRepository.save(m);
                        }
                        squad.setStatus("DISBANDED");
                        squadRepository.save(squad);
                        disbanded.add(squad.getId());
                        eventPublisher.publishEvent(new SquadInactivityEvent(this, SquadInactivityEvent.Kind.CAPTAIN_REMOVED, captain.getTelegramId(), squad.getName(), List.of()));
                    } else {
                        squad.setCaptainTelegramId(successor.getTelegramId());
                        squadRepository.save(squad);
                        eventPublisher.publishEvent(new SquadInactivityEvent(this, SquadInactivityEvent.Kind.CAPTAIN_REMOVED, captain.getTelegramId(), squad.getName(), List.of(displayName(successor))));
                        eventPublisher.publishEvent(new SquadInactivityEvent(this, SquadInactivityEvent.Kind.NEW_CAPTAIN, successor.getTelegramId(), squad.getName(), List.of()));
                    }
                }
            } catch (Exception e) {
                log.warn("Squad inactivity check failed for captain {}", squad.getCaptainTelegramId(), e);
            }
        }
        for (Map.Entry<Long, List<String>> e : kickedBySquad.entrySet()) {
            Squad squad = squads.get(e.getKey());
            if (disbanded.contains(squad.getId())) continue;
            eventPublisher.publishEvent(new SquadInactivityEvent(this, SquadInactivityEvent.Kind.CAPTAIN_SUMMARY, squad.getCaptainTelegramId(), squad.getName(), e.getValue()));
        }
        if (warned > 0 || kicked > 0) log.info("[SquadInactivity] warned {}, kicked {} (members checked: {})", warned, kicked, members.size());
    }

    /** Заходил за последние INACTIVE_DAYS - WARN_BEFORE_DAYS дней (не подпадает под предупреждение). */
    private static boolean isRecentlyActive(AppUser user, LocalDateTime lastQuest, LocalDateTime now) {
        LocalDateTime last = lastActivity(user, lastQuest);
        return last != null && !last.plusDays(INACTIVE_DAYS - WARN_BEFORE_DAYS).isBefore(now);
    }

    private static LocalDateTime lastActivity(AppUser user, LocalDateTime lastQuest) {
        LocalDateTime best = user.getLastActivityDate() != null ? user.getLastActivityDate().atStartOfDay() : null;
        for (LocalDateTime c : new LocalDateTime[]{lastQuest, user.getSquadJoinedAt()}) {
            if (c != null && (best == null || c.isAfter(best))) best = c;
        }
        return best;
    }

    private static String displayName(AppUser user) {
        if (user.getTelegramUsername() != null && !user.getTelegramUsername().isBlank()) return "@" + user.getTelegramUsername();
        if (user.getTelegramFirstName() != null && !user.getTelegramFirstName().isBlank()) return user.getTelegramFirstName();
        return String.valueOf(user.getTelegramId());
    }
}
