package ru.gamebot.platform.service;

import java.time.LocalDateTime;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import ru.gamebot.platform.bot.GamePlatformBot;
import ru.gamebot.platform.domain.model.PartnerHold;
import ru.gamebot.platform.domain.repository.AppUserRepository;
import ru.gamebot.platform.domain.repository.PartnerHoldRepository;

/**
 * «Ждёт подтверждения партнёра» (09.12.2026, владелец): как только сеть сообщает, что игрок выполнил игровой квест (статус «ожидает»), сумма появляется в кошельке отдельной строкой
 * и игроку приходит сообщение. В баланс она не входит и вывести её нельзя: деньги приходят обычным путём после подтверждения ({@link #release}). Отказ партнёра - {@link #revoke}.
 * Ничего не начисляет и не списывает: это только учёт ожидаемой суммы, поэтому любая ошибка здесь не может повлиять на деньги игрока. Повторы безопасны (уникально по сети и ID действия).
 */
@Slf4j
@Service
public class PartnerHoldService {

    private final PartnerHoldRepository repository;
    private final AppUserRepository appUserRepository;
    private final GameStageRewardService gameStageRewardService;
    private final SponsorBalanceService sponsorBalanceService;
    private final WithdrawBudgetService withdrawBudgetService;
    private final GamePlatformBot bot;
    private final GamePlayNudgeService gamePlayNudgeService;

    public PartnerHoldService(PartnerHoldRepository repository, AppUserRepository appUserRepository, GameStageRewardService gameStageRewardService,
                              SponsorBalanceService sponsorBalanceService, WithdrawBudgetService withdrawBudgetService, @Lazy GamePlatformBot bot,
                              GamePlayNudgeService gamePlayNudgeService) {
        this.gamePlayNudgeService = gamePlayNudgeService;
        this.withdrawBudgetService = withdrawBudgetService;
        this.repository = repository;
        this.appUserRepository = appUserRepository;
        this.gameStageRewardService = gameStageRewardService;
        this.sponsorBalanceService = sponsorBalanceService;
        this.bot = bot;
    }

    /** Сумма, которую партнёр ещё не подтвердил, в единицах спонсорского баланса (100 = 1 ₽). */
    /** Что сейчас ждёт подтверждения по постбекам партнёров, новые сверху. */
    public java.util.List<ru.gamebot.platform.domain.model.PartnerHold> held(Long telegramId) {
        return repository.findByTelegramIdAndHoldStateOrderByCreatedAtDesc(telegramId, ru.gamebot.platform.domain.model.PartnerHold.HELD);
    }

    public long heldUnits(Long telegramId) {
        if (telegramId == null) return 0;
        try {
            return repository.sumHeld(telegramId);
        } catch (Exception e) {
            log.warn("[PartnerHold] sum failed for {}", telegramId, e);
            return 0;
        }
    }

    /** Постбек «ожидает» / «отклонено» от афиши игр: state = hold или declined. Ответ для афиши: «ok» - учтено или уже учтено; иное - причина. */
    public String handle(String state, String subid, String offer, String actionId) {
        if (actionId == null || actionId.isBlank()) return "missing id";
        if ("declined".equalsIgnoreCase(state)) return revoke("landing", actionId.trim());
        if (!"hold".equalsIgnoreCase(state)) return "unknown state";
        return register("landing", subid, offer, actionId.trim(), true, true);
    }

    /** Создаёт ожидаемую сумму и пишет игроку. notify = false - без сообщения (разбор накопленного вручную). */
    public String register(String network, String subid, String offer, String actionId, boolean notify) {
        return register(network, subid, offer, actionId, notify, false);   // ручная постановка - без аванса
    }

    private String register(String network, String subid, String offer, String actionId, boolean notify, boolean payAdvance) {
        Long telegramId = RefCode.telegramIdOf(subid);
        if (telegramId == null) return "bad subaccount";
        if (!sponsorBalanceService.enabled()) return "sponsor balance off";
        if (appUserRepository.findByTelegramId(telegramId).isEmpty()) return "user not found";
        if (repository.findByNetworkAndActionId(network, actionId).isPresent()) return "ok";
        GameStageRewardService.Preview preview = gameStageRewardService.previewAmount(offer);
        if (preview == null) return "no active quest for this offer";
        long advance = 0;
        if (payAdvance) {
            try {
                advance = gameStageRewardService.payRegistrationAdvance(telegramId, offer, preview.units());
            } catch (Exception e) {
                log.error("[PartnerHold] registration advance failed for {} {}", telegramId, offer, e);
            }
        }
        long waiting = Math.max(0, preview.units() - advance);
        PartnerHold hold = new PartnerHold();
        hold.setTelegramId(telegramId);
        hold.setNetwork(network);
        hold.setActionId(cut(actionId, 80));
        hold.setOfferKey(cut(offer, 48));
        hold.setTitle(cut(preview.title(), 120));
        hold.setAmountUnits(waiting);
        try {
            repository.save(hold);
        } catch (Exception e) {
            // параллельный повтор того же постбека: запись уже есть
            return repository.findByNetworkAndActionId(network, actionId).isPresent() ? "ok" : "error";
        }
        if (notify) {
            gamePlayNudgeService.counted(telegramId, offer);
            try {
                boolean limit = withdrawBudgetService.sponsorLimitShown();
                String head = "🎮 <b>Квест «" + esc(preview.title()) + "» засчитан" + (limit ? "" : ": +" + RubleText.rub(preview.units())) + "</b>\n\n";
                if (advance > 0) {
                    head += "<b>+" + RubleText.rub(advance) + (limit ? " к лимиту вывода" : "") + "</b> уже у тебя.\n\n";
                }
                bot.caseAutoNotify(telegramId, head
                        + "Партнёр проверяет выполнение.\n\nКак только подтвердит, "
                        + (limit ? "лимит вывода вырастет " + (advance > 0 ? "ещё " : "") + "на " + RubleText.rub(waiting) + "."
                                 : (advance > 0 ? "остальные " + RubleText.rub(waiting) : "деньги") + " станут доступны для вывода.") + "\n\n"
                        + "Мы напишем сразу, как это произойдёт.", null);
            } catch (Exception e) {
                log.warn("[PartnerHold] notice failed for {}", telegramId, e);
            }
        }
        return "ok";
    }

