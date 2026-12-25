package ru.gamebot.platform.api.controller;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.gamebot.platform.api.dto.ShopActionResponseDto;
import ru.gamebot.platform.bot.GamePlatformBot;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.model.RewardItem;
import ru.gamebot.platform.domain.model.RewardRequest;
import ru.gamebot.platform.domain.repository.AppUserRepository;
import ru.gamebot.platform.service.MainCurrency;
import ru.gamebot.platform.service.RewardService;
import ru.gamebot.platform.service.RubleText;
import ru.gamebot.platform.service.WithdrawBudgetService;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Вывод по схеме «лимит вывода» для сайта: те же правила и те же методы, что у бота (балансы, обмен EXC, смена валюты, заявки).
 *  Рубли на карту выводятся прежним POST /api/wallet/withdraw/rub с sponsor=true. */
@Slf4j
@RestController
@RequestMapping("/api/wallet/farm")
@RequiredArgsConstructor
public class FarmWalletController {

    private final AppUserRepository appUserRepository;
    private final RewardService rewardService;
    private final WithdrawBudgetService withdrawBudgetService;
    private final GamePlatformBot gamePlatformBot;

    public record ConvertRequest(String currency, long amount, long quotedUnits) {}
    public record SwitchRequest(String currency) {}
    public record GramRequest(String amount, String walletAddress) {}
    public record StarsRequest(long itemId, String username) {}

    @GetMapping
    public ResponseEntity<Map<String, Object>> state(@AuthenticationPrincipal Long telegramId) {
        AppUser user = find(telegramId);
        if (user == null) return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        Map<String, Object> out = new LinkedHashMap<>();
        boolean on = withdrawBudgetService.lockOn();
        out.put("enabled", on);
        if (!on) return ResponseEntity.ok(out);
        long budget = withdrawBudgetService.budgetUnits(user.getId());
        long rub = Math.max(0, user.getSponsorCoins());
        BigDecimal rate = null;
        try {
            rate = rewardService.liveGramRate();
        } catch (IllegalArgumentException e) {
            log.debug("GRAM rate unavailable: {}", e.getMessage());
        }
        out.put("exc", Math.max(0, user.getCoins()));
        out.put("rubUnits", rub);
        out.put("gramUnits", user.getGramUnits());
        out.put("stars", user.getStarsBalance());
        out.put("held", MainCurrency.held(user.getSponsorCoins(), user.getGramUnits(), user.getStarsBalance()));
        out.put("budgetUnits", budget);
        out.put("gramRate", rate);
        out.put("switchWaitDays", rewardService.currencySwitchWaitDays(user.getTelegramId()));
        out.put("minExc", RewardService.MIN_CONVERT_EXC);
        out.put("excPerStar", RewardService.EXC_PER_STAR);
        out.put("minWithdrawUnits", RewardService.MIN_WITHDRAWAL_EXC);
        long canRub = Math.min(rub - rub % RewardService.UNITS_PER_RUB, budget - budget % RewardService.UNITS_PER_RUB);
        out.put("canRubUnits", Math.max(0, canRub));
        out.put("canGramUnits", rate == null ? 0 : RewardService.withdrawableGram(user.getGramUnits(), budget, rate));
        out.put("canStars", Math.max(0, Math.min(user.getStarsBalance(), gamePlatformBot.starsLimit(user))));
        out.put("block", rewardService.rubPayoutBlock(user));
        List<Map<String, Object>> packages = new ArrayList<>();
        for (RewardItem item : gamePlatformBot.starsPackages()) {
            packages.add(Map.of("id", item.getId(), "stars", RewardService.starsInPackage(item)));
        }
        out.put("starsPackages", packages);
        Map<String, Object> preview = new LinkedHashMap<>();
        for (String target : List.of("rub", "gram", "stars")) {
            try {
                preview.put(target, rewardService.currencySwitchPreview(user, target));
            } catch (Exception e) {
                log.debug("Switch preview {} unavailable: {}", target, e.getMessage());
            }
        }
        out.put("switchPreview", preview);
        return ResponseEntity.ok(out);
    }

    @PostMapping("/convert")
    public ResponseEntity<ShopActionResponseDto> convert(@AuthenticationPrincipal Long telegramId, @RequestBody ConvertRequest body) {
        AppUser user = find(telegramId);
        if (user == null) return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        if (!withdrawBudgetService.lockOn() || !gamePlatformBot.excConvertMode()) return fail("Обмен сейчас недоступен.");
        try {
            String currency = body.currency() == null ? "" : body.currency();
            long amount = body.amount();
            switch (currency) {
                case "rub" -> {
                    amount -= amount % 100; // рубли целые, остаток меньше 100 EXC не списываем (как в боте)
                    String gate = gamePlatformBot.convertGateBlock(user, amount);
                    if (gate != null) return fail(gate);
                    long units = rewardService.convertExcToRubles(user, amount, gamePlatformBot.withdrawalRatioFor(user, amount, false));
                    return ok("Обмен выполнен: +" + RubleText.rub(units));
                }
                case "gram" -> {
                    BigDecimal rate = rewardService.liveGramRate();
                    long units = RewardService.gramUnitsForExc(amount, rate);
                    if (Math.abs(units - body.quotedUnits()) * 100 > body.quotedUnits()) return fail("Курс GRAM изменился, проверь сумму ещё раз.");
                    long got = rewardService.convertExcToGram(user, amount, rate);
                    return ok("Обмен выполнен: +" + RewardService.gramText(got) + " GRAM");
                }
                case "stars" -> {
                    long stars = rewardService.convertExcToStars(user, amount);
                    return ok("Обмен выполнен: +" + stars + " звёзд");
                }
                default -> {
                    return fail("Выбери валюту.");
                }
            }
        } catch (IllegalArgumentException e) {
            return fail(e.getMessage());
        } catch (Exception e) {
            return crash("обмена EXC (" + body.currency() + ")", telegramId, e);
        }
    }

