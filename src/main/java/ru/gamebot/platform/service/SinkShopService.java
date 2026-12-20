package ru.gamebot.platform.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.Arrays;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.repository.AppUserRepository;

@Service
@RequiredArgsConstructor
public class SinkShopService {

    public static final long PRICE_REROLL = 2_000;
    public static final long PRICE_BOOST = 3_000;
    public static final long PRICE_TITLE_BASIC = 1_500;
    public static final long PRICE_TITLE_RARE = 4_500;
    public static final long PRICE_TITLE_EPIC = 7_500;
    public static final long PRICE_INSURANCE = 1_500;

    // Подняты 2026-09-20: при реальном диапазоне наград (1400-4500 EXC) и лимите "1 квест/час"
    // старые цены (3000/7500/5000) окупались всего за ~1 квест — недостаточно "кусались" как сток,
    // особенно после того как в карточку одобрения квеста добавили прямую кнопку в этот магазин
    // (см. sinkShopSuggestionButton) — стало проще случайно/импульсивно купить буст сразу же.
    public static final long PRICE_XP_BOOST_24H = 4_000;
    public static final long PRICE_EXC_BOOST_24H = 4_000;
    public static final long PRICE_DOUBLE_BOOST_24H = 6_500;
    public static final long PRICE_XP_BOOST_72H = 10_000;
    public static final long PRICE_EXC_BOOST_72H = 10_000;
    // Цены пересчитаны 2026-09-12 от реального текущего диапазона наград квестов (1400-4500 EXC,
    // категории "Сложные"/10000 EXC в проде больше нет — все игры с такой наградой деактивированы).
    // Раньше 2000 EXC почти всегда были выгоднее награды, которую разблокировали — перекрывали
    // анти-фарм смысл кулдауна/лимита слотов.
    public static final long PRICE_EXTRA_SLOT = 3_500;
    public static final long PRICE_COOLDOWN_REMOVAL = 3_000;
    public static final long PRICE_GIFT_BOOST = 4_500;

    private static final int BOOST_DURATION_HOURS = 24;
    private static final int BOOST_PERCENT = 20;
    private static final int MAX_DAILY_BOOSTS = 3;
    private static final int MAX_DAILY_REROLLS = 3;
    private static final int MAX_DAILY_COOLDOWN_REMOVALS = 2;
    // Потолки подписчика EGC Pass (2026-10-04, «лесенка» магазина: база -> за EXC -> только по подписке).
    // Ни один из них не печатает EXC: реролл и снятие кулдауна платные, а бусты XP влияют на EXC лишь косвенно.
    // EXC-буст сознательно не усилен (владелец: пока не увеличивать награду).
    public static final int PASS_MAX_DAILY_BOOSTS = 5;
    public static final int PASS_MAX_DAILY_REROLLS = 6;
    public static final int PASS_MAX_DAILY_COOLDOWN_REMOVALS = 4;
    public static final int PASS_XP_BOOST_PERCENT = 40;
    private static final int MAX_DAILY_GIFTS_SENT = 2;
    private static final int MAX_DAILY_GIFTS_RECEIVED = 1;

    private final AppUserRepository appUserRepository;
    private final ExcTransactionService excTx;
    private final ShopClosureService shopClosureService;
    private final ru.gamebot.platform.domain.repository.ExcTransferRepository excTransferRepository;

    /** Реролл квеста отключён 2026-10-10: механики «заменить набор квестов» в проекте никогда не было - покупка только списывала EXC (13 покупок за 90 дн.).
     *  Вернуть можно, когда появится реальная замена набора; до тех пор покупать нельзя ни в боте, ни в мини-апп (оба пути идут через этот метод). */
    @Transactional
    public void purchaseReroll(AppUser user) {
        requireShopOpen();
        if (true) {
            throw new IllegalArgumentException("Реролл квеста временно недоступен. EXC не списаны.");
        }
        int dailyRerolls = getDailyCount(user.getDailyRerollCount(), user.getDailyRerollDate());
        if (dailyRerolls >= maxDailyRerolls(user)) {
            throw new IllegalArgumentException("Достигнут дневной лимит реролла квеста (" + maxDailyRerolls(user) + " в сутки)." + passLimitHint(user, PASS_MAX_DAILY_REROLLS));
        }
        deductCoins(user, PRICE_REROLL, "Реролл квеста");
        user.setDailyRerollCount(dailyRerolls + 1);
        user.setDailyRerollDate(LocalDate.now());
        appUserRepository.save(user);
    }