    /** Разовое начисление аванса по конверсиям, которые уже ждут подтверждения (02.01.2027, владелец). apply = false - только отчёт.
     *  Повторный запуск безопасен: выданный аванс отмечен и второй раз не считается. */
    public String backfillAdvance(boolean apply) {
        if (!sponsorBalanceService.enabled()) return "Спонсорский баланс выключен - аванс не начисляется.";
        StringBuilder lines = new StringBuilder();
        java.util.Set<String> seen = new java.util.HashSet<>();   // две конверсии одной игры у игрока - аванс один
        int count = 0;
        int failed = 0;
        long total = 0;
        for (PartnerHold h : repository.findByHoldStateOrderByCreatedAtAsc(PartnerHold.HELD)) {
            try {
                long due = gameStageRewardService.advanceDue(h.getTelegramId(), h.getOfferKey(), h.getAmountUnits());
                if (due <= 0 || !seen.add(h.getTelegramId() + ":" + h.getOfferKey().replaceFirst("_ru$", ""))) continue;
                if (apply) {
                    due = gameStageRewardService.payRegistrationAdvance(h.getTelegramId(), h.getOfferKey(), h.getAmountUnits());
                    if (due <= 0) continue;
                    h.setAmountUnits(h.getAmountUnits() - due);
                    repository.save(h);
                    try {
                        bot.caseAutoNotify(h.getTelegramId(), "🎮 <b>«" + esc(h.getTitle()) + "»: +" + RubleText.rub(due)
                                + (withdrawBudgetService.sponsorLimitShown() ? " к лимиту вывода" : "") + "</b>\n\nПартнёр ещё проверяет выполнение, а эту часть награды начислили уже сейчас.\n\n"
                                + "Остальные " + RubleText.rub(h.getAmountUnits()) + " - после подтверждения.", null);
                    } catch (Exception e) {
                        log.warn("[PartnerHold] advance notice failed for {}", h.getTelegramId(), e);
                    }
                }
                count++;
                total += due;
                if (count <= 40) lines.append("\n").append(h.getTelegramId()).append(" · ").append(esc(h.getTitle())).append(" · ").append(RubleText.rub(due));
            } catch (Exception e) {
                failed++;
                log.error("[PartnerHold] advance backfill failed for hold {}", h.getId(), e);
            }
        }
        String head = (apply ? "✅ Начислено авансов: " : "Положен аванс: ") + count + ", всего " + RubleText.rub(total)
                + (failed > 0 ? "\n⚠️ Не вышло: " + failed + " (см. лог)" : "");
        return head + (count > 0 ? "\n" + lines : "") + (count > 40 ? "\n… и ещё " + (count - 40) : "")
                + (!apply && count > 0 ? "\n\nНачислить и написать игрокам: <code>/regadvance go</code>" : "");
    }

    /** Партнёр подтвердил: строка «ожидает» исчезает (деньги пришли обычным начислением). Нет записи - ничего не делает. */
    public void release(String network, String actionId) {
        if (actionId == null || actionId.isBlank()) return;
        try {
            repository.findByNetworkAndActionId(network, actionId.trim()).ifPresent(h -> {
                if (PartnerHold.HELD.equals(h.getHoldState())) {
                    h.setHoldState(PartnerHold.RELEASED);
                    h.setResolvedAt(LocalDateTime.now());
                    repository.save(h);
                }
            });
        } catch (Exception e) {
            log.warn("[PartnerHold] release failed for {}", actionId, e);
        }
    }

    /** Партнёр отклонил: ожидаемая сумма снимается, игроку приходит объяснение. Нет записи или уже закрыта - ничего не делает. */
    public String revoke(String network, String actionId) {
        try {
            PartnerHold h = repository.findByNetworkAndActionId(network, actionId).orElse(null);
            if (h == null || !PartnerHold.HELD.equals(h.getHoldState())) return "ok";
            h.setHoldState(PartnerHold.REVOKED);
            h.setResolvedAt(LocalDateTime.now());
            repository.save(h);
            gamePlayNudgeService.cancel(h.getTelegramId(), h.getOfferKey());
            try {
                bot.caseAutoNotify(h.getTelegramId(), "Партнёр не подтвердил квест «" + esc(h.getTitle()) + "», поэтому " + (withdrawBudgetService.sponsorLimitShown()
                        ? "лимит вывода на " + RubleText.rub(h.getAmountUnits()) + " не вырос.\n\n" : RubleText.rub(h.getAmountUnits()) + " не начислены.\n\n")
                        + "Чаще всего так бывает, если игра уже была установлена или регистрация не прошла проверку.\n\nДругие квесты это не затрагивает.", null);
            } catch (Exception e) {
                log.warn("[PartnerHold] decline notice failed for {}", h.getTelegramId(), e);
            }
            return "ok";
        } catch (Exception e) {
            log.warn("[PartnerHold] revoke failed for {}", actionId, e);
            return "error";
        }
    }

    private static String cut(String v, int n) {
        return v == null ? null : v.length() <= n ? v : v.substring(0, n);
    }

    private static String esc(String v) {
        return v == null ? "" : v.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
