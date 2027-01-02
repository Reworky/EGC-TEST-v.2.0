package ru.gamebot.platform.service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import ru.gamebot.platform.bot.GamePlatformBot;
import ru.gamebot.platform.bot.KeyboardFactory;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.model.GamePath;
import ru.gamebot.platform.domain.repository.AppSettingRepository;
import ru.gamebot.platform.domain.repository.AppUserRepository;
import ru.gamebot.platform.domain.repository.GamePathRepository;

/**
 * «Путь бойца» Warface (02.01.2027, владелец: как лестница у Freecash). После входа в игру (партнёр прислал первую конверсию) игрок
 * 30 дней получает звания и присылает скриншот профиля: за каждое звание растёт лимит. «Активный игрок» - главная награда, его
 * подтверждает только партнёр. Суммы за звания выдаются один раз (отметки gamestage.warface.rank{N}.{userId}).
 */
@Slf4j
@Service
public class GamePathService {

    public static final String OFFER = "warface";
    private static final String GAME = "Warface";
    public static final int[] RANKS = {3, 5, 7, 9, 11, 13, 16, 19};
    public static final long[] RANK_EXC = {50L, 100L, 150L, 200L, 300L, 400L, 450L, 550L};   // 100 = 1 ₽, всего 22 ₽
    private static final int DAYS = 30;
    private static final int SILENT_DAYS = 3;
    private static final String[] REJECT_REASONS = {
            "Не видно ник.",
            "Не видно звание.",
            "Звание на скриншоте пока меньше нужного.",
            "Это не твой профиль или не тот скриншот."};

    private final GamePathRepository paths;
    private final AppUserRepository users;
    private final AppSettingRepository settings;
    private final GameStageRewardService stageRewards;
    private final WithdrawBudgetService withdrawBudgetService;
    private final AdminService adminService;
    private final KeyboardFactory keyboards;
    private final GamePlatformBot bot;

    public GamePathService(GamePathRepository paths, AppUserRepository users, AppSettingRepository settings,
                           @Lazy GameStageRewardService stageRewards, WithdrawBudgetService withdrawBudgetService,
                           AdminService adminService, KeyboardFactory keyboards, @Lazy GamePlatformBot bot) {
        this.paths = paths;
        this.users = users;
        this.settings = settings;
        this.stageRewards = stageRewards;
        this.withdrawBudgetService = withdrawBudgetService;
        this.adminService = adminService;
        this.keyboards = keyboards;
        this.bot = bot;
    }

    // ───────────────────────── события партнёра ─────────────────────────

    /** Партнёр прислал этап (login или active). true - игрок уже получил своё сообщение отсюда, общее «шаг засчитан» не нужно. */
    public synchronized boolean onStagePaid(Long telegramId, String stageKey) {
        GamePath path = paths.findByTelegramIdAndOffer(telegramId, OFFER).orElse(null);
        boolean created = path == null;
        if (created) {
            path = new GamePath();
            path.setTelegramId(telegramId);
            path.setOffer(OFFER);
        }
        if ("active".equals(stageKey)) path.setActivePaid(true);
        paths.save(path);
        long amount = GameStageRewardService.WARFACE_STAGES.get(stageKey).exc();
        if ("login".equals(stageKey)) {
            send(telegramId, "🎮 <b>" + GAME + ": вход засчитан</b>\n\n<b>" + gain(amount) + "</b>\n\n"
                    + "Теперь открыт путь бойца на " + DAYS + " дней.\n"
                    + "Первая цель в " + GAME + ": получить " + RANKS[0] + "-е звание. За него " + gain(RANK_EXC[0]) + ".",
                    rows(button("🗺 Мой путь в " + GAME, "gp:path:" + OFFER)));
            return true;
        }
        if ("active".equals(stageKey)) {
            String tail = !created && path.getStepsDone() < RANKS.length && open(path)
                    ? "\n\nОставшиеся звания можно добирать до конца срока." : "";
            send(telegramId, "🏁 <b>" + GAME + ": ты активный игрок</b>\n\nПартнёр это подтвердил.\n<b>" + gain(amount) + "</b>" + tail,
                    rows(button("🗺 Мой путь в " + GAME, "gp:path:" + OFFER)));
            return true;
        }
        return false;
    }

