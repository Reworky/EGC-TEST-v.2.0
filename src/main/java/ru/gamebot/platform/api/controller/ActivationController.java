package ru.gamebot.platform.api.controller;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.gamebot.platform.bot.GamePlatformBot;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.repository.AppUserRepository;

/** Подписка на канал клуба прямо в мини-аппе (07.12.2026): ссылка на канал и «Я подписался», без перехода в бота. */
@Slf4j
@RestController
@RequestMapping("/api/activation")
@RequiredArgsConstructor
public class ActivationController {

    private final AppUserRepository appUserRepository;
    private final GamePlatformBot gamePlatformBot;
    /** Двойной тап: активация начисляет бонусы, параллельная вторая не нужна. */
    private final Set<Long> inFlight = ConcurrentHashMap.newKeySet();

    public record CheckResponse(boolean success, String message) {}

    @GetMapping
    public ResponseEntity<GamePlatformBot.ChannelPrompt> prompt(@AuthenticationPrincipal Long telegramId) {
        AppUser user = telegramId == null ? null : appUserRepository.findByTelegramId(telegramId).orElse(null);
        if (user == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        return ResponseEntity.ok(gamePlatformBot.miniAppChannelPrompt(user));
    }

    @PostMapping("/check")
    public ResponseEntity<CheckResponse> check(@AuthenticationPrincipal Long telegramId) {
        AppUser user = telegramId == null ? null : appUserRepository.findByTelegramId(telegramId).orElse(null);
        if (user == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        if (!inFlight.add(telegramId)) {
            return ResponseEntity.ok(new CheckResponse(false, "Проверяем подписку, подожди секунду."));
        }
        try {
            if (!gamePlatformBot.miniAppActivate(user)) {
                return ResponseEntity.ok(new CheckResponse(false,
                        "Подписки пока не видно. Открой канал, подпишись и нажми «Я подписался» ещё раз."));
            }
            return ResponseEntity.ok(new CheckResponse(true, "Подписка подтверждена"));
        } catch (Exception e) {
            log.error("Mini app activation failed for user {}", telegramId, e);
            return ResponseEntity.ok(new CheckResponse(false, "Не получилось, попробуй чуть позже."));
        } finally {
            inFlight.remove(telegramId);
        }
    }
}
