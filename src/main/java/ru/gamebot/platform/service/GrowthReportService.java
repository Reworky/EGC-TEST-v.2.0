package ru.gamebot.platform.service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import ru.gamebot.platform.domain.model.StreamerPartner;
import ru.gamebot.platform.domain.model.TrafficSource;
import ru.gamebot.platform.domain.repository.AppUserRepository;
import ru.gamebot.platform.domain.repository.FlyerTaskRewardRepository;
import ru.gamebot.platform.event.GrowthReportEvent;

/**
 * Недельный отчёт по росту для админов (07.12.2026, список автоматизации продвижения): по понедельникам 06:00 UTC (13:00 по МСК+4) и по команде /growth.
 * Новые игроки и сравнение с прошлой неделей, активные, удержание, откуда пришли новые (приглашения, метки источников, стримеры), Flyer и выплаты.
 * Состояния не хранит и ничего не догоняет: после деплоя отчёт придёт в ближайший понедельник, бэклог не влияет.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GrowthReportService {

    private final AppUserRepository appUserRepository;
    private final TrafficSourceService trafficSourceService;
    private final StreamerPartnerService streamerPartnerService;
    private final FlyerTaskRewardRepository flyerRewardRepository;
    private final ProofStatsService proofStatsService;
    private final RewardService rewardService;
    private final ApplicationEventPublisher eventPublisher;

    @Scheduled(cron = "0 0 6 * * MON")
    public void weekly() {
        try {
            eventPublisher.publishEvent(new GrowthReportEvent(this, build()));
        } catch (Exception e) {
            log.error("Weekly growth report failed", e);
        }
    }

    private static String num(long v) {
        return String.format(java.util.Locale.forLanguageTag("ru"), "%,d", v);
    }

    private static String pct(Integer v) {
        return v == null ? "мало данных" : v + "%";
    }

    public String build() {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime weekAgo = now.minusDays(7);
        long new7 = appUserRepository.countNewUsersSince(weekAgo);
        long new14 = appUserRepository.countNewUsersSince(now.minusDays(14));
        long prev = Math.max(0, new14 - new7);
        String delta = prev == 0 ? "" : " (неделей ранее " + prev + ", " + (new7 >= prev ? "+" : "") + Math.round((new7 - prev) * 100.0 / prev) + "%)";
        ProofStatsService.Stats st = proofStatsService.cachedStats();

        StringBuilder sb = new StringBuilder("📊 <b>Рост за неделю</b>\n\n");
        sb.append("👥 Новых игроков: <b>").append(new7).append("</b>").append(delta).append("\n");
        sb.append("🔥 Активных за неделю: <b>").append(st.activeWeek()).append("</b> из ").append(num(st.playersTotal())).append("\n");
        sb.append("🔁 Удержание: день 1 - ").append(pct(st.retention1Percent())).append(", день 7 - ").append(pct(st.retention7Percent()))
          .append(", день 30 - ").append(pct(st.retention30Percent())).append("\n\n");

        // Откуда пришли новые
        sb.append("📥 <b>Откуда пришли новые</b>\n");
        long invited = appUserRepository.countByReferredByTelegramIdIsNotNullAndCreatedAtGreaterThanEqualAndCreatedAtLessThan(weekAgo, now);
        long labelled = 0;
        List<String> sourceLines = new ArrayList<>();
        for (TrafficSource ts : trafficSourceService.findAll()) {
            long n = appUserRepository.countByTrafficSourceCodeAndCreatedAtGreaterThanEqual(ts.getCode(), weekAgo);
            if (n > 0) {
                labelled += n;
                sourceLines.add("• " + esc(ts.getName()) + " (" + esc(ts.getCode()) + "): " + n);
            }
        }
        sb.append("• по приглашениям друзей и стримеров: ").append(invited).append("\n");
        for (String line : sourceLines) sb.append(line).append("\n");
        long other = Math.max(0, new7 - invited - labelled);
        sb.append("• без метки (органика, канал, поиск): ").append(other).append("\n\n");

        // Стримеры
        List<StreamerPartner> partners = streamerPartnerService.findAll();
        if (!partners.isEmpty()) {
            sb.append("🎙 <b>Стримеры</b>\n");
            for (StreamerPartner p : partners) {
                long weekJoined = appUserRepository.countByReferredByTelegramIdAndCreatedAtGreaterThanEqual(p.getTelegramId(), weekAgo);
                StreamerPartnerService.Stats ps = streamerPartnerService.stats(p);
                sb.append("• ").append(esc(p.getDisplayName())).append(p.isActive() ? "" : " (выключен)").append(": за неделю пришло ").append(weekJoined)
                  .append(", активных всего ").append(ps.active()).append(", выплачено ").append(ps.earnedRub()).append(" ₽\n");
            }
            long pending = streamerPartnerService.pendingApplications().size();
            if (pending > 0) sb.append("• заявок ждёт решения: <b>").append(pending).append("</b>\n");
            sb.append("\n");
        }

        // Flyer
        long flyerTasks = flyerRewardRepository.countByCreatedAtGreaterThanEqual(weekAgo);
        if (flyerTasks > 0) {
            double flyerIncome = flyerRewardRepository.sumPriceRubSince(weekAgo);
            long toPlayers = flyerRewardRepository.sumRewardUnitsSince(weekAgo);
            sb.append("🎯 <b>Задания партнёров (Flyer)</b>\n");
            sb.append("• оплачено заданий: ").append(flyerTasks).append("\n");
            sb.append("• Flyer заплатил нам: ").append(String.format(java.util.Locale.forLanguageTag("ru"), "%.2f", flyerIncome)).append(" ₽, игрокам начислено ")
              .append(RubleText.rub(toPlayers)).append("\n\n");
        }

        // Выплаты
        RewardService.WithdrawalPeriodStats w = rewardService.withdrawalStatsBetween(weekAgo, LocalDateTime.now().plusMinutes(1));
        sb.append("💸 <b>Выплаты за неделю</b>\n");
        sb.append("• заявок: ").append(w.count()).append(", рублями и в GRAM: ").append(num(w.totalRub() + w.totalTonRub())).append(" ₽");
        if (w.totalStars() > 0) sb.append(", звёздами: ").append(num(w.totalStars())).append(" ⭐");
        return sb.toString();
    }

    private static String esc(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
