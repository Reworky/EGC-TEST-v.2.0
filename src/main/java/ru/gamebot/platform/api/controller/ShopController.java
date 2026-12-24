package ru.gamebot.platform.api.controller;

import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.gamebot.platform.api.dto.PurchaseRequestDto;
import ru.gamebot.platform.api.dto.RewardItemDto;
import ru.gamebot.platform.api.dto.ShopActionResponseDto;
import ru.gamebot.platform.bot.GamePlatformBot;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.model.RewardItem;
import ru.gamebot.platform.domain.model.RewardRequest;
import ru.gamebot.platform.domain.repository.AppUserRepository;
import ru.gamebot.platform.service.Cs2CaseCatalog;
import ru.gamebot.platform.service.Cs2SkinCatalog;
import ru.gamebot.platform.service.HealthRatioService;
import ru.gamebot.platform.service.RewardService;
import ru.gamebot.platform.service.ShopLimitService;

@RestController
@RequestMapping("/api/shop")
@RequiredArgsConstructor
public class ShopController {

    private final RewardService rewardService;
    private final HealthRatioService healthRatioService;
    private final ShopLimitService shopLimitService;
    private final AppUserRepository appUserRepository;
    private final GamePlatformBot gamePlatformBot;
    private final Cs2CaseCatalog cs2CaseCatalog;
    private final Cs2SkinCatalog cs2SkinCatalog;
    private final ru.gamebot.platform.service.SponsorBalanceService sponsorBalanceService;
    private final ru.gamebot.platform.service.WebLoginService webLoginService;

    /** Ссылка на магазин сайта со входом (17.12.2026): мини-апп открывает её вместо своего магазина. Код одноразовый, 10 минут. */
    @GetMapping("/site-link")
    public Map<String, String> siteLink(@AuthenticationPrincipal Long telegramId, @RequestParam(value = "to", required = false) String to) {
        String base = "https://egc-club.online/shop";
        // to: раздел или игра, к которым сайт сразу прокрутит; только короткое имя из букв/цифр/пробела/_/-, остальное отбрасываем
        String target = to != null && to.matches("[\\p{L}\\p{N} _.-]{1,40}")
                ? java.net.URLEncoder.encode(to.trim(), java.nio.charset.StandardCharsets.UTF_8) : null;
        if (telegramId == null) return Map.of("url", target != null ? base + "?to=" + target : base);
        try {
            return Map.of("url", base + "?login=" + webLoginService.createConfirmed(telegramId) + (target != null ? "&to=" + target : ""));
        } catch (Exception e) {
            return Map.of("url", target != null ? base + "?to=" + target : base);
        }
    }

    @GetMapping("/items")
    public List<RewardItemDto> items(@AuthenticationPrincipal Long telegramId, jakarta.servlet.http.HttpServletRequest request) {
        AppUser user = telegramId != null ? appUserRepository.findByTelegramId(telegramId).orElse(null) : null;
        boolean web = isWeb(request);
        return rewardService.findAvailableRewards().stream().map(item -> toDto(item, user, web)).toList();
    }

    /** Кейс CS2 для каталога мини-аппа. itemId = null, пока обмен выключен (товар неактивен): кейс виден, но купить его нельзя. */
    public record Cs2CaseDto(String key, String name, long priceExc, boolean withKey, List<String> skins, Long itemId) {}

    /** Каталог кейсов CS2: виден всем всегда (карточки, составы, цены), покупка возможна только когда товар активен (CS2_CASES_ENABLED). */
    @GetMapping("/cs2-cases")
    public List<Cs2CaseDto> cs2Cases() {
        List<RewardItem> active = rewardService.findByPurchaseGroup(Cs2CaseCatalog.GROUP);
        return cs2CaseCatalog.all().stream().map(c -> {
            RewardItem item = active.stream().filter(r -> r.getTitle().equals(c.title())).findFirst().orElse(null);
            long price = item != null ? rewardService.effectivePrice(item) : c.priceExc();
            return new Cs2CaseDto(c.key(), c.name(), price, c.withKey(), c.skins(), item != null ? item.getId() : null);
        }).toList();
    }

