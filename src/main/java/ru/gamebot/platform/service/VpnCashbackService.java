package ru.gamebot.platform.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.gamebot.platform.domain.model.AppSetting;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.model.VpnCashbackClaim;
import ru.gamebot.platform.domain.repository.AppSettingRepository;
import ru.gamebot.platform.domain.repository.AppUserRepository;
import ru.gamebot.platform.domain.repository.VpnCashbackClaimRepository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * VPN по партнёрской ссылке с кэшбэком (решение владельца 11.12.2026): игрок платит партнёру полную цену, присылает чек,
 * после одобрения админом EXC переносятся на рублёвый (спонсорский) баланс 1 к 1 (100 EXC = 1 ₽).
 * Партнёрка не показывает, кто именно купил, поэтому защита такая: одобрить можно не больше заявок, чем оплат в кабинете (число вносит админ).
 * Всё за выключателем app_settings «vpnref.enabled» (по умолчанию выключен); без рублёвого баланса не включается.
 */
@Service
@RequiredArgsConstructor
public class VpnCashbackService {

    public static final String PENDING = "PENDING";
    public static final String APPROVED = "APPROVED";
    public static final String REJECTED = "REJECTED";

    private static final String ENABLED_KEY = "vpnref.enabled";
    private static final String LINK_KEY = "vpnref.link";
    private static final String PAYMENTS_KEY = "vpnref.payments";
    private static final String DEFAULT_LINK = "https://t.me/LiteVPN_robot?start=link_eec90d8eff";

    /** Тариф партнёра: срок и сколько EXC меняется на рубли. */
    public record Tier(int months, String label, long exc) {
        public long rub() {
            return exc / 100;
        }
    }

    public static final List<Tier> TIERS = List.of(
            new Tier(1, "1 месяц", 5_000),
            new Tier(3, "3 месяца", 14_000),
            new Tier(6, "6 месяцев", 24_000),
            new Tier(12, "Год", 40_000));

    public static Optional<Tier> tier(int months) {
        return TIERS.stream().filter(t -> t.months() == months).findFirst();
    }

    public enum Decision { DONE, NOT_PENDING, NO_PAYMENT, NOT_ENOUGH_EXC }

    public record Result(Decision decision, VpnCashbackClaim claim) {}

    private final VpnCashbackClaimRepository claims;
    private final AppSettingRepository appSettingRepository;
    private final AppUserRepository appUserRepository;
    private final ExcTransactionService excTx;
    private final SponsorBalanceService sponsorBalanceService;
    private final WithdrawBudgetService withdrawBudgetService;
    private final ru.gamebot.platform.domain.repository.Vpn2UserRepository vpn2Users;
    private final ru.gamebot.platform.domain.repository.Vpn2AccountRepository vpn2Accounts;
    private final ru.gamebot.platform.domain.repository.VpnBroadcastLogRepository broadcastLog;

    public static final String BROADCAST_CAMPAIGN = "vpnref";

    /** Кому слать рассылку «VPN с кэшбэком»: открывали VPN-бота, есть в основном боте, не заблокированы, не отключили напоминания,
     *  нет действующего ключа нашего VPN и рассылка им ещё не доходила. */
    public List<AppUser> broadcastAudience() {
        java.util.Set<Long> done = broadcastLog.findDeliveredTelegramIds(BROADCAST_CAMPAIGN);
        List<AppUser> result = new java.util.ArrayList<>();
        for (ru.gamebot.platform.domain.model.Vpn2User v : vpn2Users.findAll()) {
            Long tg = v.getTelegramId();
            if (tg == null || v.isRemindOff() || done.contains(tg)) continue;
            boolean running = vpn2Accounts.findByTelegramId(tg)
                    .map(a -> ru.gamebot.platform.domain.model.Vpn2Account.STATUS_ACTIVE.equals(a.getStatus())
                            && a.getExpiresAt() != null && a.getExpiresAt().isAfter(LocalDateTime.now()))
                    .orElse(false);
            if (running) continue;
            appUserRepository.findByTelegramId(tg).filter(u -> !u.isBlocked()).ifPresent(result::add);
        }
        return result;
    }

    public boolean enabled() {
        return "true".equalsIgnoreCase(setting(ENABLED_KEY, "false")) && sponsorBalanceService.enabled();
    }

    public void setEnabled(boolean on) {
        save(ENABLED_KEY, String.valueOf(on));
    }

    public String link() {
        return setting(LINK_KEY, DEFAULT_LINK);
    }

    public void setLink(String link) {
        save(LINK_KEY, link);
    }

