package ru.gamebot.platform.config;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.gamebot.platform.domain.model.AppSetting;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.model.ExcTransaction;
import ru.gamebot.platform.domain.model.RewardRequest;
import ru.gamebot.platform.domain.repository.AppSettingRepository;
import ru.gamebot.platform.domain.repository.AppUserRepository;
import ru.gamebot.platform.domain.repository.ExcTransactionRepository;
import ru.gamebot.platform.domain.repository.RewardRequestRepository;
import ru.gamebot.platform.service.ExcTransactionService;

/**
 * Разовый пересчёт «обменянных» рублей (16.12.2026): с 13.12 игроки меняют EXC на рубли, и модератору нужно видеть, какая часть рублёвого баланса и заявки получена обменом.
 * Счётчик AppUser.exchangedRub и RewardRequest.exchangedPart до этого не велись, поэтому по рублёвой истории игроков, хотя бы раз менявших EXC на рубли, повторяется
 * то же правило, что и в ExcTransactionService.creditSponsor: обмен добавляет, любое списание сначала уменьшает, возврат по заявке возвращает потраченную обменную часть.
 * Игроков без обмена не касается (у них счётчик остаётся 0). Выполняется один раз (метка в app_settings); результат не зависит от того, сколько раз его запускали.
 */
@Slf4j
@Component
@Order(10)
@RequiredArgsConstructor
public class ExchangedRubBackfillRunner implements CommandLineRunner {

    private static final String MARKER = "exchanged.rub.backfill.v1";

    private final ExcTransactionRepository excTransactionRepository;
    private final RewardRequestRepository rewardRequestRepository;
    private final AppUserRepository appUserRepository;
    private final AppSettingRepository appSettingRepository;
    private final PlatformTransactionManager transactionManager;

    @Override
    public void run(String... args) {
        try {
            new TransactionTemplate(transactionManager).executeWithoutResult(status -> backfillOnce());
        } catch (Exception e) {
            log.error("[ExchangedRub] Пересчёт не выполнен, повторится при следующем старте", e);
        }
    }

    /** Списание по заявке, у которого известна обменная часть: по нему находим заявку. */
    private record Debit(long units, java.time.LocalDateTime at, long taken) {}

    private void backfillOnce() {
        if (appSettingRepository.existsById(MARKER)) {
            return;
        }
        Map<Long, List<ExcTransaction>> byUser = new LinkedHashMap<>();
        for (ExcTransaction t : excTransactionRepository.findSponsorHistoryOfConverters()) {
            byUser.computeIfAbsent(t.getUser().getId(), k -> new ArrayList<>()).add(t);
        }
        int users = 0;
        int requests = 0;
        for (Map.Entry<Long, List<ExcTransaction>> entry : byUser.entrySet()) {
            AppUser user = appUserRepository.findById(entry.getKey()).orElse(null);
            if (user == null) continue;
            long exchanged = 0;
            long outstanding = 0; // сколько обменной части списано по заявкам и ещё не вернулось
            List<Debit> debits = new ArrayList<>();
            for (ExcTransaction t : entry.getValue()) {
                long amount = t.getAmount();
                if (amount < 0) {
                    long take = Math.min(exchanged, -amount);
                    exchanged -= take;
                    boolean forRequest = ExcTransactionService.WITHDRAWAL.equals(t.getType()) || ExcTransactionService.SHOP_BUY.equals(t.getType());
                    if (forRequest && take > 0) {
                        outstanding += take;
                        debits.add(new Debit(-amount, t.getCreatedAt(), take));
                    }
                } else if (ExcTransactionService.CONVERT.equals(t.getType())) {
                    exchanged += amount;
                } else if (ExcTransactionService.SHOP_REFUND.equals(t.getType()) && outstanding > 0) {
                    long back = Math.min(outstanding, amount);
                    outstanding -= back;
                    exchanged += back;
                }
                if (t.getBalanceAfter() != null) {
                    exchanged = Math.max(0, Math.min(exchanged, t.getBalanceAfter()));
                }
            }
            user.setExchangedRub(Math.max(0, Math.min(exchanged, user.getSponsorCoins())));
            appUserRepository.save(user);
            users++;
            requests += matchRequests(user, debits);
        }
        AppSetting marker = new AppSetting();
        marker.setKey(MARKER);
        marker.setValue(users + "/" + requests);
        appSettingRepository.save(marker);
        log.info("[ExchangedRub] Пересчитано игроков: {}, заявок с обменной частью: {}", users, requests);
    }

    /** Привязывает списания к заявкам игрока по сумме и времени создания (заявка создаётся в той же транзакции, что и списание). */
    private int matchRequests(AppUser user, List<Debit> debits) {
        if (debits.isEmpty()) return 0;
        List<RewardRequest> candidates = rewardRequestRepository.findByUserAndFromSponsorTrueOrderByCreatedAtAsc(user);
        Set<Long> used = new HashSet<>();
        int matched = 0;
        for (Debit d : debits) {
            for (RewardRequest r : candidates) {
                if (used.contains(r.getId()) || r.getCreatedAt() == null || r.getPaidPriceCoins() == null) continue;
                if (r.getPaidPriceCoins() != d.units()) continue;
                if (Math.abs(Duration.between(r.getCreatedAt(), d.at()).toSeconds()) > 60) continue;
                if (r.getExchangedPart() == 0) {
                    r.setExchangedPart(Math.min(d.taken(), r.getPaidPriceCoins()));
                    rewardRequestRepository.save(r);
                    matched++;
                }
                used.add(r.getId());
                break;
            }
        }
        return matched;
    }
}
