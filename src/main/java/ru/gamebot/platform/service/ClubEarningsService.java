package ru.gamebot.platform.service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import ru.gamebot.platform.domain.repository.ExcTransactionRepository;

/** Цифры для раздела сайта «Сколько зарабатывают в клубе» (29.11.2026, владелец). Активный игрок - получал игровые EXC хотя бы в 5 разных дней за 30 дней;
 *  спонсорские начисления, приветственный бонус, возвраты и переводы заработком не считаются. Пересчёт не чаще раза в час. */
@Slf4j
@Service
@RequiredArgsConstructor
public class ClubEarningsService {

    /** Меньше игроков в выборке - цифры за игру не показываем: по горстке людей «типичный результат» ничего не значит. */
    private static final int MIN_SAMPLE = 30;
    private static final int MIN_DAYS = 5;
    private static final Duration TTL = Duration.ofHours(1);

    private final ExcTransactionRepository excTransactionRepository;
    private final SponsoredQuestsService sponsoredQuestsService;

    /** Нули означают «показывать нечего»: сайт такую карточку скрывает. */
    public record Earnings(long regularMedianExc, long regularTopExc, long sponsorPrizeRub) { }

    private volatile Earnings cached;
    private volatile LocalDateTime cachedAt;

    public Earnings current() {
        Earnings value = cached;
        if (value != null && cachedAt.plus(TTL).isAfter(LocalDateTime.now())) return value;
        long median = 0;
        long top = 0;
        long sponsor = 0;
        try {
            List<Long> sorted = regularTotals(excTransactionRepository.findGameEarningRows(LocalDateTime.now().minusDays(30)));
            if (sorted.size() >= MIN_SAMPLE) {
                median = roundDownToThousand(percentile(sorted, 0.5));
                top = roundDownToThousand(percentile(sorted, 0.9));
            }
        } catch (Exception e) {
            log.warn("Club earnings: game totals failed", e);
        }
        try {
            sponsor = sponsoredQuestsService.bankRub(null, sponsoredQuestsService.activeQuests());
        } catch (Exception e) {
            log.warn("Club earnings: sponsor sum failed", e);
        }
        Earnings fresh = new Earnings(median, top, sponsor);
        cachedAt = LocalDateTime.now();
        cached = fresh;
        return fresh;
    }

    /** Суммы тех, у кого начисления были не меньше чем в MIN_DAYS разных дней, по возрастанию. */
    private static List<Long> regularTotals(List<Object[]> rows) {
        Map<Long, Long> totals = new HashMap<>();
        Map<Long, Set<LocalDate>> days = new HashMap<>();
        for (Object[] row : rows) {
            Long userId = (Long) row[0];
            totals.merge(userId, ((Number) row[1]).longValue(), Long::sum);
            days.computeIfAbsent(userId, k -> new HashSet<>()).add(((LocalDateTime) row[2]).toLocalDate());
        }
        return totals.entrySet().stream().filter(e -> days.get(e.getKey()).size() >= MIN_DAYS)
                .map(Map.Entry::getValue).sorted().toList();
    }

    /** Перцентиль с линейной интерполяцией, как PERCENTILE_CONT в разовых замерах. Список отсортирован и не пуст. */
    private static long percentile(List<Long> sorted, double p) {
        double pos = p * (sorted.size() - 1);
        int low = (int) Math.floor(pos);
        int high = (int) Math.ceil(pos);
        return Math.round(sorted.get(low) + (sorted.get(high) - sorted.get(low)) * (pos - low));
    }

    private static long roundDownToThousand(long value) {
        return value / 1000 * 1000;
    }
}
