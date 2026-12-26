package ru.gamebot.platform.api.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.repository.AppUserRepository;
import ru.gamebot.platform.service.TapService;

/** Тапалка (22.12.2026): состояние и приём пачки тапов. JWT обязателен (общее правило anyRequest().authenticated()). */
@RestController
@RequestMapping("/api/tap")
@RequiredArgsConstructor
public class TapController {

    private final AppUserRepository appUserRepository;
    private final TapService tapService;

    public record SyncRequest(long taps) {}

    public record UpgradeRequest(String key) {}

    public record CipherRequest(String word) {}

    public record SyncResponse(TapService.Status status, long accepted, long gained, String message) {}

    @GetMapping
    public ResponseEntity<TapService.Status> status(@AuthenticationPrincipal Long telegramId) {
        AppUser user = appUserRepository.findByTelegramId(telegramId).orElse(null);
        if (user == null) return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        return ResponseEntity.ok(tapService.status(user));
    }

    @PostMapping("/sync")
    public ResponseEntity<SyncResponse> sync(@AuthenticationPrincipal Long telegramId, @RequestBody SyncRequest body) {
        AppUser user = appUserRepository.findByTelegramId(telegramId).orElse(null);
        if (user == null) return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        TapService.SyncResult r = tapService.sync(user, body == null ? 0 : body.taps());
        return ResponseEntity.ok(new SyncResponse(r.status(), r.accepted(), r.gained(), r.message()));
    }

    @PostMapping("/upgrade")
    public ResponseEntity<TapService.ActionResult> upgrade(@AuthenticationPrincipal Long telegramId, @RequestBody UpgradeRequest body) {
        AppUser user = appUserRepository.findByTelegramId(telegramId).orElse(null);
        if (user == null) return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        return ResponseEntity.ok(tapService.buyUpgrade(user, body == null ? null : body.key()));
    }

    @PostMapping("/daily")
    public ResponseEntity<TapService.ActionResult> daily(@AuthenticationPrincipal Long telegramId) {
        AppUser user = appUserRepository.findByTelegramId(telegramId).orElse(null);
        if (user == null) return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        return ResponseEntity.ok(tapService.claimDaily(user));
    }

    @PostMapping("/cipher")
    public ResponseEntity<TapService.ActionResult> cipher(@AuthenticationPrincipal Long telegramId, @RequestBody CipherRequest body) {
        AppUser user = appUserRepository.findByTelegramId(telegramId).orElse(null);
        if (user == null) return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        return ResponseEntity.ok(tapService.submitCipher(user, body == null ? null : body.word()));
    }
}