    @Transactional
    public void purchaseBoost(AppUser user) {
        requireShopOpen();
        purchaseExcBoostTimed(user, 24);
    }

    /** Инцидент 2026-09-30 (жалоба игрока): каждое нажатие на кнопку титула списывало EXC заново,
     *  даже за титул, который у игрока уже есть, - "Покупка заменяет текущий титул" в тексте меню
     *  подразумевала это как задумку, но с точки зрения игрока это выглядело нечестно (платишь
     *  повторно за то же самое). Теперь платим только за титулы, которых ещё нет в ownedTitlesCsv -
     *  уже купленные надеваются бесплатно, как рамки аватара (ownedFramesCsv). */
    @Transactional
    public void purchaseTitle(AppUser user, String title, long price) {
        refreshLocked(user);
        String csv = user.getOwnedTitlesCsv();
        boolean alreadyOwned = csv != null && Arrays.asList(csv.split(",")).contains(title);
        if (!alreadyOwned) {
            deductCoins(user, price, "Титул: " + title);
            user.setOwnedTitlesCsv(csv == null || csv.isBlank() ? title : csv + "," + title);
        }
        user.setProfileTitle(title);
        appUserRepository.save(user);
    }

    @Transactional
    public void purchaseInsurance(AppUser user) {
        requireShopOpen();
        refreshLocked(user);
        if (user.isRetryInsuranceActive()) {
            throw new IllegalStateException("Страховка уже активна.");
        }
        deductCoins(user, PRICE_INSURANCE, "Страховка повторной попытки");
        user.setRetryInsuranceActive(true);
        appUserRepository.save(user);
    }

    @Transactional
    public void purchaseXpBoost(AppUser user, int hours) {
        requireShopOpen();
        refreshLocked(user);
        if (isXpBoostActive(user)) {
            throw new IllegalArgumentException("XP-буст уже активен.");
        }
        int dailyBoosts = getDailyCount(user.getDailyBoostCount(), user.getDailyBoostDate());
        if (dailyBoosts >= maxDailyBoosts(user)) {
            throw new IllegalArgumentException("Достигнут дневной лимит покупки бустов (" + maxDailyBoosts(user) + " в сутки)." + passLimitHint(user, PASS_MAX_DAILY_BOOSTS));
        }
        long price = hours == 72 ? PRICE_XP_BOOST_72H : PRICE_XP_BOOST_24H;
        deductCoins(user, price, "XP-буст ×" + hours + "ч");
        user.setXpBoostActiveUntil(LocalDateTime.now().plusHours(hours));
        user.setDailyBoostCount(dailyBoosts + 1);
        user.setDailyBoostDate(LocalDate.now());
        appUserRepository.save(user);
    }

    @Transactional
    public void purchaseExcBoostTimed(AppUser user, int hours) {
        requireShopOpen();
        refreshLocked(user);
        if (isExcBoostActive(user)) {
            throw new IllegalArgumentException("EXC-буст уже активен.");
        }
        int dailyBoosts = getDailyCount(user.getDailyBoostCount(), user.getDailyBoostDate());
        if (dailyBoosts >= maxDailyBoosts(user)) {
            throw new IllegalArgumentException("Достигнут дневной лимит покупки бустов (" + maxDailyBoosts(user) + " в сутки)." + passLimitHint(user, PASS_MAX_DAILY_BOOSTS));
        }
        long price = hours == 72 ? PRICE_EXC_BOOST_72H : PRICE_EXC_BOOST_24H;
        deductCoins(user, price, "EXC-буст ×" + hours + "ч");
        user.setExcBoostActiveUntil(LocalDateTime.now().plusHours(hours));
        user.setDailyBoostCount(dailyBoosts + 1);
        user.setDailyBoostDate(LocalDate.now());
        appUserRepository.save(user);
    }

