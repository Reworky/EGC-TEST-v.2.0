package ru.gamebot.platform.api.controller;

import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.gamebot.platform.bot.GamePlatformBot;
import ru.gamebot.platform.service.FlyerService;

/**
 * «Задания партнёров» (Flyer FlyWebTasks) для мини-аппа - тот же сервис и те же правила, что в боте (06.12.2026):
 * статус и ссылка, отметка «открыл задания» (по ней бот напоминает и проверяет награды в фоне), ручная проверка наград.
 */
@Slf4j
@CrossOrigin(origins = "*")
@RestController
@RequestMapping("/api/flyer")
@RequiredArgsConstructor
public class FlyerController {

    private final FlyerService flyerService;
    private final ru.gamebot.platform.service.WithdrawBudgetService withdrawBudgetService;
    private final GamePlatformBot gamePlatformBot;

    /** Включён ли раздел (на сервере задан ключ) и куда вести кнопку. */
    @GetMapping
    public ResponseEntity<Map<String, Object>> status(@AuthenticationPrincipal Long telegramId) {
        return ResponseEntity.ok(Map.of(
                "enabled", flyerService.visibleToPlayers(),
                "limitOnly", withdrawBudgetService.sponsorLimitShown(),
                "url", flyerService.visibleToPlayers() ? flyerService.tasksWebUrl() : ""));
    }

    /** Игрок открывает задания: запоминаем, чтобы фоновая проверка начислила награду и бот напомнил о новых заданиях. */
    @PostMapping("/open")
    public ResponseEntity<Void> open(@AuthenticationPrincipal Long telegramId) {
        if (telegramId == null || !flyerService.visibleToPlayers()) return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        try {
            flyerService.recordOpen(telegramId);
        } catch (Exception e) {
            log.warn("[Flyer] recordOpen from mini-app failed for {}", telegramId, e);
        }
        return ResponseEntity.noContent().build();
    }

    /** Ручная проверка наград: сколько заданий оплачено сейчас и на какую сумму (units - единицы рублёвого баланса, 100 = 1 ₽). */
    @PostMapping("/check")
    public ResponseEntity<Map<String, Object>> check(@AuthenticationPrincipal Long telegramId) {
        if (telegramId == null || !flyerService.enabled()) return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        FlyerService.Credit credit = new FlyerService.Credit(0, 0);
        try {
            credit = flyerService.creditNew(telegramId, flyerService.fetchCompleted(telegramId));
            if (credit.count() > 0) flyerService.recordOpen(telegramId);
        } catch (Exception e) {
            log.error("[Flyer] check from mini-app failed for {}", telegramId, e);
        }
        // Результат виден в карточке мини-аппа, но сообщение в чате остаётся, даже если окно сразу закрыли
        try {
            gamePlatformBot.notifyFlyerReward(telegramId, credit);
        } catch (Exception e) {
            log.warn("[Flyer] reward notification from mini-app failed for {}", telegramId, e);
        }
        return ResponseEntity.ok(Map.of("count", credit.count(), "units", credit.units()));
    }
}