    /** Партнёр отклонил вход или активность: путь закрываем, начисленное остаётся у игрока. */
    public synchronized void decline(String subid) {
        Long telegramId;
        try {
            telegramId = Long.parseLong(String.valueOf(subid).trim());
        } catch (NumberFormatException e) {
            return;
        }
        GamePath path = paths.findByTelegramIdAndOffer(telegramId, OFFER).orElse(null);
        if (path == null || path.isClosed()) return;
        path.setClosed(true);
        path.setPendingFileId(null);
        paths.save(path);
        send(telegramId, "❌ <b>" + GAME + ": путь закрыт</b>\n\nПартнёр не подтвердил игру, поэтому новые звания не принимаем.\n"
                + "Всё, что ты уже получил, остаётся у тебя.", rows(button("📊 Мои лимиты", "wd:cards")));
    }

    // ───────────────────────── игрок ─────────────────────────

    public boolean has(Long telegramId) {
        return find(telegramId) != null;
    }

    /** Строка для «Мои лимиты»; null - пути нет, он закрыт или всё по нему уже получено. */
    public String limitsLine(Long telegramId) {
        GamePath path = find(telegramId);
        if (path == null || path.isClosed()) return null;
        int i = path.getStepsDone();
        boolean ranksLeft = i < RANKS.length && !expired(path);
        if (path.getPendingFileId() == null && !ranksLeft && path.isActivePaid()) return null;
        return "<b>" + GAME + " · путь бойца</b>\n" + (path.getPendingFileId() != null ? "⏳ Проверяем " + RANKS[i] + "-е звание"
                : ranksLeft ? "Цель: " + RANKS[i] + "-е звание · " + gain(RANK_EXC[i])
                : "⏳ Ждём, пока партнёр засчитает активного игрока");
    }

    /** Цель, по которой сейчас можно прислать скриншот; null - присылать нечего. */
    public String awaitingGoal(Long telegramId) {
        GamePath path = find(telegramId);
        if (path == null || blocked(path) != null) return null;
        return "Цель: " + RANKS[path.getStepsDone()] + "-е звание · " + gain(RANK_EXC[path.getStepsDone()]);
    }

    /** true - прошлый скриншот ещё на проверке. */
    public boolean checking(Long telegramId) {
        GamePath path = find(telegramId);
        return path != null && !path.isClosed() && path.getPendingFileId() != null;
    }

    /** Значок шага «Звания» в карточке квеста: ✅ все зачтены, ⏳ скриншот на проверке, null - ничего особенного. */
    public String ranksIcon(Long telegramId) {
        GamePath path = paths.findByTelegramIdAndOffer(telegramId, OFFER).orElse(null);
        if (path == null) return null;
        return path.getStepsDone() >= RANKS.length ? "✅" : path.getPendingFileId() != null ? "⏳" : null;
    }

    /** Кнопки игрока gp:path, gp:shot; back - куда ведёт «Назад» с экрана пути. Возвращает текст всплывающего окна или null. */
    public String onPlayer(AppUser user, String action, String back) {
        Long chatId = user.getTelegramId();
        GamePath path = find(chatId);
        if (path == null) return "Путь откроется, когда партнёр увидит твой вход в игру.";
        if ("shot".equals(action)) {
            String blocked = blocked(path);
            if (blocked != null) return blocked;
            int i = path.getStepsDone();
            bot.awaitPathShot(chatId);
            send(chatId, "📸 <b>" + GAME + ": " + RANKS[i] + "-е звание</b>\n\nПришли скриншот профиля.\nНа нём должны быть видны <b>ник и звание</b>.",
                    rows(button("⬅️ Назад", "gp:back")));
            return null;
        }
        showPath(chatId, path, null, back);
        return null;
    }

    /** Фото игрока для текущей цели. */
    public synchronized void onShot(AppUser user, String fileId, String uniqueId) {
        Long chatId = user.getTelegramId();
        GamePath path = find(chatId);
        if (path == null) return;
        String blocked = blocked(path);
        if (blocked != null) {
            showPath(chatId, path, "⚠️ " + blocked, "wd:cards");
            return;
        }
        String mark = uniqueId + ";";
        if (paths.existsByProofIdsContaining(mark)) {
            send(chatId, "⚠️ <b>Этот скриншот уже присылали</b>\n\nСделай новый скриншот профиля.",
                    rows(button("📸 Отправить заново", "gp:shot:" + OFFER), button("🗺 Мой путь в " + GAME, "gp:path:" + OFFER)));
            return;
        }
        String proofs = (path.getProofIds() == null ? "" : path.getProofIds()) + mark;
        if (proofs.length() > 2000) proofs = proofs.substring(proofs.indexOf(';', proofs.length() - 2000) + 1);
        path.setProofIds(proofs);
        path.setPendingFileId(fileId);
        if (path.getFirstFileId() == null) path.setFirstFileId(fileId);
        path.setLastActivityAt(LocalDateTime.now().withNano(0));
        path.setRemindersSent(0);
        paths.save(path);
        int i = path.getStepsDone();
        send(chatId, "⏳ <b>" + GAME + ": проверяем " + RANKS[i] + "-е звание</b>\n\nНапишем, как посмотрим.",
                rows(button("🗺 Мой путь в " + GAME, "gp:back")));
        for (Long staffId : adminService.allModeratorIds()) sendReviewCard(staffId, path);
    }