    /** Число оплат в кабинете партнёрки: вносит админ. */
    public long payments() {
        try {
            return Long.parseLong(setting(PAYMENTS_KEY, "0"));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    public void setPayments(long payments) {
        save(PAYMENTS_KEY, String.valueOf(payments));
    }

    public boolean hasPending(Long telegramId) {
        return claims.existsByTelegramIdAndStatus(telegramId, PENDING);
    }

    public Optional<VpnCashbackClaim> pendingOf(Long telegramId) {
        return claims.findFirstByTelegramIdAndStatus(telegramId, PENDING);
    }

    public boolean receiptUsed(String uniqueId) {
        return claims.existsByReceiptUniqueIdAndStatusNot(uniqueId, REJECTED);
    }

    public long countByStatus(String status) {
        return claims.countByStatus(status);
    }

    public List<VpnCashbackClaim> pending() {
        return claims.findTop10ByStatusOrderByCreatedAtAsc(PENDING);
    }

    public Optional<VpnCashbackClaim> find(Long id) {
        return claims.findById(id);
    }

    @Transactional
    public VpnCashbackClaim create(Long telegramId, Tier tier, String fileId, String uniqueId) {
        VpnCashbackClaim claim = new VpnCashbackClaim();
        claim.setTelegramId(telegramId);
        claim.setPeriodMonths(tier.months());
        claim.setExcAmount(tier.exc());
        claim.setReceiptFileId(fileId);
        claim.setReceiptUniqueId(uniqueId);
        claim.setStatus(PENDING);
        claim.setCreatedAt(LocalDateTime.now());
        return claims.save(claim);
    }

    /** Одобрение: проверки и перенос EXC на рублёвый баланс одной транзакцией; повторное нажатие ничего не начисляет. */
    @Transactional
    public Result approve(Long claimId) {
        VpnCashbackClaim claim = claims.findByIdForUpdate(claimId).orElse(null);
        if (claim == null || !PENDING.equals(claim.getStatus())) return new Result(Decision.NOT_PENDING, claim);
        if (claims.countByStatus(APPROVED) >= payments()) return new Result(Decision.NO_PAYMENT, claim);
        AppUser user = appUserRepository.findByTelegramId(claim.getTelegramId()).orElse(null);
        if (user == null) return new Result(Decision.NOT_PENDING, claim);
        excTx.refreshCoins(user);
        if (user.getCoins() < claim.getExcAmount()) return new Result(Decision.NOT_ENOUGH_EXC, claim);
        excTx.creditExc(user, -claim.getExcAmount(), ExcTransactionService.DEBIT, "Кэшбэк за VPN: обмен EXC на рубли");
        excTx.creditSponsor(user, claim.getExcAmount(), ExcTransactionService.BONUS, "Кэшбэк за VPN");
        withdrawBudgetService.grantForSponsorQuest(user.getId(), null, claim.getExcAmount()); // VPN стоит в «Увеличить лимит»: кэшбэк поднимает и лимит (23.12.2026)
        claim.setStatus(APPROVED);
        setTaken(claim.getTelegramId(), false); // квест закрыт - из «Мои лимиты» уходит
        claim.setDecidedAt(LocalDateTime.now());
        return new Result(Decision.DONE, claims.save(claim));
    }

    @Transactional
    public Result reject(Long claimId) {
        VpnCashbackClaim claim = claims.findByIdForUpdate(claimId).orElse(null);
        if (claim == null || !PENDING.equals(claim.getStatus())) return new Result(Decision.NOT_PENDING, claim);
        claim.setStatus(REJECTED);
        claim.setDecidedAt(LocalDateTime.now());
        return new Result(Decision.DONE, claims.save(claim));
    }

    private static final String TAKEN_KEY = "vpnref.taken.";

    /** Игрок нажал «Взять» на карточке LiteVPN (или уже прислал чек) - как взятый квест. */
    public boolean taken(Long telegramId) {
        return "1".equals(setting(TAKEN_KEY + telegramId, "0")) || hasPending(telegramId);
    }

    public void setTaken(Long telegramId, boolean taken) {
        save(TAKEN_KEY + telegramId, taken ? "1" : "0");
    }

    private String setting(String key, String fallback) {
        return appSettingRepository.findById(key)
                .map(AppSetting::getValue)
                .map(String::trim)
                .filter(v -> !v.isEmpty())
                .orElse(fallback);
    }

    private void save(String key, String value) {
        AppSetting setting = appSettingRepository.findById(key).orElseGet(() -> {
            AppSetting created = new AppSetting();
            created.setKey(key);
            return created;
        });
        setting.setValue(value);
        appSettingRepository.save(setting);
    }
}
