package ru.gamebot.platform.api.controller;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.gamebot.platform.bot.GamePlatformBot;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.repository.AppUserRepository;
import ru.gamebot.platform.service.BrawlQuestVerificationService;
import ru.gamebot.platform.service.ClashQuestVerificationService;
import ru.gamebot.platform.service.ClashRoyaleQuestVerificationService;
import ru.gamebot.platform.service.Cs2QuestVerificationService;
import ru.gamebot.platform.service.Dota2QuestVerificationService;
import ru.gamebot.platform.service.PubgQuestVerificationService;
import ru.gamebot.platform.service.UserService;

/**
 * Привязка игрового аккаунта прямо в мини-аппе (03.12.2026), без перехода в бота. Тот же путь, что в боте:
 * поиск игрока → «Это ты?» → привязка с проверкой «аккаунт уже занят». На подтверждении игрок ищется заново:
 * имени и цифрам с клиента не доверяем.
 * game: brawl | coc | cr | dota | cs2 | pubg (как в UserService.isGameAccountLinkedToOther).
 */
@Slf4j
@RestController
@RequestMapping("/api/game-link")
@RequiredArgsConstructor
public class GameLinkController {

    /** Не больше 15 поисков в минуту на игрока: каждый поиск — запрос к API игры. */
    private static final int LOOKUPS_PER_MINUTE = 15;
    private static final Map<Long, long[]> LOOKUP_WINDOWS = new ConcurrentHashMap<>();

    private final AppUserRepository appUserRepository;
    private final UserService userService;
    private final GamePlatformBot gamePlatformBot;
    private final BrawlQuestVerificationService brawlQuestVerificationService;
    private final ClashQuestVerificationService clashQuestVerificationService;
    private final ClashRoyaleQuestVerificationService clashRoyaleQuestVerificationService;
    private final Dota2QuestVerificationService dota2QuestVerificationService;
    private final Cs2QuestVerificationService cs2QuestVerificationService;
    private final PubgQuestVerificationService pubgQuestVerificationService;

    public record LinkRequest(String game, String value) {}

    /** found: name — кого нашли, detail — короткая строка (трофеи, ратуша, матчи); value — что подтверждать. */
    public record LinkResponse(boolean success, String message, String name, String detail, String value) {
        static LinkResponse fail(String message) { return new LinkResponse(false, message, null, null, null); }
    }

    /** Результат поиска: что показать игроку и чем привязывать. */
    private record Found(String label, String name, String detail, String value, java.util.function.Consumer<AppUser> link) {}