    @PostMapping("/switch")
    public ResponseEntity<ShopActionResponseDto> switchCurrency(@AuthenticationPrincipal Long telegramId, @RequestBody SwitchRequest body) {
        AppUser user = find(telegramId);
        if (user == null) return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        String target = body.currency();
        if (target == null || !List.of("rub", "gram", "stars").contains(target)) return fail("Выбери валюту.");
        try {
            rewardService.switchCurrency(user, target);
            return ok("Готово, твоя валюта: " + MainCurrency.name(target));
        } catch (IllegalArgumentException e) {
            return fail(e.getMessage());
        } catch (Exception e) {
            return crash("смены валюты", telegramId, e);
        }
    }

    @PostMapping("/withdraw/gram")
    public ResponseEntity<ShopActionResponseDto> withdrawGram(@AuthenticationPrincipal Long telegramId, @RequestBody GramRequest body) {
        AppUser user = find(telegramId);
        if (user == null) return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        String wallet = body.walletAddress() == null ? "" : body.walletAddress().trim();
        if (wallet.length() < 20 || wallet.contains(" ") || wallet.contains(":")) {
            return fail("Некорректный адрес кошелька. Адрес начинается с UQ или EQ, в нём 48 символов.");
        }
        long units;
        try {
            units = new BigDecimal(String.valueOf(body.amount()).trim().replace(',', '.'))
                    .setScale(2, RoundingMode.DOWN).movePointRight(4).longValueExact();
        } catch (NumberFormatException | ArithmeticException e) {
            return fail("Напиши сумму числом, например 0,50.");
        }
        try {
            RewardRequest req = rewardService.createGramWithdrawalRequest(user, units, wallet);
            return accepted(user, req, RewardService.gramText(units) + " GRAM. Комиссия сети вычитается из суммы.");
        } catch (IllegalArgumentException e) {
            return fail(e.getMessage());
        } catch (Exception e) {
            return crash("заявки на вывод GRAM", telegramId, e);
        }
    }

    @PostMapping("/withdraw/stars")
    public ResponseEntity<ShopActionResponseDto> withdrawStars(@AuthenticationPrincipal Long telegramId, @RequestBody StarsRequest body) {
        AppUser user = find(telegramId);
        if (user == null) return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        String name = body.username() == null ? "" : body.username().trim().replaceFirst("^@", "").replaceFirst("^https?://t\\.me/", "");
        if (!name.matches("[A-Za-z][A-Za-z0-9_]{4,31}")) return fail("Это не похоже на @username. Например: @egc_player");
        try {
            RewardItem item = gamePlatformBot.starsPackages().stream().filter(i -> i.getId() == body.itemId()).findFirst().orElse(null);
            if (item == null) return fail("Такого пакета нет.");
            String block = gamePlatformBot.starsPackageBlock(user, item);
            if (block != null) return fail(block);
            RewardRequest req = rewardService.createStarsRequest(user, item, "@" + name);
            return accepted(user, req, RewardService.starsInPackage(item) + " звёзд для @" + name + ".");
        } catch (IllegalArgumentException e) {
            return fail(e.getMessage());
        } catch (Exception e) {
            return crash("заявки на звёзды", telegramId, e);
        }
    }

    /** Заявка уже создана: сбой уведомления админов не должен превращать её в ошибку для игрока. */
    private ResponseEntity<ShopActionResponseDto> accepted(AppUser user, RewardRequest req, String what) {
        try {
            gamePlatformBot.notifyAdminsAboutWithdrawal(user, req);
        } catch (Exception e) {
            log.error("Withdrawal request {} created, but admin notification failed", req.getId(), e);
        }
        return ok("Заявка на вывод В-" + (req.getDisplayId() != null ? req.getDisplayId() : req.getId())
                + " принята: " + what + " Обработаем в течение 24 часов.");
    }

    private AppUser find(Long telegramId) {
        return telegramId == null ? null : appUserRepository.findByTelegramId(telegramId).orElse(null);
    }

    private ResponseEntity<ShopActionResponseDto> ok(String message) {
        return ResponseEntity.ok(ShopActionResponseDto.builder().success(true).message(message).build());
    }

    private ResponseEntity<ShopActionResponseDto> fail(String message) {
        return ResponseEntity.ok(ShopActionResponseDto.builder().success(false).message(message).build());
    }

    private ResponseEntity<ShopActionResponseDto> crash(String what, Long telegramId, Exception e) {
        log.error("Site wallet: {} failed for {}", what, telegramId, e);
        gamePlatformBot.alertAdminsPlain("⚠️ Сайт: ошибка " + what + " у игрока <code>" + telegramId + "</code>: "
                + String.valueOf(e.getMessage()).replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"));
        return fail("Не получилось. Попробуй ещё раз чуть позже.");
    }
}
