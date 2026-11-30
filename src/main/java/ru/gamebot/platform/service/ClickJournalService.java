package ru.gamebot.platform.service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.model.ClickEvent;
import ru.gamebot.platform.domain.repository.AppUserRepository;
import ru.gamebot.platform.domain.repository.ClickEventRepository;

/** Журнал действий игроков из ссылок-источников: каждое нажатие и сообщение боту в первые TRACK_DAYS дней после прихода.
 *  Тексты сообщений игроков не сохраняются (там могут быть личные данные) - только факт «написал(а) текст», команды и кнопки.
 *  Что происходит в мини-приложении и нажатия по кнопкам-ссылкам (канал, сайт) Telegram боту не сообщает, их здесь нет. */
@Slf4j
@Service
@RequiredArgsConstructor
public class ClickJournalService {

    public static final int TRACK_DAYS = 30;
    /** Сколько минут тишины считаем «ушёл»: до этого последнее действие не показываем как точку выхода. */
    private static final int IDLE_MINUTES = 60;

    private final ClickEventRepository repository;
    private final AppUserRepository appUserRepository;

    /** Не должно мешать боту: любые ошибки глотаются. Вызывать вне транзакции, после обработки апдейта (новый игрок уже создан). */
    public void record(Long telegramId, String label, String buttonData, LocalDateTime at) {
        if (telegramId == null || label == null || label.isBlank()) return;
        try {
            AppUser user = appUserRepository.findByTelegramId(telegramId).orElse(null);
            if (user == null || user.getTrafficSourceCode() == null || user.getTrafficSourceCode().isBlank()) return;
            if (user.getCreatedAt() == null || user.getCreatedAt().isBefore(at.minusDays(TRACK_DAYS))) return;
            ClickEvent e = new ClickEvent();
            e.setTelegramId(telegramId);
            e.setSourceCode(cut(user.getTrafficSourceCode(), 255));
            e.setLabel(cut(label, 160));
            e.setButtonData(buttonData == null ? null : cut(buttonData, 160));
            e.setCreatedAt(at);
            repository.save(e);
        } catch (Exception ex) {
            log.warn("[ClickJournal] failed to record action of {}: {}", telegramId, ex.getMessage());
        }
    }

    private static String cut(String s, int max) {
        if (s.length() <= max) return s;
        int end = Character.isHighSurrogate(s.charAt(max - 1)) ? max - 1 : max;
        return s.substring(0, end);
    }

    /** Строка «действие - сколько игроков - сколько раз». */
    public record Opened(String label, int players, int times) {}

    /** Строка «на чём остановились - сколько игроков». */
    public record LeftAt(String label, int players) {}

    public record PlayerLine(Long telegramId, int actions, LocalDateTime last) {}

    public record Summary(int players, int actions, int stillActive, List<Opened> opened, List<LeftAt> leftAt, List<PlayerLine> recent) {}

    /** sourceCode = null - по всем источникам. Период - действия за последние TRACK_DAYS дней. */
    public Summary summary(String sourceCode) {
        LocalDateTime since = LocalDateTime.now().minusDays(TRACK_DAYS);
        List<ClickEvent> events = sourceCode == null
                ? repository.findByCreatedAtAfterOrderByCreatedAtAscIdAsc(since)
                : repository.findBySourceCodeAndCreatedAtAfterOrderByCreatedAtAscIdAsc(sourceCode, since);
        Map<String, Set<Long>> players = new HashMap<>();
        Map<String, Integer> times = new HashMap<>();
        Map<Long, ClickEvent> lastByUser = new LinkedHashMap<>();
        Map<Long, Integer> countByUser = new HashMap<>();
        for (ClickEvent e : events) {
            String key = groupKey(e.getLabel());
            players.computeIfAbsent(key, k -> new HashSet<>()).add(e.getTelegramId());
            times.merge(key, 1, Integer::sum);
            lastByUser.put(e.getTelegramId(), e);
            countByUser.merge(e.getTelegramId(), 1, Integer::sum);
        }
        List<Opened> opened = new ArrayList<>();
        players.forEach((k, v) -> opened.add(new Opened(k, v.size(), times.get(k))));
        opened.sort(Comparator.comparingInt(Opened::players).reversed()
                .thenComparing(Comparator.comparingInt(Opened::times).reversed()).thenComparing(Opened::label));

        LocalDateTime idle = LocalDateTime.now().minusMinutes(IDLE_MINUTES);
        Map<String, Integer> left = new HashMap<>();
        int stillActive = 0;
        for (ClickEvent e : lastByUser.values()) {
            if (e.getCreatedAt().isAfter(idle)) stillActive++;
            else left.merge(groupKey(e.getLabel()), 1, Integer::sum);
        }
        List<LeftAt> leftAt = new ArrayList<>();
        left.forEach((k, v) -> leftAt.add(new LeftAt(k, v)));
        leftAt.sort(Comparator.comparingInt(LeftAt::players).reversed().thenComparing(LeftAt::label));

        List<PlayerLine> recent = new ArrayList<>();
        lastByUser.forEach((id, e) -> recent.add(new PlayerLine(id, countByUser.get(id), e.getCreatedAt())));
        recent.sort(Comparator.comparing(PlayerLine::last).reversed());
        return new Summary(lastByUser.size(), events.size(), stillActive, opened, leftAt, recent);
    }

    /** Счётчики в скобках не должны дробить одну кнопку на разные строки: «Мои квесты (2)» и «Мои квесты (3)» - одно действие. */
    private static String groupKey(String label) {
        String s = label.replaceAll("\\s*\\(\\d+\\)\\s*$", "").trim();
        return s.isEmpty() ? label : s;
    }

    /** Путь одного игрока: [время, пауза перед действием или пусто, действие], по порядку. */
    public List<String[]> path(Long telegramId) {
        DateTimeFormatter f = DateTimeFormatter.ofPattern("dd.MM HH:mm:ss");
        List<String[]> out = new ArrayList<>();
        LocalDateTime prev = null;
        for (ClickEvent e : repository.findByTelegramIdOrderByCreatedAtAscIdAsc(telegramId)) {
            String pause = "";
            if (prev != null) {
                long min = java.time.Duration.between(prev, e.getCreatedAt()).toMinutes();
                if (min >= 1440) pause = (min / 1440) + " дн.";
                else if (min >= 60) pause = (min / 60) + " ч";
                else if (min >= 5) pause = min + " мин";
            }
            out.add(new String[]{f.format(e.getCreatedAt()), pause, e.getLabel()});
            prev = e.getCreatedAt();
        }
        return out;
    }
}