    @PostMapping("/lookup")
    public ResponseEntity<LinkResponse> lookup(@AuthenticationPrincipal Long telegramId, @RequestBody LinkRequest body) {
        AppUser user = telegramId == null ? null : appUserRepository.findByTelegramId(telegramId).orElse(null);
        if (user == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        if (!allowLookup(telegramId)) {
            return ResponseEntity.ok(LinkResponse.fail("Слишком много попыток. Подожди минуту."));
        }
        try {
            Object res = find(body);
            if (res instanceof String error) return ResponseEntity.ok(LinkResponse.fail(error));
            Found f = (Found) res;
            return ResponseEntity.ok(new LinkResponse(true, null, f.name(), f.detail(), f.value()));
        } catch (Exception e) {
            log.warn("Game link lookup failed: game={} user={}", body == null ? null : body.game(), telegramId, e);
            return ResponseEntity.ok(LinkResponse.fail("Не удалось проверить аккаунт. Попробуй ещё раз."));
        }
    }

    @PostMapping("/confirm")
    public ResponseEntity<LinkResponse> confirm(@AuthenticationPrincipal Long telegramId, @RequestBody LinkRequest body) {
        AppUser user = telegramId == null ? null : appUserRepository.findByTelegramId(telegramId).orElse(null);
        if (user == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        try {
            Object res = find(body);
            if (res instanceof String error) return ResponseEntity.ok(LinkResponse.fail(error));
            Found f = (Found) res;
            if (userService.isGameAccountLinkedToOther(body.game(), f.value(), telegramId)) {
                gamePlatformBot.alertAdminsTakenGameAccount(user, f.label(), f.value());
                return ResponseEntity.ok(LinkResponse.fail(
                        "Этот аккаунт уже привязан к другому игроку клуба. Если это твой аккаунт, напиши в поддержку."));
            }
            // Поиск шёл по сети несколько секунд: привязываем на свежей записи игрока, чтобы не затереть баланс и прочее.
            AppUser fresh = appUserRepository.findByTelegramId(telegramId).orElse(user);
            f.link().accept(fresh);
            return ResponseEntity.ok(new LinkResponse(true, "Аккаунт привязан", f.name(), f.detail(), f.value()));
        } catch (Exception e) {
            log.warn("Game link confirm failed: game={} user={}", body == null ? null : body.game(), telegramId, e);
            return ResponseEntity.ok(LinkResponse.fail("Не удалось привязать аккаунт. Попробуй ещё раз."));
        }
    }

    /** Логин Steam для пополнения (07.12.2026): те же правила, что в боте (handleSteamLoginInput). Проверить его во внешнем API нечем. */
    @PostMapping("/steam-login")
    public ResponseEntity<LinkResponse> steamLogin(@AuthenticationPrincipal Long telegramId, @RequestBody LinkRequest body) {
        AppUser user = telegramId == null ? null : appUserRepository.findByTelegramId(telegramId).orElse(null);
        if (user == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        String login = body == null || body.value() == null ? "" : body.value().trim();
        if (login.length() < 3 || login.length() > 64 || login.contains(" ") || login.contains("@")) {
            return ResponseEntity.ok(LinkResponse.fail("Логин Steam: от 3 до 64 символов, без пробелов и @. Это не email и не ник."));
        }
        user.setSteamLogin(login);
        userService.save(user);
        return ResponseEntity.ok(new LinkResponse(true, "Логин сохранён", login, null, login));
    }

    /** Found при успехе, текст ошибки при неудаче. */
    private Object find(LinkRequest body) {
        String raw = body == null || body.value() == null ? "" : body.value().trim();
        String game = body == null || body.game() == null ? "" : body.game();
        if (raw.isEmpty()) return "Введи значение.";
        if (raw.length() > 200) return "Слишком длинное значение.";
        switch (game) {
            case "brawl": {
                var r = brawlQuestVerificationService.lookupTag(raw);
                if (!r.success()) return r.error();
                var p = r.playerInfo();
                return new Found("Brawl Stars", p.name(), p.trophies() + " 🏆", p.tag(),
                        u -> brawlQuestVerificationService.linkTag(u, p));
            }
            case "coc": {
                var r = clashQuestVerificationService.lookupTag(raw);
                if (!r.success()) return r.error();
                var p = r.playerInfo();
                return new Found("Clash of Clans", p.name(), "Ратуша " + p.townHallLevel(), p.tag(),
                        u -> clashQuestVerificationService.linkTag(u, p));
            }
            case "cr": {
                var r = clashRoyaleQuestVerificationService.lookupTag(raw);
                if (!r.success()) return r.error();
                var p = r.playerInfo();
                return new Found("Clash Royale", p.name(), p.trophies() + " 🏆", p.tag(),
                        u -> clashRoyaleQuestVerificationService.linkTag(u, p));
            }
            case "dota": {
                var r = dota2QuestVerificationService.lookupAccount(raw);
                if (!r.success()) return r.error();
                long id = r.accountId();
                return new Found("Dota 2", "ID " + id, "Матчей видно: " + r.matchesFound(), String.valueOf(id),
                        u -> dota2QuestVerificationService.linkAccount(u, id));
            }
            case "cs2": {
                var r = cs2QuestVerificationService.lookupAccount(raw);
                if (!r.success()) return r.error();
                long id = r.steamId64();
                return new Found("CS2", "Steam " + id, "Матчей сыграно: " + r.matchesPlayed(), String.valueOf(id),
                        u -> cs2QuestVerificationService.linkAccount(u, id));
            }
            case "pubg": {
                var r = pubgQuestVerificationService.lookupAccount(raw);
                if (!r.success()) return r.error();
                String id = r.accountId();
                return new Found("PUBG", raw, "Матчей видно: " + r.matchesFound(), id,
                        u -> pubgQuestVerificationService.linkAccount(u, id));
            }
            default:
                return "Эту игру пока можно привязать только в боте.";
        }
    }

    private static boolean allowLookup(Long telegramId) {
        long now = System.currentTimeMillis();
        long[] w = LOOKUP_WINDOWS.compute(telegramId, (k, v) -> {
            if (v == null || now - v[0] > 60_000) return new long[]{now, 1};
            v[1]++;
            return v;
        });
        if (LOOKUP_WINDOWS.size() > 10_000) LOOKUP_WINDOWS.clear();
        return w[1] <= LOOKUPS_PER_MINUTE;
    }
}