    private void showPath(Long chatId, GamePath path, String notice, String back) {
        AppUser user = users.findByTelegramId(chatId).orElse(null);
        if (user == null) return;
        int done = path.getStepsDone();
        long login = stageRewards.paidStageAmount(user.getId(), OFFER, "login");
        long active = stageRewards.paidStageAmount(user.getId(), OFFER, "active");
        long got = login + active;
        for (int i = 0; i < done && i < RANKS.length; i++) got += RANK_EXC[i];
        long total = GameStageRewardService.WARFACE_STAGES.values().stream().mapToLong(GameStageRewardService.Stage::exc).sum();
        for (long v : RANK_EXC) total += v;

        StringBuilder sb = new StringBuilder();
        if (notice != null) sb.append(notice).append("\n\n");
        sb.append("🎮 <b>").append(GAME).append(": твой путь</b>\n\n")
                .append("Уже получено: <b>").append(RubleText.rub(got)).append("</b> из ").append(RubleText.rub(total));
        if (path.isClosed()) sb.append("\nПуть закрыт: партнёр не подтвердил игру.");
        else if (expired(path)) sb.append("\nСрок пути закончился.");
        else sb.append("\nОсталось: ").append(daysLeft(path)).append(" дн.");

        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        if (open(path) && done < RANKS.length) {
            if (path.getPendingFileId() != null) {
                sb.append("\n\n⏳ <b>Проверяем ").append(RANKS[done]).append("-е звание</b>");
            } else {
                sb.append("\n\n<b>Сейчас твоя цель</b>\nПолучи ").append(RANKS[done]).append("-е звание в игре. За него <b>")
                        .append(gain(RANK_EXC[done])).append("</b>.");
                rows.add(List.of(button("📸 Отправить скриншот", "gp:shot:" + OFFER)));
            }
        }
        sb.append("\n\n<b>Уже сделано</b>");
        if (login > 0) sb.append("\n✅ Вход в игру: ").append(RubleText.rub(login));
        for (int i = 0; i < done && i < RANKS.length; i++) sb.append("\n✅ ").append(RANKS[i]).append("-е звание: ").append(RubleText.rub(RANK_EXC[i]));
        int from = done + (open(path) ? 1 : 0);
        if (open(path) && from < RANKS.length) {
            sb.append("\n\n<b>Что дальше</b>");
            for (int i = from; i < RANKS.length; i++) sb.append("\n🔒 ").append(RANKS[i]).append("-е звание: ").append(RubleText.rub(RANK_EXC[i]));
        }
        if (path.isActivePaid()) {
            sb.append("\n\n🏁 <b>Главная награда получена: ").append(RubleText.rub(active)).append("</b>");
        } else if (!path.isClosed()) {
            sb.append("\n\n🏁 <b>Главная награда: ").append(RubleText.rub(GameStageRewardService.WARFACE_STAGES.get("active").exc())).append("</b>\n")
                    .append("Придёт, когда партнёр засчитает тебя активным игроком. Заходи и играй регулярно.");
        }
        rows.add(List.of(button("⬅️ Назад", back), button("🏠 Меню", "menu:main")));
        send(chatId, sb.toString(), keyboards.rowsLayout(rows));
    }

    // ───────────────────────── проверка ─────────────────────────