    @Transactional
    public void purchaseDoubleBoost(AppUser user, int hours) {
        requireShopOpen();
        refreshLocked(user);
        if (isXpBoostActive(user)) {
            throw new IllegalArgumentException("XP-буст уже активен. Сначала дождитесь окончания.");
        }
        if (isExcBoostActive(user)) {
            throw new IllegalArgumentException("EXC-буст уже активен. Сначала дождитесь окончания.");
        }
        int dailyBoosts = getDailyCount(user.getDailyBoostCount(), user.getDailyBoostDate());
        if (dailyBoosts + 2 > maxDailyBoosts(user)) {
            throw new IllegalArgumentException("Недостаточно дневного лимита для двойного буста (нужно 2 слота, доступно " + (maxDailyBoosts(user) - dailyBoosts) + ")." + passLimitHint(user, PASS_MAX_DAILY_BOOSTS));
        }
        deductCoins(user, PRICE_DOUBLE_BOOST_24H, "Двойной буст ×" + hours + "ч");
        LocalDateTime until = LocalDateTime.now().plusHours(hours);
        user.setXpBoostActiveUntil(until);
        user.setExcBoostActiveUntil(until);
        user.setDailyBoostCount(dailyBoosts + 2);
        user.setDailyBoostDate(LocalDate.now());
        appUserRepository.save(user);
    }

    @Transactional
    public void purchaseExtraSlot(AppUser user) {
        requireShopOpen();
        refreshLocked(user);
        if (user.isPermanentExtraSlot()) {
            throw new IllegalArgumentException("У вас уже есть доп. слот квеста навсегда — покупать временный не нужно.");
        }
        if (isEgcPassActive(user)) {
            throw new IllegalArgumentException("Доп. слот уже включён в вашу подписку EGC Pass — покупать временный не нужно.");
        }
        if (hasExtraSlot(user)) {
            throw new IllegalArgumentException("Доп. слот уже активен до: " + user.getQuestSlotExtraUntil().format(java.time.format.DateTimeFormatter.ofPattern("dd.MM HH:mm")) + ".");
        }
        deductCoins(user, PRICE_EXTRA_SLOT, "Дополнительный слот квеста");
        user.setQuestSlotExtraUntil(LocalDateTime.now().plusHours(48));
        appUserRepository.save(user);
    }

    /** Возврат купленного, но так и не применённого снятия кулдауна (оно ждёт квест с кулдауном, а кулдауна нет: например, в квестах «без стен» его не бывает).
     *  Возвращает 3 000 EXC, снимает «ожидание» и возвращает покупку в дневной счётчик. */
    @Transactional
    public void refundCooldownRemoval(AppUser user) {
        refreshLocked(user);
        if (user.getCooldownBypassGame() == null) {
            throw new IllegalArgumentException("Нет купленного и неиспользованного снятия кулдауна.");
        }
        if (user.isCooldownBypassFree()) {
            throw new IllegalArgumentException("Это снятие кулдауна выпало на колесе, возврат EXC за него не предусмотрен.");
        }
        user.setCooldownBypassGame(null);
        excTx.creditExc(user, PRICE_COOLDOWN_REMOVAL, ExcTransactionService.SHOP_REFUND, "Возврат: снятие кулдауна не понадобилось");
        if (user.getDailyCooldownRemovals() > 0 && LocalDate.now().equals(user.getDailyCooldownDate())) {
            user.setDailyCooldownRemovals(user.getDailyCooldownRemovals() - 1);
        }
        appUserRepository.save(user);
    }

    @Transactional
    public void purchaseCooldownRemoval(AppUser user) {
        requireShopOpen();
        refreshLocked(user);
        int dailyRemovals = getDailyCount(user.getDailyCooldownRemovals(), user.getDailyCooldownDate());
        if (dailyRemovals >= maxDailyCooldownRemovals(user)) {
            throw new IllegalArgumentException("Достигнут дневной лимит снятий кулдауна (" + maxDailyCooldownRemovals(user) + " в сутки)." + passLimitHint(user, PASS_MAX_DAILY_COOLDOWN_REMOVALS));
        }
        if (user.getCooldownBypassGame() != null) {
            throw new IllegalArgumentException("Снятие кулдауна уже активно. Возьмите квест с кулдауном, чтобы использовать его.");
        }
        deductCoins(user, PRICE_COOLDOWN_REMOVAL, "Снятие кулдауна квеста");
        user.setCooldownBypassGame("ANY");
        user.setCooldownBypassFree(false);
        user.setDailyCooldownRemovals(dailyRemovals + 1);
        user.setDailyCooldownDate(LocalDate.now());
        appUserRepository.save(user);
    }