    /** Скин CS2 для каталога мини-аппа. itemId = null, пока купить нельзя (обмен выключен или техработы): скин виден, кнопки покупки нет. */
    public record Cs2SkinDto(String key, String name, String wear, String type, long priceExc, Long itemId) {}

    /** types - подписи типов оружия в порядке показа (только непустые); lastTradeUrl - ссылка обмена из прошлой заявки игрока (как «выдать на те же данные» в боте). */
    public record Cs2SkinsDto(Map<String, String> types, List<Cs2SkinDto> skins, String lastTradeUrl) {}

    @GetMapping("/cs2-skins")
    public Cs2SkinsDto cs2Skins(@AuthenticationPrincipal Long telegramId) {
        AppUser user = telegramId != null ? appUserRepository.findByTelegramId(telegramId).orElse(null) : null;
        List<RewardItem> active = rewardService.findByPurchaseGroup(Cs2SkinCatalog.GROUP);
        List<Cs2SkinDto> skins = cs2SkinCatalog.all().stream().map(s -> {
            RewardItem item = active.stream().filter(r -> r.getTitle().equals(s.title())).findFirst().orElse(null);
            long price = item != null ? healthRatioService.effectivePriceFor(user, item) : s.priceExc();
            Long itemId = item != null && !shopLimitService.isPaused(item) ? item.getId() : null;
            return new Cs2SkinDto(s.key(), s.name(), s.wearRu(), s.typeKey(), price, itemId);
        }).toList();
        Map<String, String> types = new java.util.LinkedHashMap<>();
        Cs2SkinCatalog.TYPE_LABELS.forEach((key, label) -> {
            if (!cs2SkinCatalog.byType(key).isEmpty()) types.put(key, label);
        });
        String lastTradeUrl = user != null ? rewardService.lastPayoutDetails(user, Cs2SkinCatalog.GROUP) : null;
        return new Cs2SkinsDto(types, skins, lastTradeUrl);
    }

    /** Вывод в Telegram Stars — сознательно НЕ в findAvailableRewards()/общем каталоге (см. RewardService),
     *  доступен только через экран вывода в мини-аппе (Кошелёк), как рубли/TON. */
    @GetMapping("/withdraw/stars")
    public List<RewardItemDto> withdrawStarsItems(@AuthenticationPrincipal Long telegramId, jakarta.servlet.http.HttpServletRequest request) {
        AppUser user = telegramId != null ? appUserRepository.findByTelegramId(telegramId).orElse(null) : null;
        boolean web = isWeb(request); // 17.12.2026: на сайте звёзды - товар магазина за рубли, цену в рублях отдаём только сайту
        return rewardService.findByPurchaseGroup("telegram_stars").stream().map(item -> toDto(item, user, web)).toList();
    }

    /** Что показать на экране звёзд до выбора номинала (07.12.2026): открыт ли вывод и подтверждён ли телефон. */
    public record StarsInfo(boolean open, boolean phoneConfirmed, boolean passCheaper) {}