    private void sendReviewCard(Long staffId, GamePath path) {
        AppUser user = users.findByTelegramId(path.getTelegramId()).orElse(null);
        int from = path.getStepsDone();
        if (user == null || from >= RANKS.length || path.getPendingFileId() == null) return;
        long stamp = path.getLastActivityAt().toEpochSecond(ZoneOffset.UTC);
        String base = path.getId() + ":" + from + ":" + stamp;
        String who = user.getTelegramUsername() != null ? "@" + html(user.getTelegramUsername())
                : "<a href=\"tg://user?id=" + user.getTelegramId() + "\">" + html(String.valueOf(user.getNickname())) + "</a>";
        String caption = "🎖 <b>" + GAME + " · " + RANKS[from] + "-е звание · " + RubleText.rub(RANK_EXC[from]) + "</b>\n\n"
                + "Игрок: " + who + " · <code>" + user.getTelegramId() + "</code>\n"
                + "Уже зачтено званий: " + from + " из " + RANKS.length + "\n\n"
                + "Проверь ник и звание. Кнопка с номером зачтёт все звания до него.";
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        List<InlineKeyboardButton> row = new ArrayList<>();
        for (int to = from; to < RANKS.length; to++) {
            row.add(button("✅ " + RANKS[to], "gp:ok:" + base + ":" + to));
            if (row.size() == 4) {
                rows.add(row);
                row = new ArrayList<>();
            }
        }
        if (!row.isEmpty()) rows.add(row);
        rows.add(List.of(button("❌ Не видно ник", "gp:no:" + base + ":0"), button("❌ Не видно звание", "gp:no:" + base + ":1")));
        rows.add(List.of(button("❌ Звание меньше", "gp:no:" + base + ":2"), button("❌ Чужой скриншот", "gp:no:" + base + ":3")));
        if (path.getFirstFileId() != null && !path.getFirstFileId().equals(path.getPendingFileId())) {
            bot.pathPhoto(staffId, path.getFirstFileId(), "Первый скриншот этого игрока: ник должен совпадать.", null);
        }
        bot.pathPhoto(staffId, path.getPendingFileId(), caption, keyboards.rowsLayout(rows));
    }

    /** /paths: все скриншоты, которые ждут проверки. */
    public void sendPending(Long staffId) {
        List<GamePath> pending = paths.findByPendingFileIdIsNotNull().stream().filter(p -> !p.isClosed()).toList();
        if (pending.isEmpty()) {
            send(staffId, "🎖 Скриншотов на проверке нет.", null);
            return;
        }
        pending.stream().limit(10).forEach(p -> sendReviewCard(staffId, p));
        if (pending.size() > 10) send(staffId, "Показаны 10 из " + pending.size() + ". Проверь их и повтори /paths.", null);
    }

    /** Кнопки проверяющего: gp:ok:{id}:{from}:{stamp}:{to} и gp:no:{id}:{from}:{stamp}:{причина}. Возвращает текст всплывающего окна. */
    public synchronized String onReview(String data) {
        String[] p = data.split(":");
        if (p.length != 6) return "Кнопка устарела";
        GamePath path = paths.findById(Long.parseLong(p[2])).orElse(null);
        int from = Integer.parseInt(p[3]);
        if (path == null || path.isClosed() || path.getPendingFileId() == null || path.getStepsDone() != from
                || path.getLastActivityAt().toEpochSecond(ZoneOffset.UTC) != Long.parseLong(p[4])) {
            return "Уже обработано";
        }
        Long chatId = path.getTelegramId();
        AppUser user = users.findByTelegramId(chatId).orElse(null);
        if (user == null) return "Игрок не найден";
        int arg = Integer.parseInt(p[5]);
        if ("no".equals(p[1])) {
            if (arg < 0 || arg >= REJECT_REASONS.length) return "Кнопка устарела";
            path.setPendingFileId(null);
            path.setLastActivityAt(LocalDateTime.now().withNano(0));
            paths.save(path);
            send(chatId, "❌ <b>" + GAME + ": скриншот не принят</b>\n\n" + REJECT_REASONS[arg]
                            + "\nСделай скриншот профиля, где есть ник и звание.",
                    rows(button("📸 Отправить заново", "gp:shot:" + OFFER), button("🗺 Мой путь в " + GAME, "gp:path:" + OFFER)));
            return "Отклонено";
        }
        if (arg < from || arg >= RANKS.length) return "Кнопка устарела";
        long sum = 0;
        for (int i = from; i <= arg; i++) {
            if (stageRewards.payOnce(user.getId(), "gamestage." + OFFER + ".rank" + RANKS[i] + "." + user.getId(), RANK_EXC[i],
                    GAME + ": " + RANKS[i] + "-е звание")) sum += RANK_EXC[i];
        }
        path.setStepsDone(arg + 1);
        path.setPendingFileId(null);
        path.setLastActivityAt(LocalDateTime.now().withNano(0));
        paths.save(path);
        int next = arg + 1;
        boolean more = next < RANKS.length && open(path);
        send(chatId, "✅ <b>" + GAME + ": " + RANKS[arg] + "-е звание засчитано</b>\n\n<b>" + gain(sum) + "</b>\n\n"
                        + (more ? "Следующая цель: " + RANKS[next] + "-е звание. За него " + gain(RANK_EXC[next]) + "."
                                : path.isActivePaid() ? "Все цели пути выполнены."
                                : "Все звания собраны. Осталась главная награда: заходи и играй, пока партнёр не засчитает тебя активным игроком."),
                rows(button(more ? "➡️ Продолжить путь в " + GAME : "🗺 Мой путь в " + GAME, "gp:path:" + OFFER)));
        return "Зачтено";
    }