    @Transactional
    public boolean purchaseGiftBoost(AppUser sender, AppUser recipient) {
        requireShopOpen();
        if (sender.getId() != null && recipient.getId() != null && !sender.getId().equals(recipient.getId())) {
            // Порядок блокировок по id: два игрока, дарящие друг другу одновременно, не должны взаимно заблокироваться.
            AppUser first = sender.getId() < recipient.getId() ? sender : recipient;
            AppUser second = first == sender ? recipient : sender;
            refreshLocked(first);
            refreshLocked(second);
        }
        if (sender.getTelegramId().equals(recipient.getTelegramId())) {
            throw new IllegalArgumentException("Нельзя отправить подарок самому себе.");
        }
        int sentToday = getDailyCount(sender.getDailyGiftsSent(), sender.getDailyGiftSentDate());
        if (sentToday >= MAX_DAILY_GIFTS_SENT) {
            throw new IllegalArgumentException("Достигнут дневной лимит отправки подарков (" + MAX_DAILY_GIFTS_SENT + " в сутки).");
        }
        int receivedToday = getDailyCount(recipient.getDailyGiftsReceived(), recipient.getDailyGiftReceivedDate());
        if (receivedToday >= MAX_DAILY_GIFTS_RECEIVED) {
            throw new IllegalArgumentException("Этот игрок уже получил максимум подарков сегодня (" + MAX_DAILY_GIFTS_RECEIVED + " в сутки).");
        }
        deductCoins(sender, PRICE_GIFT_BOOST, "Подарок буст → " + recipient.getNickname());
        sender.setDailyGiftsSent(sentToday + 1);
        sender.setDailyGiftSentDate(LocalDate.now());
        appUserRepository.save(sender);

        LocalDateTime until = LocalDateTime.now().plusHours(24);
        if (isXpBoostActive(recipient) && recipient.getXpBoostActiveUntil().isAfter(until)) {
            recipient.setXpBoostActiveUntil(recipient.getXpBoostActiveUntil().plusHours(24));
        } else {
            recipient.setXpBoostActiveUntil(until);
        }
        recipient.setDailyGiftsReceived(receivedToday + 1);
        recipient.setDailyGiftReceivedDate(LocalDate.now());
        appUserRepository.save(recipient);

        return true;
    }

    public boolean isXpBoostActive(AppUser user) {
        return user.getXpBoostActiveUntil() != null
                && LocalDateTime.now().isBefore(user.getXpBoostActiveUntil());
    }

    public boolean isExcBoostActive(AppUser user) {
        return user.getExcBoostActiveUntil() != null
                && LocalDateTime.now().isBefore(user.getExcBoostActiveUntil());
    }

    public boolean isBoostActive(AppUser user) {
        return isExcBoostActive(user);
    }

    public int getBoostPercent(AppUser user) {
        return isBoostActive(user) ? BOOST_PERCENT : 0;
    }

    /** Купленный/выигранный XP-буст: +20%, у подписчика EGC Pass +40%. */
    public int getXpBoostPercent(AppUser user) {
        if (!isXpBoostActive(user)) return 0;
        return isEgcPassActive(user) ? PASS_XP_BOOST_PERCENT : BOOST_PERCENT;
    }

    public int maxDailyBoosts(AppUser user) { return isEgcPassActive(user) ? PASS_MAX_DAILY_BOOSTS : MAX_DAILY_BOOSTS; }
    public int maxDailyRerolls(AppUser user) { return isEgcPassActive(user) ? PASS_MAX_DAILY_REROLLS : MAX_DAILY_REROLLS; }
    public int maxDailyCooldownRemovals(AppUser user) { return isEgcPassActive(user) ? PASS_MAX_DAILY_COOLDOWN_REMOVALS : MAX_DAILY_COOLDOWN_REMOVALS; }

    /** Подсказка к сообщению о достигнутом лимите: у подписчика EGC Pass лимит выше (только если подписки ещё нет). */
    private String passLimitHint(AppUser user, int passLimit) {
        return isEgcPassActive(user) ? "" : " С EGC Pass лимит выше: " + passLimit + " в сутки.";
    }

    /** Бесплатная страховка раз в календарный месяц для подписчика EGC Pass (вместо покупки за EXC). */
    @Transactional
    public void claimPassInsurance(AppUser user) {
        if (!isEgcPassActive(user)) {
            throw new IllegalStateException("Бесплатная страховка доступна подписчикам EGC Pass.");
        }
        if (user.isRetryInsuranceActive()) {
            throw new IllegalStateException("Страховка уже активна.");
        }
        if (!passInsuranceAvailable(user)) {
            throw new IllegalStateException("Бесплатная страховка в этом месяце уже использована.");
        }
        user.setRetryInsuranceActive(true);
        user.setEgcPassFreeInsuranceDate(LocalDate.now());
        appUserRepository.save(user);
    }

