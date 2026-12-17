package ru.gamebot.platform.service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
                    kickedBySquad.computeIfAbsent(squad.getId(), k -> new ArrayList<>()).add(displayName(user));
                    eventPublisher.publishEvent(new SquadInactivityEvent(this, SquadInactivityEvent.Kind.KICKED, user.getTelegramId(), squad.getName(), List.of()));
                    kicked++;
                }
            } catch (Exception e) {
                log.warn("Squad inactivity check failed for user {}", user.getTelegramId(), e);
            }
        }
        for (Map.Entry<Long, List<String>> e : kickedBySquad.entrySet()) {
            Squad squad = squads.get(e.getKey());
            eventPublisher.publishEvent(new SquadInactivityEvent(this, SquadInactivityEvent.Kind.CAPTAIN_SUMMARY, squad.getCaptainTelegramId(), squad.getName(), e.getValue()));
        }
        if (warned > 0 || kicked > 0) log.info("[SquadInactivity] warned {}, kicked {} (members checked: {})", warned, kicked, members.size());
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