    // ───────────────────────── напоминания ─────────────────────────

    /** Раз в день: не больше двух напоминаний о паузе и одно за 3 дня до конца срока. */
    @Scheduled(cron = "0 0 12 * * *", zone = "Europe/Moscow")
    public void remind() {
        LocalDateTime now = LocalDateTime.now();
        for (GamePath path : paths.findByClosedFalse()) {
            try {
                int i = path.getStepsDone();
                if (expired(path) || i >= RANKS.length || path.getPendingFileId() != null) continue;
                String goal = "Цель: " + RANKS[i] + "-е звание, за него " + gain(RANK_EXC[i]) + ".";
                String title;
                if (!path.isDeadlineReminded() && daysLeft(path) <= 3) {
                    title = "⏳ <b>" + GAME + ": до конца пути " + daysLeft(path) + " дн.</b>";
                    path.setDeadlineReminded(true);
                } else if (path.getRemindersSent() < 2
                        && path.getLastActivityAt().isBefore(now.minusDays((long) SILENT_DAYS * (path.getRemindersSent() + 1)))) {
                    title = "🎖 <b>" + GAME + ": путь ждёт тебя</b>";
                    path.setRemindersSent(path.getRemindersSent() + 1);
                } else {
                    continue;
                }
                paths.save(path);
                send(path.getTelegramId(), title + "\n\n" + goal + "\nОсталось: " + daysLeft(path) + " дн.",
                        rows(button("🗺 Мой путь в " + GAME, "gp:path:" + OFFER)));
            } catch (Exception e) {
                log.warn("[GamePath] reminder failed for {}", path.getTelegramId(), e);
            }
        }
    }

    // ───────────────────────── мелочи ─────────────────────────

    /** Путь игрока. Если вход оплачен, а строки пути ещё нет (начислили до появления пути) - создаём. */
    private GamePath find(Long telegramId) {
        GamePath path = paths.findByTelegramIdAndOffer(telegramId, OFFER).orElse(null);
        if (path != null) return path;
        AppUser user = users.findByTelegramId(telegramId).orElse(null);
        if (user == null || settings.findById("gamestage." + OFFER + ".login." + user.getId()).isEmpty()) return null;
        path = new GamePath();
        path.setTelegramId(telegramId);
        path.setOffer(OFFER);
        path.setActivePaid(settings.findById("gamestage." + OFFER + ".active." + user.getId()).isPresent());
        return paths.save(path);
    }

    private String blocked(GamePath path) {
        if (path.isClosed()) return "Путь закрыт";
        if (path.getStepsDone() >= RANKS.length) return "Все звания уже зачтены";
        if (expired(path)) return "Срок пути закончился";
        if (path.getPendingFileId() != null) return "Прошлый скриншот ещё на проверке";
        return null;
    }

    private static boolean expired(GamePath path) {
        return path.getStartedAt().plusDays(DAYS).isBefore(LocalDateTime.now());
    }

    private static boolean open(GamePath path) {
        return !path.isClosed() && !expired(path);
    }

    private static long daysLeft(GamePath path) {
        long hours = Duration.between(LocalDateTime.now(), path.getStartedAt().plusDays(DAYS)).toHours();
        return Math.max(1, (hours + 23) / 24);
    }

    private static String html(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private String gain(long units) {
        return "+" + RubleText.rub(units) + (withdrawBudgetService.sponsorLimitShown() ? " к лимиту" : "");
    }

    private InlineKeyboardButton button(String text, String data) {
        return keyboards.callback(text, data);
    }

    private InlineKeyboardMarkup rows(InlineKeyboardButton... buttons) {
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        for (InlineKeyboardButton b : buttons) rows.add(List.of(b));
        return keyboards.rowsLayout(rows);
    }

    private void send(Long chatId, String text, InlineKeyboardMarkup keyboard) {
        try {
            bot.pathSend(chatId, text, keyboard);
        } catch (Exception e) {
            log.warn("[GamePath] send failed for {}", chatId, e);
        }
    }
}