    public boolean passInsuranceAvailable(AppUser user) {
        if (!isEgcPassActive(user)) return false;
        LocalDate last = user.getEgcPassFreeInsuranceDate();
        return last == null || !java.time.YearMonth.from(last).equals(java.time.YearMonth.now());
    }

    public boolean hasExtraSlot(AppUser user) {
        return user.getQuestSlotExtraUntil() != null
                && LocalDateTime.now().isBefore(user.getQuestSlotExtraUntil());
    }

    public boolean isEgcPassActive(AppUser user) {
        return user.getEgcPassActiveUntil() != null && LocalDateTime.now().isBefore(user.getEgcPassActiveUntil());
    }

    public boolean hasCooldownBypass(AppUser user, String gameName) {
        // Fix 7: bypass must match the game it was purchased for (or "ANY" for universal)
        String bypass = user.getCooldownBypassGame();
        if (bypass == null) return false;
        return "ANY".equalsIgnoreCase(bypass) || bypass.equalsIgnoreCase(gameName);
    }

    @Transactional
    public void consumeCooldownBypass(AppUser user, String gameName) {
        user.setCooldownBypassGame(null);
        user.setCooldownBypassFree(false);
        appUserRepository.save(user);
    }

    public long getMaxQuestSlots(AppUser user) {
        if (user.isPermanentExtraSlot() || isEgcPassActive(user)) {
            return 3;
        }
        // Новичковый темп: пока у игрока меньше ONBOARDING_QUEST_THRESHOLD одобренных квестов,
        // разрешаем вести 2 квеста параллельно, чтобы не простаивать в ожидании модерации первого.
        long base = user.getCompletedQuests() < QuestService.ONBOARDING_QUEST_THRESHOLD ? 2 : 1;
        // Лесенка слотов (2026-10-04): слот за EXC (48 ч) = на 1 больше базы, третий слот - только EGC Pass или «навсегда» за Stars.
        boolean boostActive = user.getQuestSlotExtraUntil() != null
                && LocalDateTime.now().isBefore(user.getQuestSlotExtraUntil());
        return boostActive ? Math.min(3, base + 1) : base;
    }

    @Transactional
    public void consumeInsurance(AppUser user) {
        user.setRetryInsuranceActive(false);
        appUserRepository.save(user);
    }

    // --- 3.3 Withdrawal limits ---

    public long getMonthlyLimit(long xp) {
        if (xp >= 75_000) return 150_000;
        if (xp >= 35_000) return 100_000;
        if (xp >= 15_000) return 80_000;
        if (xp >= 5_000)  return 50_000;
        if (xp >= 1_000)  return 25_000;
        return 10_000;
    }

    /** Лимит вывода/трат игрока: по XP, у владельца EGC Pass на PASS_WITHDRAWAL_LIMIT_BONUS_EXC больше, одинаково для любого ранга (решение владельца 25.10.2026).
     *  Было ×5 (с 23.10): по данным трёх первых подписчиков лишний вывод за месяц (~626 ₽ при фонде 36%) втрое превысил выручку подписки (~193 ₽), а принцип владельца -
     *  подписка должна окупать максимальный вывод, который открывает в этом же месяце. +10 000 EXC ≈ 36 ₽ при фонде 36% (1 EXC = 0,0036 ₽); при росте фонда
     *  цена прибавки растёт пропорционально (при 76% - уже 76 ₽): пересматривать при заметном росте курса. */
    public long getMonthlyLimit(AppUser user) {
        long base = getMonthlyLimit(user.getXp());
        if (!isEgcPassActive(user)) return base;
        long limit = base + PASS_WITHDRAWAL_LIMIT_BONUS_EXC;
        // Подписчики, оплатившие Pass до смены условий, сохраняют прежнее обещание (×5) до конца оплаченного срока; при продлении срок уходит за дату - действует новое правило
        LocalDateTime until = user.getEgcPassActiveUntil();
        if (until != null && until.isBefore(PASS_LEGACY_LIMIT_UNTIL)) {
            limit = Math.max(limit, base * PASS_LEGACY_LIMIT_MULTIPLIER);
        }
        return limit;
    }

    /** Прибавка к лимиту вывода/трат владельцу EGC Pass, EXC в месяц (любой ранг). */
    public static final long PASS_WITHDRAWAL_LIMIT_BONUS_EXC = 10_000;

