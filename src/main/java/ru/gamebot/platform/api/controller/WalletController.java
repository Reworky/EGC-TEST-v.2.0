package ru.gamebot.platform.api.controller;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.format.DateTimeFormatter;
import java.util.List;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.gamebot.platform.api.dto.DailyBonusResponseDto;
import ru.gamebot.platform.api.dto.ShopActionResponseDto;
import ru.gamebot.platform.api.dto.TonQuoteDto;
import ru.gamebot.platform.api.dto.WalletDto;
import ru.gamebot.platform.api.dto.WithdrawalRequestDto;
import ru.gamebot.platform.bot.GamePlatformBot;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.model.RewardRequest;
import ru.gamebot.platform.domain.repository.AppUserRepository;
import ru.gamebot.platform.service.ExchangeRateService;
import ru.gamebot.platform.service.HealthRatioService;
import ru.gamebot.platform.service.RewardService;
import ru.gamebot.platform.service.SinkShopService;
import ru.gamebot.platform.service.UserService;

@lombok.extern.slf4j.Slf4j
@RestController
@RequestMapping("/api/wallet")
@RequiredArgsConstructor
public class WalletController {

    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm");
    private static final long MIN_WITHDRAWAL = 5_000;

    private final AppUserRepository appUserRepository;
    private final UserService userService;
    private final SinkShopService sinkShopService;
    private final HealthRatioService healthRatioService;
    private final ExchangeRateService exchangeRateService;
    private final RewardService rewardService;
    private final ru.gamebot.platform.service.DailyCodeGateService dailyCodeGate;
    private final GamePlatformBot gamePlatformBot;
    private final ru.gamebot.platform.service.SponsorBalanceService sponsorBalanceService;
    private final ru.gamebot.platform.service.QuestService questService;
    private final ru.gamebot.platform.service.SponsoredQuestsService sponsoredQuestsService;
    private final ru.gamebot.platform.service.PartnerHoldService partnerHoldService;
    private final ru.gamebot.platform.service.WithdrawBudgetService withdrawBudgetService;
    private final ru.gamebot.platform.service.ExcTransactionService excTransactionService;

    private java.util.List<WalletDto.RubSoon> safeRubSoon(AppUser user) {
        try {
            if (!sponsorBalanceService.enabled()) return java.util.List.of();
            return partnerHoldService.held(user.getTelegramId()).stream()
                    .map(h -> new WalletDto.RubSoon(h.getTitle() != null && !h.getTitle().isBlank() ? h.getTitle() : "Партнёрский квест", h.getAmountUnits()))
                    .toList();
        } catch (Exception e) {
            return java.util.List.of();
        }
    }