    @GetMapping("/withdraw/stars/info")
    public ResponseEntity<StarsInfo> withdrawStarsInfo(@AuthenticationPrincipal Long telegramId) {
        AppUser user = telegramId != null ? appUserRepository.findByTelegramId(telegramId).orElse(null) : null;
        if (user == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        boolean passCheaper = rewardService.findByPurchaseGroup("telegram_stars").stream()
                .findFirst().map(item -> healthRatioService.starsMarkupApplies(user, item)).orElse(false);
        return ResponseEntity.ok(new StarsInfo(gamePlatformBot.isStarsWithdrawalOpen(), !ru.gamebot.platform.service.RewardService.WITHDRAWAL_PHONE_REQUIRED || user.isPhoneTelegramVerified(), passCheaper));
    }

    /** Оплата токенами спонсорского баланса доступна: выключатель включён, у игрока есть токены, позиция обычная или звёзды (донат-игры «токены + звёзды» нет). */
    private static boolean isWeb(jakarta.servlet.http.HttpServletRequest request) {
        return request != null && Boolean.TRUE.equals(request.getAttribute(ru.gamebot.platform.api.auth.JwtAuthFilter.WEB_ATTR));
    }

    private boolean sponsorPayAvailable(AppUser user, RewardItem item) {
        // 17.12.2026: товары магазина в рублях - цену показываем всегда (даже при нулевом балансе), хватает ли рублей, проверяет покупка; донат-игры тоже можно целиком рублями.
        // Звёзды и рамки: рублями только при ненулевом балансе, как раньше
        return user != null && sponsorBalanceService.enabled() && (rubleShopItem(item) || "telegram_stars".equals(item.getPurchaseGroup()) || user.getSponsorCoins() > 0); // звёзды и рамки: рублями только при ненулевом балансе (с токеном сайта)
    }

    /** Товар магазина, который теперь стоит рублей (всё, кроме звёзд Telegram, рамок аватара и вывода). */
    private boolean rubleShopItem(RewardItem item) {
        return sponsorBalanceService.enabled() && !"telegram_stars".equals(item.getPurchaseGroup())
                && !"avatar_frame".equals(item.getPurchaseGroup()) && !"Вывод".equals(item.getCategory());
    }

    /** Текст «прежде чем платить EXC, нужно…» с отметками выполненного (то же, что экран бота showShopRequirementsIfBlocked). */
    private String requirementsMessage(AppUser user, String eligibility) {
        if (user.isBlocked() || user.isWithdrawalFrozen()) return eligibility;
        StringBuilder sb = new StringBuilder("Прежде чем покупать, нужно:");
        for (ShopLimitService.Requirement step : shopLimitService.shopRequirements(user)) {
            sb.append('\n').append(step.done() ? "✅ " : "⬜ ").append(step.text());
        }
        return sb.toString();
    }

    private RewardItemDto toDto(RewardItem item, AppUser user, boolean web) {
        String statusNote = user != null ? shopLimitService.getItemStatus(user, item) : null;
        // 23.11.2026 (владелец): замки допуска («🔒 нужен телефон/квесты…») в списке не показываем - причину называем при попытке купить (см. purchase)
        if (statusNote != null && statusNote.startsWith("🔒")) statusNote = null;
        boolean locked = statusNote != null
                && (statusNote.startsWith("🔒") || statusNote.startsWith("⏳") || statusNote.startsWith("🚫"));
        if (user != null && web && rubleShopItem(item)) {
            // 18.12.2026 (владелец): рубли никакими лимитами EXC не облагаются (месячный лимит трат, «1 в месяц»), покупка
            // рублями их и не проверяет (createRewardRequest, fromSponsor). Замок показываем только по защитным блокам:
            // возраст, пауза и регион, аккаунт заблокирован; иначе кнопка «Недоступно» мешает купить то, что купить можно.
            statusNote = null;
            locked = false;
            try {
                shopLimitService.checkProtectionBlocks(user, item);
            } catch (IllegalArgumentException e) {
                statusNote = e.getMessage();
                locked = true;
            }
        }
        return RewardItemDto.builder()
                .id(item.getId())
                .title(item.getTitle())
                .description(item.getDescription())
                .category(item.getCategory())
                .priceCoins(item.getPriceCoins())
                .effectivePrice(healthRatioService.effectivePriceFor(user, item))
                // 17.12.2026: рубли тратятся только на сайте; в мини-аппе (Telegram) цены и оплата только EXC и звёзды
                .sponsorPrice(web && sponsorPayAvailable(user, item) ? rewardService.sponsorPriceFor(user, item) : 0)
                .rubleShop(web && rubleShopItem(item))
                .statusNote(statusNote)
                .locked(locked)
                .userDataPrompt(item.getUserDataPrompt())
                .avatarFrameImage(item.getAvatarFrameImage())
                .build();
    }

    @GetMapping("/stats")
    public Map<String, Object> stats() {
        int ratioPercent = (int) Math.round(healthRatioService.getCurrentRatio() * 100);
        return Map.of(
                "healthRatioPercent", ratioPercent,
                "payoutPoolRub", healthRatioService.getPayoutPoolRub(),
                "totalDebtExc", healthRatioService.getTotalDebtExc(),
                "baseRate", "1 000 EXC = " + (healthRatioService.getCurrentRatio() * 10 % 1 == 0
                        ? String.valueOf((long)(healthRatioService.getCurrentRatio() * 10))
                        : String.format("%.1f", healthRatioService.getCurrentRatio() * 10).replace('.', ',')) + " ₽"
        );
    }

    @PostMapping("/items/{id}/purchase")
    public ResponseEntity<ShopActionResponseDto> purchase(
            @PathVariable Long id,
            @AuthenticationPrincipal Long telegramId,
            @RequestBody(required = false) PurchaseRequestDto body,
            jakarta.servlet.http.HttpServletRequest request) {
        AppUser user = appUserRepository.findByTelegramId(telegramId).orElse(null);
        if (user == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        RewardItem item;
        try {
            item = rewardService.getRewardItem(id);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.notFound().build();
        }

        if ("telegram_stars".equals(item.getPurchaseGroup()) && !gamePlatformBot.isStarsWithdrawalOpen()) {
            return ResponseEntity.ok(ShopActionResponseDto.builder()
                    .success(false)
                    .message("Покупка звёзд временно недоступна. Ожидайте новостей.")
                    .build());
        }

        String userData = body != null ? body.getUserData() : null;
        if (item.getUserDataPrompt() != null && !item.getUserDataPrompt().isBlank()
                && (userData == null || userData.isBlank())) {
            return ResponseEntity.badRequest().body(ShopActionResponseDto.builder()
                    .success(false)
                    .message("Укажите данные: " + item.getUserDataPrompt())
                    .build());
        }

        // Звёзды отправляются вручную по юзернейму: мусор вместо него не принимаем до списания
        if ("telegram_stars".equals(item.getPurchaseGroup())) {
            String username = userData == null ? "" : userData.trim().replaceFirst("^@", "");
            if (!username.matches("[A-Za-z0-9_]{5,32}")) {
                return ResponseEntity.ok(ShopActionResponseDto.builder()
                        .success(false)
                        .message("Укажи юзернейм Telegram: латиница, цифры и _, от 5 символов.")
                        .build());
            }
            userData = username;
        }

        boolean paySponsor = body != null && body.isSponsor();
        if (paySponsor && !isWeb(request)) {
            return ResponseEntity.ok(ShopActionResponseDto.builder()
                    .success(false)
                    .message("Рублями можно платить только на сайте egc-club.online, в магазине наград.")
                    .build());
        }
        if (paySponsor && !sponsorPayAvailable(user, item)) {
            return ResponseEntity.ok(ShopActionResponseDto.builder()
                    .success(false)
                    .message("Оплата рублями для этой позиции недоступна.")
                    .build());
        }
        if (!"Вывод".equals(item.getCategory()) && !"avatar_frame".equals(item.getPurchaseGroup())) {
            String eligibility = shopLimitService.shopEligibilityBlock(user);
            if (eligibility != null) {
                return ResponseEntity.ok(ShopActionResponseDto.builder()
                        .success(false)
                        .message(requirementsMessage(user, eligibility))
                        .build());
            }
        }
        RewardRequest req;
        try {
            req = rewardService.createRewardRequest(user, item, userData, paySponsor);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.ok(ShopActionResponseDto.builder()
                    .success(false)
                    .message(e.getMessage())
                    .build());
        }

        String message;
        if (item.getAvatarFrameColor() != null) {
            message = "Рамка применена! Открой «Профиль», чтобы увидеть.";
        } else if ("Вывод".equals(item.getCategory())) {
            // Как в боте — вывод (сейчас Telegram Stars) уведомляет модераторов через тот же канал,
            // что и рубли/TON, а не общий "новая заявка в магазине" админам.
            gamePlatformBot.notifyAdminsAboutWithdrawal(user, req);
            message = "Заявка на вывод отправлена. Как только выплата будет выполнена, вы получите уведомление."
                    + rewardService.withdrawalPriorityNote(user);
        } else {
            gamePlatformBot.notifyAdminsAboutRewardRequest(user, item, userData, req);
            message = "Заявка отправлена. Как только выдача будет подтверждена, вы получите уведомление.";
        }
        return ResponseEntity.ok(ShopActionResponseDto.builder().success(true).message(message).build());
    }
}