    private void requireShopOpen() {
        if (shopClosureService.closed()) throw new IllegalArgumentException(ShopClosureService.MESSAGE);
    }
    /** Прежний множитель (до 25.10.2026) - только для подписок, истекающих раньше PASS_LEGACY_LIMIT_UNTIL. Чтобы отключить сразу, поставить дату в прошлом. */
    public static final int PASS_LEGACY_LIMIT_MULTIPLIER = 5;
    private static final LocalDateTime PASS_LEGACY_LIMIT_UNTIL = LocalDateTime.of(2026, 1, 1, 0, 0); // 06.11.2026 (решение владельца): прежний множитель x5 отключён у всех сразу (была 2026-11-24), у Pass единое правило: ранг + 10 000 EXC

    /** Остаток лимита = остаток месячного лимита + разовый партнёрский запас (см. AppUser.partnerWithdrawalAllowanceExc). */
    public long getRemainingWithdrawalLimit(AppUser user) {
        refreshWithdrawalMonthIfNeeded(user);
        long used = user.getMonthlyWithdrawnExc() + (sharedPoolActive() ? user.getMonthlyShopSpentExc() : 0);
        return Math.max(0, getMonthlyLimit(user) - used) + Math.max(0, user.getPartnerWithdrawalAllowanceExc());
    }

    /** Знаменатель «осталось из» на экранах вывода: при действующем разовом запасе остаток может быть больше месячного лимита - тогда показываем его же. */
    public long getMonthlyLimitShown(AppUser user) {
        return Math.max(getMonthlyLimit(user), getRemainingWithdrawalLimit(user));
    }

    /** Выдать разовый партнёрский запас вывода (admin: /otpbonus). Месячный счётчик не трогаем. */
    @Transactional
    public void grantPartnerWithdrawalAllowance(AppUser user, long amount) {
        user.setPartnerWithdrawalAllowanceExc(Math.max(0, user.getPartnerWithdrawalAllowanceExc()) + amount);
        appUserRepository.save(user);
    }

    /** Поднять разовый запас вывода до amount, если он меньше (не складывается: бонус «охоты за кодами» не копится от месяца к месяцу). */
    @Transactional
    public void ensurePartnerWithdrawalAllowance(AppUser user, long amount) {
        if (Math.max(0, user.getPartnerWithdrawalAllowanceExc()) >= amount) return;
        user.setPartnerWithdrawalAllowanceExc(amount);
        appUserRepository.save(user);
    }

    /** Вывод сначала тратит месячный лимит, а то, что сверх него, - разовый запас: счётчик месяца растёт на всю сумму, запас уменьшается на превышение. */
    @Transactional
    public void recordWithdrawal(AppUser user, long amount) {
        refreshWithdrawalMonthIfNeeded(user);
        if (amount > getRemainingWithdrawalLimit(user)) {
            throw new IllegalArgumentException("Превышен месячный лимит вывода.");
        }
        long limit = getMonthlyLimit(user);
        long before = user.getMonthlyWithdrawnExc();
        long shopShare = sharedPoolActive() ? user.getMonthlyShopSpentExc() : 0; // траты в магазине занимают тот же месячный лимит
        long extra = Math.max(0, before + shopShare + amount - limit) - Math.max(0, before + shopShare - limit);
        user.setMonthlyWithdrawnExc(before + amount);
        if (extra > 0) {
            user.setPartnerWithdrawalAllowanceExc(Math.max(0, user.getPartnerWithdrawalAllowanceExc() - extra));
        }
        appUserRepository.save(user);
    }

    @Transactional
    public void reverseWithdrawal(AppUser user, long amount) {
        refreshWithdrawalMonthIfNeeded(user);
        long limit = getMonthlyLimit(user);
        long before = user.getMonthlyWithdrawnExc();
        long after = Math.max(0, before - amount);
        long shopShare = sharedPoolActive() ? user.getMonthlyShopSpentExc() : 0;
        long extraBack = Math.max(0, before + shopShare - limit) - Math.max(0, after + shopShare - limit);
        user.setMonthlyWithdrawnExc(after);
        if (extraBack > 0) {
            user.setPartnerWithdrawalAllowanceExc(Math.max(0, user.getPartnerWithdrawalAllowanceExc()) + extraBack);
        }
        appUserRepository.save(user);
    }

