package ru.gamebot.platform.api.controller;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.gamebot.platform.api.dto.QuestSubmissionDto;
import ru.gamebot.platform.domain.enums.SubmissionStatus;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.model.ExcTransaction;
import ru.gamebot.platform.domain.model.Quest;
import ru.gamebot.platform.domain.model.QuestSubmission;
import ru.gamebot.platform.domain.repository.AppUserRepository;
import ru.gamebot.platform.domain.repository.ExcTransactionRepository;
import ru.gamebot.platform.service.QuestService;
import ru.gamebot.platform.service.SponsorBalanceService;

@RestController
@RequestMapping("/api/profile/submissions")
@RequiredArgsConstructor
public class SubmissionController {

    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm");

    private final AppUserRepository appUserRepository;
    private final QuestService questService;
    private final ExcTransactionRepository excTransactionRepository;
    private final SponsorBalanceService sponsorBalanceService;

    /** История квестов в профиле на сайте: незакрытые заявки (как в «Моих квестах») плюс выполненные и отклонённые. */
    @GetMapping
    public ResponseEntity<?> submissions(@AuthenticationPrincipal Long telegramId) {
        return appUserRepository.findByTelegramId(telegramId)
                .filter(u -> u.isProfileCompleted())
                .map(user -> {
                    Set<Long> open = questService.getUserSubmissions(user).stream()
                            .map(QuestSubmission::getId).collect(Collectors.toSet());
                    List<QuestSubmission> history = questService.getAllUserSubmissions(user).stream()
                            .filter(s -> open.contains(s.getId())
                                    || s.getStatus() == SubmissionStatus.APPROVED
                                    || s.getStatus() == SubmissionStatus.REJECTED)
                            .toList();
                    Map<Long, Long> paidRub = paidRubUnits(user, history);
                    return ResponseEntity.ok(history.stream().map(s -> toDto(s, paidRub)).toList());
                })
                .orElse(ResponseEntity.notFound().build());
    }

    private QuestSubmissionDto toDto(QuestSubmission s, Map<Long, Long> paidRub) {
        Quest quest = s.getQuest();
        boolean approved = s.getStatus() == SubmissionStatus.APPROVED;
        long coins = approved && s.getAwardedCoins() != null ? s.getAwardedCoins() : quest.getRewardCoins();
        // Выполненный квест: рубли только те, что реально зачислены (до включения рублёвого баланса те же квесты платили EXC)
        long rubUnits = approved ? paidRub.getOrDefault(s.getId(), 0L)
                : sponsorBalanceService.applies(quest) ? coins : 0;
        return QuestSubmissionDto.builder()
                .id(s.getId())
                .questTitle(quest.getTitle())
                .gameName(quest.getGameName())
                .category(quest.getCategory())
                .status(s.getStatus().name())
                .rewardXp(approved && s.getAwardedXp() != null ? s.getAwardedXp() : quest.getRewardXp())
                .rewardCoins(Math.max(coins, rubUnits))
                .rubUnits(rubUnits)
                .moderatorComment(s.getModeratorComment())
                .createdAt(s.getCreatedAt() != null ? s.getCreatedAt().format(FMT) : null)
                .updatedAt(s.getUpdatedAt() != null ? s.getUpdatedAt().format(FMT) : null)
                .build();
    }

    /** Рублёвые начисления раскладываются по выполненным заявкам: то же описание операции, ближайшая по времени заявка. */
    private Map<Long, Long> paidRubUnits(AppUser user, List<QuestSubmission> history) {
        Map<Long, Long> result = new HashMap<>();
        for (ExcTransaction tx : excTransactionRepository.findSponsorQuestCredits(user)) {
            history.stream()
                    .filter(s -> s.getStatus() == SubmissionStatus.APPROVED && !result.containsKey(s.getId()))
                    .filter(s -> describes(tx.getDescription(), s.getQuest()))
                    .min(Comparator.comparing((QuestSubmission s) -> distance(s, tx.getCreatedAt())))
                    .ifPresent(s -> result.put(s.getId(), tx.getAmount()));
        }
        return result;
    }

    /** Те же описания, что пишут QuestService.approveSubmission и UgcPilotService. */
    private static boolean describes(String description, Quest quest) {
        return (quest.getTitle() + " (" + quest.getGameName() + ")").equals(description)
                || ("UGC: " + quest.getTitle() + " (пилот, рубли)").equals(description);
    }

    private static Duration distance(QuestSubmission s, LocalDateTime paidAt) {
        LocalDateTime at = s.getUpdatedAt() != null ? s.getUpdatedAt() : s.getCreatedAt();
        return at == null ? Duration.ofDays(36500) : Duration.between(at, paidAt).abs();
    }
}
