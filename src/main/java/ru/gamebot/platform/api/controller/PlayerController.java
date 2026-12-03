package ru.gamebot.platform.api.controller;

import java.io.IOException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.repository.AppUserRepository;
import ru.gamebot.platform.service.PartnerStatusService;
import ru.gamebot.platform.service.SquadService;
import ru.gamebot.platform.service.TelegramFileService;
import ru.gamebot.platform.service.UserService;

/**
 * Профиль другого игрока в мини-аппе (03.12.2026): открывается из «Топа» и состава отряда.
 * Только то, что и так видно в клубе (ник, ранг, звание, квесты, отряд). Без денег, лимитов, выводов,
 * игровых тегов, страны и Telegram ID. Игрок ищется по внутреннему номеру (AppUser.id).
 */
@Slf4j
@RestController
@RequestMapping("/api/players")
@RequiredArgsConstructor
public class PlayerController {

    private final AppUserRepository appUserRepository;
    private final UserService userService;
    private final SquadService squadService;
    private final PartnerStatusService partnerStatusService;
    private final TelegramFileService telegramFileService;

    public record PublicPlayerDto(Long id, String nickname, String profileTitle, String friendBadgeName,
                                  boolean egcPass, int level, String levelName, long xp, int completedQuests,
                                  int streakDays, long overallRank, String squadName, String joinedAt,
                                  boolean hasAvatar, String avatarFrameColor, String avatarFrameImage) {}

    private AppUser visible(Long id) {
        AppUser u = id == null ? null : appUserRepository.findById(id).orElse(null);
        return u != null && u.isRegistrationCompleted() && !u.isBlocked() ? u : null;
    }

    @GetMapping("/{id}")
    public ResponseEntity<PublicPlayerDto> player(@PathVariable Long id) {
        AppUser u = visible(id);
        if (u == null) return ResponseEntity.notFound().build();
        String squadName = u.getSquadId() == null ? null
                : squadService.findById(u.getSquadId()).filter(s -> "ACTIVE".equals(s.getStatus())).map(s -> s.getName()).orElse(null);
        return ResponseEntity.ok(new PublicPlayerDto(
                u.getId(),
                u.getNickname() + partnerStatusService.mark(u),
                u.getProfileTitle(),
                userService.currentInvitedFriendsBadge(u.getInvitedFriends()).orElse(null),
                userService.isEgcPassActive(u),
                userService.getLevelNumber(u.getXp()),
                userService.getLevelName(u.getXp()),
                u.getXp(),
                u.getCompletedQuests(),
                u.getStreakDays(),
                appUserRepository.countAheadOverall(u.getXp(), u.getTelegramId()) + 1,
                squadName,
                u.getCreatedAt() != null ? u.getCreatedAt().toLocalDate().toString() : null,
                u.getAvatarFileId() != null,
                u.getAvatarFrameColor(),
                u.getAvatarFrameImage()));
    }

    @GetMapping("/{id}/avatar")
    public ResponseEntity<byte[]> avatar(@PathVariable Long id) {
        AppUser u = visible(id);
        if (u == null || u.getAvatarFileId() == null) return ResponseEntity.notFound().build();
        try {
            byte[] image = telegramFileService.downloadFile(u.getAvatarFileId());
            return ResponseEntity.ok()
                    .contentType(MediaType.IMAGE_JPEG)
                    .cacheControl(CacheControl.maxAge(java.time.Duration.ofHours(1)))
                    .body(image);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ResponseEntity.notFound().build();
        } catch (IOException e) {
            log.warn("Failed to fetch avatar for player {}", id, e);
            return ResponseEntity.notFound().build();
        }
    }
}