    private long safeRubEarnedTotal(AppUser user) {
        try {
            return sponsorBalanceService.enabled() ? Math.max(0, excTransactionService.sumSponsorEarnedTotal(user)) : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    private long safePendingClubExcash(AppUser user) {
        try {
            return sponsorBalanceService.enabled() ? sponsoredQuestsService.inProcessingUnits(user) : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    @Data
    public static class WithdrawRubRequest {
        private long amount;
        private String requisites;
        /** Вывод со спонсорского баланса (18.11.2026): курс 100%, без месячного лимита. */
        private boolean sponsor;
    }

    @Data
    public static class ConvertRequest {
        private long amount;
    }

    @Data
    public static class WithdrawTonRequest {
        private long amount;
        private String walletAddress;
        private boolean sponsor;
    }

    @Data
    public static class ConfirmPhoneRequest {
        private String phone;
    }

    @GetMapping
    public ResponseEntity<WalletDto> wallet(@AuthenticationPrincipal Long telegramId) {
        AppUser user = appUserRepository.findByTelegramId(telegramId).orElse(null);
        if (user == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        int ratioPercent = (int) Math.round(healthRatioService.getCurrentRatio() * 100);
        // При включённых уровнях вывода отдельно отдаём курс вывода игрока для его баланса (100% у партнёра и до 10 000 EXC за всё время, дальше сниженный)
        Integer withdrawalRatioPercent = gamePlatformBot.withdrawalTiersEnabled()
                ? Integer.valueOf((int) Math.round(gamePlatformBot.withdrawalRatioFor(user, Math.max(1, user.getCoins()), false) * 100))
                : null;
        boolean bonusAvailable = userService.isDailyBonusAvailable(user);
        // Пока бонус не забран - сумма СЕГОДНЯШНЕГО бонуса; после - завтрашнего (серия + 1)
        long nextDailyBonus = bonusAvailable ? userService.previewDailyBonusExc(user) : UserService.dailyBonusFor(user.getStreakDays() + 1);
        // Как в боте (sendDailyBonus): снимок прерванной серии делаем ДО показа бонуса, иначе первый же
        // claimDailyBonus обнулит серию, не оставив шанса её восстановить.
        int restorableDays = 0;
        int restorePrice = 0;
        if (bonusAvailable) {
            userService.captureStreakBreakIfNeeded(user);
            if (userService.hasRestorableStreak(user)) {
                restorableDays = userService.restorableStreakDays(user);
                restorePrice = gamePlatformBot.streakRestorePriceStars(restorableDays);
            }
        }
        RewardService.WithdrawalProgress withdrawalProgress = rewardService.withdrawalProgress(user);
        return ResponseEntity.ok(WalletDto.builder()
                .coins(user.getCoins())
                .sponsorCoins(user.getSponsorCoins())
                .sponsorPendingExcash(safePendingClubExcash(user))
                .sponsorBalanceEnabled(sponsorBalanceService.enabled())
                .sponsorApi(1)
                .excConvert(gamePlatformBot.excConvertMode())
                .partnerGateClosed(gamePlatformBot.partnerGateClosedFor(user))
                .partnerQuestsDone(gamePlatformBot.partnerQuestsDoneFor(user))
                .partnerQuestsRequired(gamePlatformBot.partnerQuestsRequired())
                .rubSoon(safeRubSoon(user))
                .rubEarnedTotal(safeRubEarnedTotal(user))
                .excBonusPercent(userService.getExcBonusPercent(user.getXp()))
                .tickets(user.getTickets())
                .xp(user.getXp())
                .weeklyXp(user.getWeeklyXp())
                .healthRatioPercent(ratioPercent)
                .withdrawalRatioPercent(withdrawalRatioPercent)
                .partnerCompare(gamePlatformBot.partnerCompareShownFor(user))
                .sponsoredPrizeRub(gamePlatformBot.sponsoredPrizeForWithdrawal(user))
                .monthlyWithdrawalLimit(sinkShopService.getMonthlyLimit(user))
                .remainingWithdrawalLimit(gamePlatformBot.convertCap(user))
                .cardLock(withdrawBudgetService.lockOn())
                .withdrawBudgetRub(withdrawBudgetService.budgetUnits(user.getId()) / 100)
                .cards(myCards(user))
                .dailyBonusAvailable(bonusAvailable)
                .streakDays(user.getStreakDays())
                .nextDailyBonusExc(nextDailyBonus)
                .chestAvailable(userService.isChestAvailable(user))
                .egcPass(userService.isEgcPassActive(user))
                .fixedRubBalance(user.getFixedRubBalance())
                .phoneConfirmed(user.isPhoneTelegramVerified())
                .phoneReconfirm(ru.gamebot.platform.service.RewardService.needsPhoneReconfirm(user))
                .restorableStreakDays(restorableDays)
                .streakRestorePriceStars(restorePrice)
                .streakAdRestoreAvailable(bonusAvailable && userService.canRestoreStreakByAd(user))
                .withdrawalQuestsLeft(withdrawalProgress.questsLeft())
                .withdrawalDaysLeft(withdrawalProgress.daysLeft())
                .withdrawalHoursLeft(withdrawalProgress.hoursLeft())
                .withdrawalCodesNeed(dailyCodeGate.required())
                .withdrawalCodesHave((int) dailyCodeGate.codesInWindow(user.getId()))
                .build());
    }

    /** Восстановление прерванной серии за просмотр рекламы: после того как AdsGram подтвердил просмотр (постбек выставил право),
     *  возвращает серию и начисляет бонус за сегодня. Пока просмотр не подтверждён - success=false, мини-апп повторяет запрос. */
    @PostMapping("/streak/restore-ad")
    public ResponseEntity<DailyBonusResponseDto> restoreStreakByAd(@AuthenticationPrincipal Long telegramId) {
        AppUser user = appUserRepository.findByTelegramId(telegramId).orElse(null);
        if (user == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        UserService.DailyBonusResult result = userService.restoreStreakByAd(user);
        if (result == null) {
            return ResponseEntity.ok(DailyBonusResponseDto.builder()
                    .success(false)
                    .message("Просмотр ещё не подтверждён. Если реклама уже закончилась, подождите несколько секунд.")
                    .newBalance(user.getCoins())
                    .build());
        }
        return ResponseEntity.ok(DailyBonusResponseDto.builder()
                .success(true)
                .message("Серия восстановлена!")
                .totalExc(result.totalExc())
                .dailyExc(result.dailyExc())
                .milestoneExc(result.milestoneExc())
                .xpBonus(result.xpBonus())
                .streakDays(result.streakDays())
                .milestoneText(result.milestoneText())
                .newBalance(user.getCoins())
                .build());
    }

    /** reset=true — «Начать заново» после предложения восстановить серию (бот: "streak:reset"). */
    @PostMapping("/daily-bonus")
    public ResponseEntity<DailyBonusResponseDto> claimDailyBonus(
            @AuthenticationPrincipal Long telegramId,
            @RequestParam(defaultValue = "false") boolean reset) {
        AppUser user = appUserRepository.findByTelegramId(telegramId).orElse(null);
        if (user == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        if (!reset && userService.isDailyBonusAvailable(user)) {
            userService.captureStreakBreakIfNeeded(user);
            if (userService.hasRestorableStreak(user)) {
                int lost = userService.restorableStreakDays(user);
                return ResponseEntity.ok(DailyBonusResponseDto.builder()
                        .success(false)
                        .restoreOffered(true)
                        .lostStreakDays(lost)
                        .restorePriceStars(gamePlatformBot.streakRestorePriceStars(lost))
                        .message("Серия входов прервалась. Можно восстановить её за Stars или начать заново.")
                        .newBalance(user.getCoins())
                        .build());
            }
        }
        UserService.DailyBonusResult result = userService.claimDailyBonus(user);
        if (result == null) {
            return ResponseEntity.ok(DailyBonusResponseDto.builder()
                    .success(false)
                    .message("Бонус уже получен сегодня.")
                    .newBalance(user.getCoins())
                    .build());
        }
        return ResponseEntity.ok(DailyBonusResponseDto.builder()
                .success(true)
                .message(result.milestoneText() != null ? result.milestoneText() : "Ежедневный бонус получен!")
                .totalExc(result.totalExc())
                .dailyExc(result.dailyExc())
                .milestoneExc(result.milestoneExc())
                .xpBonus(result.xpBonus())
                .streakDays(result.streakDays())
                .milestoneText(result.milestoneText())
                .newBalance(user.getCoins())
                .build());
    }

    @PostMapping("/chest")
    public ResponseEntity<ru.gamebot.platform.api.dto.ChestResponseDto> openChest(@AuthenticationPrincipal Long telegramId) {
        AppUser user = appUserRepository.findByTelegramId(telegramId).orElse(null);
        if (user == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        UserService.ChestResult result = userService.openChest(user);
        if (result == null) {
            return ResponseEntity.ok(ru.gamebot.platform.api.dto.ChestResponseDto.builder()
                    .success(false)
                    .message("Сундук уже открыт сегодня.")
                    .newBalance(user.getCoins())
                    .build());
        }
        return ResponseEntity.ok(ru.gamebot.platform.api.dto.ChestResponseDto.builder()
                .success(true)
                .message(result.prizeLabel())
                .prizeLabel(result.prizeLabel())
                .exc(result.exc())
                .tickets(result.tickets())
                .newBalance(user.getCoins())
                .build());
    }

    @GetMapping("/ton-quote")
    public ResponseEntity<TonQuoteDto> tonQuote(@RequestParam long amount, @RequestParam(defaultValue = "false") boolean sponsor,
                                                @AuthenticationPrincipal Long telegramId) {
        AppUser user = appUserRepository.findByTelegramId(telegramId).orElse(null);
        if (user == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        long rubles = sponsor ? Math.round(amount / 100.0) : resolveRubValue(user, amount).rubles();
        BigDecimal rublesDecimal = BigDecimal.valueOf(rubles);
        BigDecimal tonRate = exchangeRateService.getTonRubRate();
        BigDecimal tonAmount = exchangeRateService.rubToTon(rublesDecimal);
        return ResponseEntity.ok(TonQuoteDto.builder()
                .rubles(rubles)
                .tonAmount(tonAmount.toPlainString())
                .tonRate(tonRate.setScale(2, RoundingMode.HALF_DOWN).toPlainString())
                .usingFallback(exchangeRateService.isUsingFallback())
                .build());
    }

    /** Обмен EXC на рубли (13.12.2026): вместо вывода токенов. Курс и месячный лимит ранга те же, что были у вывода. */
    @PostMapping("/convert")
    public ResponseEntity<ShopActionResponseDto> convert(
            @AuthenticationPrincipal Long telegramId, @RequestBody ConvertRequest body) {
        AppUser user = appUserRepository.findByTelegramId(telegramId).orElse(null);
        if (user == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        if (!gamePlatformBot.excConvertMode()) {
            return errorResponse("Обмен сейчас недоступен.");
        }
        String gate = gamePlatformBot.convertGateBlock(user, body.getAmount());
        if (gate != null) {
            return errorResponse(gate);
        }
        try {
            long units = rewardService.convertExcToRubles(user, body.getAmount(), gamePlatformBot.withdrawalRatioFor(user, body.getAmount(), false));
            return ResponseEntity.ok(ShopActionResponseDto.builder().success(true)
                    .message("Обмен выполнен: +" + ru.gamebot.platform.service.RubleText.rub(units)).build());
        } catch (IllegalArgumentException e) {
            return errorResponse(e.getMessage());
        } catch (Exception e) {
            log.error("EXC convert failed for user {}", telegramId, e);
            return errorResponse("Не вышло, попробуйте позже.");
        }
    }

    @PostMapping("/withdraw/rub")
    public ResponseEntity<ShopActionResponseDto> withdrawRub(
            @AuthenticationPrincipal Long telegramId, @RequestBody WithdrawRubRequest body) {
        AppUser user = appUserRepository.findByTelegramId(telegramId).orElse(null);
        if (user == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        if (!body.isSponsor() && gamePlatformBot.excConvertMode()) {
            return errorResponse("Вывод EXC заменён обменом на рубли: обменяйте EXC и выводите рубли.");
        }
        if (body.isSponsor()) {
            // 06.12.2026 (владелец): рубли без телефона, возраста и лимита «1 в сутки»; остаются минимум и подписка на канал
            if (!gamePlatformBot.isActivelySubscribedFresh(user)) {
                return errorResponse("Чтобы вывести рубли, подпишитесь на канал клуба.");
            }
        } else if (!ru.gamebot.platform.service.RewardService.hasPhoneCountry(user) || user.getAge() == null) {
            return errorResponse("Для вывода нужны страна и возраст: подтвердите номер телефона (по нему определяется страна) и укажите возраст в профиле.");
        }
        String requisites = body.getRequisites() != null ? body.getRequisites().trim() : "";
        if (requisites.length() < 6) {
            return errorResponse("Реквизиты слишком короткие. Укажите банк и номер телефона.");
        }
        ShopActionResponseDto validation = validateAmount(user, body.getAmount(), body.isSponsor());
        if (validation != null) return ResponseEntity.ok(validation);
        if (!body.isSponsor() && gamePlatformBot.rubDestinationBlocked(user, body.getAmount(), requisites)) {
            return errorResponse("Вы уже вывели максимум, доступный без карты (10 000 EXC). Дальше вывод на карту банка-партнёра, оформленную по нашей ссылке (после выплаты банка и разового вывода откроется любая карта): откройте «Вывод EXC» в боте.");
        }
        if (!body.isSponsor() && rewardService.hasWithdrawalTodayOrPending(user)) {
            return errorResponse("Лимит: 1 заявка на вывод в сутки. Следующую можно создать через 24 часа после предыдущей.");
        }
        RubResolution resolution = body.isSponsor() ? new RubResolution(Math.round(body.getAmount() / 100.0), 0) : resolveRubValue(user, body.getAmount());
        long rubles = resolution.rubles();
        try {
            RewardRequest req = rewardService.createWithdrawalRequestWithDetails(user, body.getAmount(), rubles, resolution.fixedRubUsed(), requisites, body.isSponsor());
            gamePlatformBot.notifyAdminsAboutWithdrawal(user, req);
            return ResponseEntity.ok(ShopActionResponseDto.builder()
                    .success(true)
                    .message("Заявка на вывод В-" + (req.getDisplayId() != null ? req.getDisplayId() : req.getId())
                            + " принята! " + (body.isSponsor() ? "Рубли" : body.getAmount() + " EXC") + " → ~" + req.getFixedRubValue() + " ₽"
                            + (req.getBonusAmountRub() > 0 ? " (с бонусом курса дня +" + req.getBonusPercent() + "%: +" + req.getBonusAmountRub() + " ₽)" : "")
                            + ". Администратор обработает в течение 24 часов."
                            + rewardService.withdrawalPriorityNote(user))
                    .build());
        } catch (IllegalArgumentException e) {
            return errorResponse(e.getMessage());
        }
    }

    @PostMapping("/withdraw/ton")
    public ResponseEntity<ShopActionResponseDto> withdrawTon(
            @AuthenticationPrincipal Long telegramId, @RequestBody WithdrawTonRequest body) {
        AppUser user = appUserRepository.findByTelegramId(telegramId).orElse(null);
        if (user == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        if (!body.isSponsor() && gamePlatformBot.excConvertMode()) {
            return errorResponse("Вывод EXC заменён обменом на рубли: обменяйте EXC и выводите рубли.");
        }
        if (body.isSponsor()) {
            // 06.12.2026 (владелец): рубли без телефона, возраста и лимита «1 в сутки»; остаются минимум и подписка на канал
            if (!gamePlatformBot.isActivelySubscribedFresh(user)) {
                return errorResponse("Чтобы вывести рубли, подпишитесь на канал клуба.");
            }
        } else if (!ru.gamebot.platform.service.RewardService.hasPhoneCountry(user) || user.getAge() == null) {
            return errorResponse("Для вывода нужны страна и возраст: подтвердите номер телефона (по нему определяется страна) и укажите возраст в профиле.");
        }
        String wallet = body.getWalletAddress() != null ? body.getWalletAddress().trim() : "";
        if (wallet.length() < 20 || wallet.contains(" ")) {
            return errorResponse("Некорректный адрес кошелька. Адрес TON должен начинаться с UQ... или EQ... и содержать 48 символов.");
        }
        ShopActionResponseDto validation = validateAmount(user, body.getAmount(), body.isSponsor());
        if (validation != null) return ResponseEntity.ok(validation);
        if (!body.isSponsor() && gamePlatformBot.cryptoPionexRequired(user, body.getAmount())) {
            return errorResponse("Сверх первых 10 000 EXC вывод в крипте идёт только на биржу Pionex для наших рефералов: откройте «Вывод EXC» в боте.");
        }
        if (!body.isSponsor() && rewardService.hasWithdrawalTodayOrPending(user)) {
            return errorResponse("Лимит: 1 заявка на вывод в сутки. Следующую можно создать через 24 часа после предыдущей.");
        }
        RubResolution resolution = body.isSponsor() ? new RubResolution(Math.round(body.getAmount() / 100.0), 0) : resolveRubValue(user, body.getAmount());
        long rubles = resolution.rubles();
        try {
            RewardRequest req = rewardService.createTonWithdrawalRequest(user, body.getAmount(), rubles, resolution.fixedRubUsed(), wallet, body.isSponsor());
            gamePlatformBot.notifyAdminsAboutWithdrawal(user, req);
            long finalRubles = req.getFixedRubValue() != null ? req.getFixedRubValue() : rubles;
            BigDecimal tonAmount = exchangeRateService.rubToTon(BigDecimal.valueOf(finalRubles));
            return ResponseEntity.ok(ShopActionResponseDto.builder()
                    .success(true)
                    .message("Заявка на вывод В-" + (req.getDisplayId() != null ? req.getDisplayId() : req.getId())
                            + " принята! " + (body.isSponsor() ? "Рубли" : body.getAmount() + " EXC") + " → ~" + finalRubles + " ₽"
                            + (req.getBonusAmountRub() > 0 ? " (с бонусом курса дня +" + req.getBonusPercent() + "%: +" + req.getBonusAmountRub() + " ₽)" : "")
                            + " → ~" + tonAmount + " GRAM. Администратор обработает в течение 24 часов."
                            + rewardService.withdrawalPriorityNote(user))
                    .build());
        } catch (IllegalArgumentException e) {
            return errorResponse(e.getMessage());
        }
    }

    @PostMapping("/phone")
    public ResponseEntity<ShopActionResponseDto> confirmPhone(
            @AuthenticationPrincipal Long telegramId, @RequestBody ConfirmPhoneRequest body) {
        AppUser user = appUserRepository.findByTelegramId(telegramId).orElse(null);
        if (user == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        // 08.11.2026 (решение владельца): телефон берём ТОЛЬКО из Telegram, введённый или присланный через API вручную не принимаем.
        // Мини-апп просит контакт через Telegram.WebApp.requestContact, Telegram присылает его боту, а бот сохраняет номер только если контакт
        // игрока свой (handlePhoneShare). Здесь лишь сообщаем, дошёл ли номер до бота.
        if (user.isPhoneTelegramVerified()) {
            return ResponseEntity.ok(ShopActionResponseDto.builder().success(true).message("Телефон подтверждён.").build());
        }
        return ResponseEntity.ok(ShopActionResponseDto.builder().success(false)
                .message("Номер пока не получен от Telegram. Нажмите «Подтвердить номер» и разрешите поделиться контактом.").build());
    }

    @GetMapping("/withdrawals")
    public ResponseEntity<List<WithdrawalRequestDto>> withdrawals(@AuthenticationPrincipal Long telegramId) {
        AppUser user = appUserRepository.findByTelegramId(telegramId).orElse(null);
        if (user == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        List<WithdrawalRequestDto> result = rewardService.findUserRequests(user).stream()
                .filter(r -> "Вывод".equals(r.getRewardItem().getCategory()))
                .map(this::toWithdrawalDto)
                .toList();
        return ResponseEntity.ok(result);
    }

    private WithdrawalRequestDto toWithdrawalDto(RewardRequest r) {
        String payoutDetails = r.getPayoutDetails();
        boolean isStars = "telegram_stars".equals(r.getRewardItem().getPurchaseGroup());
        boolean isCrypto = !isStars && payoutDetails != null && (payoutDetails.startsWith("TON") || payoutDetails.startsWith("USDT"));
        String method = isStars ? "Telegram Stars" : isCrypto ? (payoutDetails.startsWith("USDT") ? "USDT · TON" : "GRAM (TON)") : "Рубли";
        String details = payoutDetails;
        if (isStars && payoutDetails != null) {
            details = "@" + payoutDetails.trim().replaceFirst("^@", "");
        } else if (isCrypto && payoutDetails != null) {
            String[] parts = payoutDetails.split(":");
            details = parts.length > 1 ? parts[1] : payoutDetails;
        }
        return WithdrawalRequestDto.builder()
                .id(r.getId())
                .displayId(r.getDisplayId() != null ? r.getDisplayId() : r.getId())
                .amountExc(rewardService.actualPaidPrice(r))
                .rubles(r.getFixedRubValue())
                .status(r.getStatus().name())
                .adminComment(r.getAdminComment())
                .createdAt(r.getCreatedAt() != null ? r.getCreatedAt().format(FMT) : null)
                .method(method)
                .details(details)
                .fromSponsor(r.isFromSponsor())
                .build();
    }

    /** Возвращает ответ с ошибкой, если сумма не проходит проверки, иначе null. */
    private ShopActionResponseDto validateAmount(AppUser user, long amount) {
        return validateAmount(user, amount, false);
    }

    private ShopActionResponseDto validateAmount(AppUser user, long amount, boolean sponsor) {
        if (amount < MIN_WITHDRAWAL) {
            return ShopActionResponseDto.builder().success(false)
                    .message(sponsor ? "Минимум для вывода: 50 ₽." : "Минимальная сумма вывода — 5 000 EXC.").build();
        }
        if (sponsor) {
            if (!sponsorBalanceService.enabled()) {
                return ShopActionResponseDto.builder().success(false).message("Вывод рублей сейчас недоступен.").build();
            }
            if (amount % RewardService.UNITS_PER_RUB != 0) {
                return ShopActionResponseDto.builder().success(false).message(RewardService.WHOLE_RUBLES_ONLY).build();
            }
            if (amount > user.getSponsorCoins()) {
                return ShopActionResponseDto.builder().success(false)
                        .message("Недостаточно баланса.").build();
            }
            return null; // лимитов нет
        }
        long remaining = sinkShopService.getRemainingWithdrawalLimit(user);
        if (amount > remaining) {
            return ShopActionResponseDto.builder().success(false)
                    .message("Превышен месячный лимит. Доступно: " + remaining + " EXC.").build();
        }
        if (amount > user.getCoins()) {
            return ShopActionResponseDto.builder().success(false)
                    .message("Недостаточно EXC. Баланс: " + user.getCoins() + " EXC.").build();
        }
        return null;
    }

    private ResponseEntity<ShopActionResponseDto> errorResponse(String message) {
        return ResponseEntity.ok(ShopActionResponseDto.builder().success(false).message(message).build());
    }

    private record RubResolution(long rubles, long fixedRubUsed) {}

    private RubResolution resolveRubValue(AppUser user, long excAmount) {
        double ratio = gamePlatformBot.withdrawalRatioFor(user, excAmount, false);
        long hrRub = Math.round(excAmount * ratio / 100.0);
        return new RubResolution(hrRub, 0);
    }

    /** «Мои карты» для мини-аппа: заявки на карты банков (только при замке вывода), подтверждённые первыми. */
    private java.util.List<java.util.Map<String, Object>> myCards(AppUser user) {
        java.util.List<java.util.Map<String, Object>> out = new java.util.ArrayList<>();
        try {
            if (!withdrawBudgetService.lockOn()) return out;
            java.time.format.DateTimeFormatter df = java.time.format.DateTimeFormatter.ofPattern("dd.MM");
            for (ru.gamebot.platform.service.PartnerMission pm : ru.gamebot.platform.service.PartnerMissions.ALL) {
                long rub = withdrawBudgetService.missionBudgetRub(pm);
                if (rub <= 0) continue; // 21.12.2026: любая карта с бюджетом, не только ОТП (как в боте)
                var app = questService.bankApplication(user, pm);
                if (app.status().isEmpty()) continue;
                java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
                m.put("key", pm.key());
                m.put("label", pm.listLabel() == null ? pm.key() : pm.listLabel());
                m.put("status", app.status());
                m.put("rub", rub);
                m.put("since", app.since() == null ? "" : app.since().format(df));
                out.add(m);
            }
            java.util.List<String> order = java.util.List.of("PAID", "ORDERED", "DRAFT", "DECLINED");
            out.sort(java.util.Comparator.comparingInt(m -> order.indexOf((String) m.get("status"))));
        } catch (Exception e) {
            log.warn("myCards failed for {}", user.getTelegramId(), e);
        }
        return out;
    }
}