    /** Лимит трат в магазине наград = множитель x месячный лимит вывода. Был x6 (05.11.2026), с 09.11.2026 x1 (решение владельца: магазин не должен давать вывести через товары больше, чем сам вывод), с 01.12.2026 общий пул с выводом. */
    public static final int SHOP_SPEND_LIMIT_MULTIPLIER = 1; // 09.11.2026 (владелец): был 6, магазин не должен выводить больше, чем вывод; с 01.12.2026 пул общий с выводом

    /** С этого месяца лимит вывода и трат в магазине - один общий пул (траты уменьшают остаток вывода и наоборот). До декабря 2026 пулы раздельные, чтобы
     *  игроки, уже потратившие в магазине в ноябре под прежним лимитом x6, не потеряли вывод до конца месяца. */
    private static final java.time.YearMonth SHARED_POOL_FROM = java.time.YearMonth.of(2026, 12);

    private boolean sharedPoolActive() {
        return !java.time.YearMonth.now().isBefore(SHARED_POOL_FROM);
    }

    /** Лимит по рангу и Pass БЕЗ прежнего множителя ×5 для подписок, оплаченных до 25.10.2026: для лимита трат в магазине берём его (владелец 06.11.2026: у Pass нет ×5). */
    public long getMonthlyLimitWithoutLegacy(AppUser user) {
        long base = getMonthlyLimit(user.getXp());
        return isEgcPassActive(user) ? base + PASS_WITHDRAWAL_LIMIT_BONUS_EXC : base;
    }

    public long getShopSpendLimit(AppUser user) {
        return getMonthlyLimitWithoutLegacy(user) * SHOP_SPEND_LIMIT_MULTIPLIER;
    }

    public long getRemainingShopLimit(AppUser user) {
        refreshWithdrawalMonthIfNeeded(user);
        long used = user.getMonthlyShopSpentExc() + (sharedPoolActive() ? user.getMonthlyWithdrawnExc() : 0);
        return Math.max(0, getShopSpendLimit(user) - used);
    }

    @Transactional
    public void recordShopSpend(AppUser user, long amount) {
        refreshWithdrawalMonthIfNeeded(user);
        if (amount > getRemainingShopLimit(user)) {
            throw new IllegalArgumentException("Превышен месячный лимит трат в магазине.");
        }
        user.setMonthlyShopSpentExc(user.getMonthlyShopSpentExc() + amount);
        appUserRepository.save(user);
    }

    @Transactional
    public void reverseShopSpend(AppUser user, long amount) {
        refreshWithdrawalMonthIfNeeded(user);
        user.setMonthlyShopSpentExc(Math.max(0, user.getMonthlyShopSpentExc() - amount));
        appUserRepository.save(user);
    }

    @Transactional
    public void resetWithdrawalLimit(AppUser user) {
        user.setMonthlyWithdrawnExc(0);
        appUserRepository.save(user);
    }

    private void refreshWithdrawalMonthIfNeeded(AppUser user) {
        YearMonth now = YearMonth.now();
        if (user.getWithdrawalYear() != now.getYear() || user.getWithdrawalMonth() != now.getMonthValue()) {
            user.setMonthlyWithdrawnExc(0);
            user.setMonthlyShopSpentExc(0);
            user.setWithdrawalMonth(now.getMonthValue());
            user.setWithdrawalYear(now.getYear());
            appUserRepository.save(user);
        }
    }

    /** Блокирует строку игрока и подтягивает в переданный объект актуальное состояние из БД (баланс, лимиты, активные предметы).
     *  Без этого покупка считает баланс от объекта, загруженного в начале обработки нажатия, и при параллельном начислении/списании
     *  (награда, бонус, мини-апп, двойной тап) затирает чужое изменение или проходит проверки дважды (жалоба игрока 2026-10-19: баланс после снятия кулдауна не сошёлся). */
    private void refreshLocked(AppUser user) {
        if (user.getId() == null) return;
        appUserRepository.findByIdForUpdate(user.getId())
                .ifPresent(fresh -> org.springframework.beans.BeanUtils.copyProperties(fresh, user));
    }

    private void deductCoins(AppUser user, long price) {
        deductCoins(user, price, "Покупка в магазине предметов");
    }

