package ru.gamebot.platform.api.auth;

import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.repository.AppUserRepository;
import ru.gamebot.platform.service.UserService;
import ru.gamebot.platform.service.WebLoginService;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    /** Ручной рубильник техработ мини-аппа (2026-09-07) — доступ временно оставлен только
     *  указанным никам для тестирования, остальные видят "Технические работы". Пользуются ботом
     *  как обычно, это не затрагивает GamePlatformBot вообще. Снять — вернуть MAINTENANCE в false. */
    private static final boolean MINI_APP_MAINTENANCE = false;
    private static final Set<String> MAINTENANCE_ALLOWLIST = Set.of("brokengame");

    private final TelegramAuthService telegramAuthService;
    private final JwtService jwtService;
    private final AppUserRepository appUserRepository;
    private final UserService userService;
    private final WebLoginService webLoginService;

    /**
     * POST /api/auth/telegram
     * Body: { id, first_name, username, photo_url, auth_date, hash }
     * Returns: { token, registered }
     */
    @PostMapping("/telegram")
    public ResponseEntity<?> telegramLogin(@RequestBody Map<String, Object> rawData) {
        Map<String, String> data = new java.util.HashMap<>();
        rawData.forEach((k, v) -> data.put(k, String.valueOf(v)));

        if (!telegramAuthService.validate(data)) {
            return ResponseEntity.status(401).body(Map.of("error", "Invalid Telegram auth data"));
        }

        Long telegramId = Long.parseLong(data.get("id"));
        boolean registered = appUserRepository.findByTelegramId(telegramId)
                .map(u -> u.isRegistrationCompleted())
                .orElse(false);

        String token = jwtService.generate(telegramId, true);
        return ResponseEntity.ok(Map.of(
                "token", token,
                "registered", registered
        ));
    }

    /**
     * POST /api/auth/miniapp
     * Body: { initData: "<raw Telegram.WebApp.initData string>" }
     * Returns: { token, registered }
     * Validates initData using HMAC-SHA256 with key = HMAC_SHA256("WebAppData", bot_token)
     */
    @PostMapping("/miniapp")
    public ResponseEntity<?> miniAppLogin(@RequestBody Map<String, String> body) {
        String initData = body.get("initData");
        if (initData == null || initData.isBlank()) {
            return ResponseEntity.status(400).body(Map.of("error", "initData is required"));
        }

        Long telegramId = telegramAuthService.validateMiniApp(initData);
        if (telegramId == null) {
            return ResponseEntity.status(401).body(Map.of("error", "Invalid initData"));
        }

        AppUser user = appUserRepository.findByTelegramId(telegramId).orElse(null);
        if (MINI_APP_MAINTENANCE) {
            String nickname = user != null ? user.getNickname() : null;
            boolean allowed = nickname != null && MAINTENANCE_ALLOWLIST.contains(nickname.toLowerCase());
            if (!allowed) {
                return ResponseEntity.status(503).body(Map.of("maintenance", true));
            }
        }
        userService.touchMiniAppOpen(telegramId);
        userService.markSeen(telegramId);

        boolean registered = user != null && user.isRegistrationCompleted();

        String token = jwtService.generate(telegramId);
        return ResponseEntity.ok(Map.of(
                "token", token,
                "registered", registered,
                "telegramId", telegramId
        ));
    }

    /**
     * POST /api/auth/web-login/start
     * Вход на сайт через бота: сайт получает одноразовый код, ведёт человека в бота по ссылке ?start=wl_КОД
     * и опрашивает GET /web-login/{code}. Returns: { code }
     */
    @PostMapping("/web-login/start")
    public ResponseEntity<?> webLoginStart() {
        try {
            return ResponseEntity.ok(Map.of("code", webLoginService.create()));
        } catch (Exception e) {
            return ResponseEntity.status(503).body(Map.of("error", "Try again later"));
        }
    }

    /**
     * GET /api/auth/web-login/{code}
     * Returns: { status: "pending" } пока человек не подтвердил вход в боте,
     * { status: "ok", token, registered } после подтверждения (код одноразовый), { status: "expired" } если код не найден или просрочен.
     */
    @GetMapping("/web-login/{code}")
    public ResponseEntity<?> webLoginPoll(@PathVariable String code) {
        Long telegramId = webLoginService.consumeConfirmed(code);
        if (telegramId != null) {
            boolean registered = appUserRepository.findByTelegramId(telegramId)
                    .map(AppUser::isRegistrationCompleted)
                    .orElse(false);
            return ResponseEntity.ok(Map.of(
                    "status", "ok",
                    "token", jwtService.generate(telegramId, true),
                    "registered", registered
            ));
        }
        return ResponseEntity.ok(Map.of("status", webLoginService.isGone(code) ? "expired" : "pending"));
    }
}