    // Мигрировано на единую точку creditExc() (ТЗ "Единая точка начисления EXC и XP", фаза 1,
    // 2026-10-01) - проверка баланса осталась здесь (бизнес-логика), само изменение coins и запись
    // в exc_transactions теперь одним вызовом вместо setCoins+save+log по отдельности.
    private void deductCoins(AppUser user, long price, String description) {
        // Купон из «Колеса за EXC» (13.11.2026): скидка на ближайшую покупку, использованный купон гасится вместе с покупкой (её же save(user) его сохранит)
        long pay = price;
        String desc = description;
        boolean couponUsed = user.getShopCouponPercent() > 0 && user.getShopCouponUntil() != null && LocalDateTime.now().isBefore(user.getShopCouponUntil());
        if (couponUsed) {
            pay = price - price * user.getShopCouponPercent() / 100;
            desc = description + " (купон −" + user.getShopCouponPercent() + "%)";
        }
        if (user.getCoins() < pay) {
            throw new IllegalArgumentException("Недостаточно EXC. Нужно " + pay + ", есть " + user.getCoins() + ".");
        }
        excTx.creditExc(user, -pay, ExcTransactionService.SINK, desc);
        if (couponUsed) {
            user.setShopCouponPercent(0);
            user.setShopCouponUntil(null);
            appUserRepository.save(user);
        }
    }

    private int getDailyCount(int count, LocalDate date) {
        return LocalDate.now().equals(date) ? count : 0;
    }

    // ── EXC Transfer ────────────────────────────────────────────

    public static final long TRANSFER_MIN    = 1_000;
    public static final long TRANSFER_MAX    = 10_000;
    public static final long TRANSFER_COMMISSION_MIN = 200;
    public static final double TRANSFER_COMMISSION_RATE = 0.10;

    /** Рассчитать комиссию для суммы перевода. */
    public long calcCommission(long amount) {
        return Math.max(Math.round(amount * TRANSFER_COMMISSION_RATE), TRANSFER_COMMISSION_MIN);
    }

    @Transactional
    public ru.gamebot.platform.domain.model.ExcTransfer executeTransfer(AppUser sender, AppUser receiver, long amount) {
        if (sender.getId().equals(receiver.getId())) {
            throw new IllegalArgumentException("Нельзя переводить EXC самому себе.");
        }
        if (amount < TRANSFER_MIN || amount > TRANSFER_MAX) {
            throw new IllegalArgumentException("Сумма перевода должна быть от " + TRANSFER_MIN + " до " + TRANSFER_MAX + " EXC.");
        }
        if (receiver.isFraudSuspect()) {
            throw new IllegalArgumentException("Перевод этому игроку недоступен.");
        }
        if (receiver.isBlocked()) {
            throw new IllegalArgumentException("Получатель заблокирован.");
        }

        // Дневной лимит: 1 перевод в сутки
        long todayCount = excTransferRepository.countBySenderAndCreatedAtAfter(sender, LocalDateTime.now().toLocalDate().atStartOfDay());
        if (todayCount >= 1) {
            throw new IllegalArgumentException("Лимит: не более 1 перевода в сутки. Попробуйте завтра.");
        }

        long commission = calcCommission(amount);
        long totalDebited = amount + commission;

        if (sender.getCoins() < totalDebited) {
            throw new IllegalArgumentException("Недостаточно EXC. Нужно " + totalDebited + " (перевод " + amount + " + комиссия " + commission + "), есть " + sender.getCoins() + ".");
        }

        // Списываем с отправителя
        sender.setCoins(sender.getCoins() - totalDebited);
        appUserRepository.save(sender);
        excTx.log(sender, -totalDebited, ExcTransactionService.TRANSFER,
                "Перевод → " + displayName(receiver) + " (" + amount + " EXC + " + commission + " комиссия)");

        // Зачисляем получателю
        receiver.setCoins(receiver.getCoins() + amount);
        appUserRepository.save(receiver);
        excTx.log(receiver, amount, ExcTransactionService.TRANSFER,
                "Перевод от " + displayName(sender));

        // Комиссия сгорает (не идёт в Payout Pool)

        ru.gamebot.platform.domain.model.ExcTransfer transfer = new ru.gamebot.platform.domain.model.ExcTransfer();
        transfer.setSender(sender);
        transfer.setReceiver(receiver);
        transfer.setAmount(amount);
        transfer.setCommission(commission);
        transfer.setTotalDebited(totalDebited);
        return excTransferRepository.save(transfer);
    }

    private String displayName(AppUser user) {
        if (user.getTelegramUsername() != null && !user.getTelegramUsername().isBlank()) {
            return "@" + user.getTelegramUsername();
        }
        return user.getTelegramFirstName() != null ? user.getTelegramFirstName() : "ID" + user.getTelegramId();
    }
}
