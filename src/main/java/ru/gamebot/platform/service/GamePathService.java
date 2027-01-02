package ru.gamebot.platform.service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
 * «Мой путь» (02.01.2027, владелец: как лестница у Freecash). После входа в игру (партнёр прислал первую конверсию) игрок 30 дней
 * проходит ступени и присылает скриншоты: за каждую растёт лимит. «Активный игрок» - главная награда, его подтверждает только
 * партнёр. Warface - звания; остальные (Аллоды, Throne and Liberty, Perfect World, ArcheAge, Lost Ark) - дни в игре (ступень открывается не раньше своего дня). Суммы за ступени выдаются
 * один раз (отметки gamestage.{offer}.rank{N} / day{N}.{userId}).
 */
@Slf4j
@Service
public class GamePathService {

    /** Путь одной игры: marks - номера званий или дней, exc - награда за ступень (100 = 1 ₽). */
    public record Game(String offer, String name, String pathName, boolean days, int[] marks, long[] exc) {
        String key(int i) { return (days ? "day" : "rank") + marks[i]; }
        String label(int i) { return marks[i] + (days ? "-й день в игре" : "-е звание"); }
        int size() { return marks.length; }
        public long total() { return java.util.Arrays.stream(exc).sum(); }
    }

    private static final Map<String, Game> GAMES = new LinkedHashMap<>();
    static {
        GAMES.put("warface", new Game("warface", "Warface", "путь бойца", false,
                new int[] {3, 5, 7, 9, 11, 13, 16, 19}, new long[] {50L, 100L, 150L, 200L, 300L, 400L, 450L, 550L}));   // всего 22 ₽
        GAMES.put("allods", new Game("allods", "Аллоды Онлайн", "путь героя", true,
                new int[] {2, 5, 10}, new long[] {500L, 700L, 800L}));   // всего 20 ₽
        GAMES.put("throne", new Game("throne", "Throne and Liberty", "путь героя", true,
                new int[] {2, 5, 10}, new long[] {300L, 500L, 600L}));   // всего 14 ₽
        GAMES.put("perfectworld", new Game("perfectworld", "Perfect World", "путь героя", true,
                new int[] {2, 5, 10}, new long[] {300L, 400L, 500L}));   // всего 12 ₽
        GAMES.put("archeage", new Game("archeage", "ArcheAge", "путь героя", true,
                new int[] {2, 5, 10}, new long[] {200L, 300L, 500L}));   // всего 10 ₽
        GAMES.put("lostark", new Game("lostark", "Lost Ark", "путь героя", true,
                new int[] {2, 5, 10}, new long[] {200L, 300L, 500L}));   // всего 10 ₽
    }

    private static final int DAYS = 30;
    private static final int SILENT_DAYS = 3;
    private static final ZoneId MOSCOW = ZoneId.of("Europe/Moscow");
    private static final DateTimeFormatter DAY_MONTH = DateTimeFormatter.ofPattern("dd.MM");

    /** Игра с путём или null. */
    public static Game game(String offer) {
        return offer == null ? null : GAMES.get(offer);
    }

    private final GamePathRepository paths;
    private final AppUserRepository users;
    private final AppSettingRepository settings;
    private final GameStageRewardService stageRewards;
    private final WithdrawBudgetService withdrawBudgetService;
    private final AdminService adminService;
    private final KeyboardFactory keyboards;
    private final GamePlatformBot bot;
    private final NotificationGateService notificationGate;

    public GamePathService(GamePathRepository paths, AppUserRepository users, AppSettingRepository settings,
                           @Lazy GameStageRewardService stageRewards, WithdrawBudgetService withdrawBudgetService,
                           AdminService adminService, KeyboardFactory keyboards, @Lazy GamePlatformBot bot,
                           NotificationGateService notificationGate) {
        this.paths = paths;
        this.users = users;
        this.settings = settings;
        this.stageRewards = stageRewards;
        this.withdrawBudgetService = withdrawBudgetService;
        this.adminService = adminService;
        this.keyboards = keyboards;
        this.bot = bot;
        this.notificationGate = notificationGate;
    }

    // ───────────────────────── события партнёра ─────────────────────────

    /** Партнёр прислал этап (login или active). true - игрок уже получил своё сообщение отсюда, общее «шаг засчитан» не нужно. */
    public synchronized boolean onStagePaid(Long telegramId, String offer, String stageKey) {
        Game g = game(offer);
        if (g == null) return false;
        GamePath path = paths.findByTelegramIdAndOffer(telegramId, offer).orElse(null);
        boolean created = path == null;
        if (created) {
            path = new GamePath();
            path.setTelegramId(telegramId);
            path.setOffer(offer);
        }
        if ("active".equals(stageKey)) path.setActivePaid(true);
        paths.save(path);
        long amount = GameStageRewardService.stagesOf(offer).get(stageKey).exc();
        if ("login".equals(stageKey)) {
            String first = g.days()
                    ? "Первая цель: зайди в " + g.name() + " на " + g.marks()[0] + "-й день и пришли скриншот персонажа. За него " + gain(g.exc()[0]) + "."
                    : "Первая цель в " + g.name() + ": получить " + g.label(0) + ". За него " + gain(g.exc()[0]) + ".";
            send(telegramId, "🎮 <b>" + g.name() + ": вход засчитан</b>\n\n<b>" + gain(amount) + "</b>\n\n"
                    + "Теперь открыт " + g.pathName() + " на " + DAYS + " дней.\n" + first,
                    rows(pathButton(g, "🗺 Мой путь в " + g.name())));
            return true;
        }
        if ("active".equals(stageKey)) {
            String tail = !created && path.getStepsDone() < g.size() && open(path) ? "\n\nОставшиеся цели пути можно выполнить до конца срока." : "";
            send(telegramId, "🏁 <b>" + g.name() + ": ты активный игрок</b>\n\nПартнёр это подтвердил.\n<b>" + gain(amount) + "</b>" + tail,
                    rows(pathButton(g, "🗺 Мой путь в " + g.name())));
            return true;
        }
        return false;
    }

    /** Партнёр отклонил вход или активность: путь закрываем, начисленное остаётся у игрока. */
    public synchronized void decline(String subid, String offer) {
        Game g = game(offer);
        if (g == null) return;
        Long telegramId;
        try {
            telegramId = Long.parseLong(String.valueOf(subid).trim());
        } catch (NumberFormatException e) {
            return;
        }
        GamePath path = paths.findByTelegramIdAndOffer(telegramId, offer).orElse(null);
        if (path == null || path.isClosed()) return;
        path.setClosed(true);
        path.setPendingFileId(null);
        paths.save(path);
        send(telegramId, "❌ <b>" + g.name() + ": путь закрыт</b>\n\nПартнёр не подтвердил игру, поэтому новые скриншоты не принимаем.\n"
                + "Всё, что ты уже получил, остаётся у тебя.", rows(button("📊 Мои лимиты", "wd:cards")));
    }

    // ───────────────────────── игрок ─────────────────────────

    public boolean has(Long telegramId, String offer) {
        Game g = game(offer);
        return g != null && find(telegramId, g) != null;
    }

    /** Строки для «Мои лимиты» по играм; пути без того, что ещё можно получить, не показываем. */
    public Map<String, String> limitsLines(Long telegramId) {
        Map<String, String> lines = new LinkedHashMap<>();
        for (Game g : GAMES.values()) {
            GamePath path = find(telegramId, g);
            if (path == null || path.isClosed()) continue;
            int i = path.getStepsDone();
            boolean stepsLeft = i < g.size() && !expired(path);
            if (path.getPendingFileId() == null && !stepsLeft && path.isActivePaid()) continue;
            String line;
            if (path.getPendingFileId() != null) line = "⏳ Проверяем " + g.label(i);
            else if (!stepsLeft) line = "⏳ Ждём, пока партнёр засчитает активного игрока";
            else if (locked(g, path)) line = "Следующий скриншот с " + unlockDate(g, path).format(DAY_MONTH) + " · " + gain(g.exc()[i]);
            else line = "Цель: " + g.label(i) + " · " + gain(g.exc()[i]);
            lines.put(g.offer(), "<b>" + g.name() + " · " + g.pathName() + "</b>\n" + line);
        }
        return lines;
    }

    /** Игры, по которым сейчас можно прислать скриншот, с текстом цели. */
    public Map<String, String> awaitingGoals(Long telegramId) {
        Map<String, String> goals = new LinkedHashMap<>();
        for (Game g : GAMES.values()) {
            GamePath path = find(telegramId, g);
            if (path == null || blocked(g, path) != null) continue;
            int i = path.getStepsDone();
            goals.put(g.offer(), "<b>" + g.name() + "</b> · " + g.label(i) + " · " + gain(g.exc()[i]));
        }
        return goals;
    }

    /** true - прошлый скриншот ещё на проверке. */
    public boolean checking(Long telegramId) {
        return GAMES.values().stream().map(g -> find(telegramId, g))
                .anyMatch(path -> path != null && !path.isClosed() && path.getPendingFileId() != null);
    }

    /** Значок шага пути в карточке квеста: ✅ все зачтены, ⏳ скриншот на проверке, null - ничего особенного. */
    public String stepsIcon(Long telegramId, String offer) {
        Game g = game(offer);
        if (g == null) return null;
        GamePath path = paths.findByTelegramIdAndOffer(telegramId, offer).orElse(null);
        if (path == null) return null;
        return path.getStepsDone() >= g.size() ? "✅" : path.getPendingFileId() != null ? "⏳" : null;
    }

    /** Кнопки игрока gp:path, gp:shot; back - куда ведёт «Назад» с экрана пути. Возвращает текст всплывающего окна или null. */
    public String onPlayer(AppUser user, String offer, String action, String back) {
        Long chatId = user.getTelegramId();
        Game g = game(offer);
        GamePath path = g == null ? null : find(chatId, g);
        if (path == null) return "Путь откроется, когда партнёр увидит твой вход в игру.";
        if ("shot".equals(action)) {
            String blocked = blocked(g, path);
            if (blocked != null) return blocked;
            int i = path.getStepsDone();
            bot.awaitPathShot(chatId, offer);
            send(chatId, "📸 <b>" + g.name() + ": " + g.label(i) + "</b>\n\n"
                            + (g.days() ? "Пришли скриншот персонажа из игры.\nНа нём должны быть видны <b>ник и уровень</b>."
                                        : "Пришли скриншот профиля.\nНа нём должны быть видны <b>ник и звание</b>."),
                    rows(button("⬅️ Назад", "gp:back:" + offer)));
            return null;
        }
        showPath(chatId, g, path, null, back);
        return null;
    }

    /** Фото игрока для текущей цели. */
    public synchronized void onShot(AppUser user, String offer, String fileId, String uniqueId) {
        Long chatId = user.getTelegramId();
        Game g = game(offer);
        GamePath path = g == null ? null : find(chatId, g);
        if (path == null) return;
        String blocked = blocked(g, path);
        if (blocked != null) {
            showPath(chatId, g, path, "⚠️ " + blocked, "wd:cards");
            return;
        }
        String mark = uniqueId + ";";
        if (paths.existsByProofIdsContaining(mark)) {
            send(chatId, "⚠️ <b>Этот скриншот уже присылали</b>\n\nСделай новый скриншот.",
                    rows(button("📸 Отправить заново", "gp:shot:" + offer), pathButton(g, "🗺 Мой путь в " + g.name())));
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
        send(chatId, "⏳ <b>" + g.name() + ": проверяем " + g.label(path.getStepsDone()) + "</b>\n\nНапишем, как посмотрим.",
                rows(button("🗺 Мой путь в " + g.name(), "gp:back:" + offer)));
        for (Long staffId : adminService.allModeratorIds()) sendReviewCard(staffId, path);
    }

    private void showPath(Long chatId, Game g, GamePath path, String notice, String back) {
        AppUser user = users.findByTelegramId(chatId).orElse(null);
        if (user == null) return;
        int done = path.getStepsDone();
        long login = stageRewards.paidStageAmount(user.getId(), g.offer(), "login");
        long active = stageRewards.paidStageAmount(user.getId(), g.offer(), "active");
        long got = login + active;
        for (int i = 0; i < done && i < g.size(); i++) got += g.exc()[i];
        var stages = GameStageRewardService.stagesOf(g.offer());
        long total = stages.values().stream().mapToLong(GameStageRewardService.Stage::exc).sum() + g.total();

        StringBuilder sb = new StringBuilder();
        if (notice != null) sb.append(notice).append("\n\n");
        sb.append("🎮 <b>").append(g.name()).append(": твой путь</b>\n\n")
                .append("Уже получено: <b>").append(RubleText.rub(got)).append("</b> из ").append(RubleText.rub(total));
        if (path.isClosed()) sb.append("\nПуть закрыт: партнёр не подтвердил игру.");
        else if (expired(path)) sb.append("\nСрок пути закончился.");
        else sb.append("\nОсталось: ").append(daysLeft(path)).append(" дн.");

        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        if (open(path) && done < g.size()) {
            if (path.getPendingFileId() != null) {
                sb.append("\n\n⏳ <b>Проверяем ").append(g.label(done)).append("</b>");
            } else if (locked(g, path)) {
                sb.append("\n\n<b>Сейчас твоя цель</b>\nЗаходи в игру. Скриншот за ").append(g.label(done))
                        .append(" можно прислать с <b>").append(unlockDate(g, path).format(DAY_MONTH)).append("</b>. За него <b>")
                        .append(gain(g.exc()[done])).append("</b>.");
            } else {
                sb.append("\n\n<b>Сейчас твоя цель</b>\n")
                        .append(g.days() ? "Зайди в игру и пришли скриншот персонажа" : "Получи " + g.label(done) + " в игре")
                        .append(". За него <b>").append(gain(g.exc()[done])).append("</b>.");
                rows.add(List.of(button("📸 Отправить скриншот", "gp:shot:" + g.offer())));
            }
        }
        sb.append("\n\n<b>Уже сделано</b>");
        if (login > 0) sb.append("\n✅ Вход в игру: ").append(RubleText.rub(login));
        for (int i = 0; i < done && i < g.size(); i++) sb.append("\n✅ ").append(g.label(i)).append(": ").append(RubleText.rub(g.exc()[i]));
        int from = done + (open(path) ? 1 : 0);
        if (open(path) && from < g.size()) {
            sb.append("\n\n<b>Что дальше</b>");
            for (int i = from; i < g.size(); i++) sb.append("\n🔒 ").append(g.label(i)).append(": ").append(RubleText.rub(g.exc()[i]));
        }
        if (path.isActivePaid()) {
            sb.append("\n\n🏁 <b>Главная награда получена: ").append(RubleText.rub(active)).append("</b>");
        } else if (!path.isClosed()) {
            sb.append("\n\n🏁 <b>Главная награда: ").append(RubleText.rub(stages.get("active").exc())).append("</b>\n")
                    .append("Придёт, когда партнёр засчитает тебя активным игроком. Заходи и играй регулярно.");
        }
        rows.add(List.of(button("⬅️ Назад", back), button("🏠 Меню", "menu:main")));
        send(chatId, sb.toString(), keyboards.rowsLayout(rows));
    }

    // ───────────────────────── сайт ─────────────────────────

    /** Ступень на сайте: state - done, now (текущая цель) или lock. */
    public record WebStep(String title, String sum, String state) {}

    /** Экран «Мой путь» на сайте egc-club.online - те же цифры, что в боте. canShoot - можно прислать скриншот сейчас. */
    public record WebPath(String title, String got, String total, String status, String goal, boolean canShoot, String shotHint,
                          List<WebStep> steps, String mainReward, boolean mainPaid) {}

    /** Путь игрока для сайта или null, если по этой игре его нет. */
    public synchronized WebPath webPath(Long telegramId, String offer) {
        Game g = game(offer);
        GamePath path = g == null ? null : find(telegramId, g);
        AppUser user = path == null ? null : users.findByTelegramId(telegramId).orElse(null);
        if (user == null) return null;
        int done = path.getStepsDone();
        long login = stageRewards.paidStageAmount(user.getId(), g.offer(), "login");
        long active = stageRewards.paidStageAmount(user.getId(), g.offer(), "active");
        long got = login + active;
        for (int i = 0; i < done && i < g.size(); i++) got += g.exc()[i];
        var stages = GameStageRewardService.stagesOf(g.offer());
        long total = stages.values().stream().mapToLong(GameStageRewardService.Stage::exc).sum() + g.total();

        String status = path.isClosed() ? "Путь закрыт: партнёр не подтвердил игру."
                : expired(path) ? "Срок пути закончился." : "Осталось: " + daysLeft(path) + " дн.";
        String goal = null;
        if (open(path) && done < g.size()) {
            if (path.getPendingFileId() != null) goal = "Проверяем " + g.label(done) + ". Напишем в Telegram, как посмотрим.";
            else if (locked(g, path)) goal = "Заходи в игру. Скриншот за " + g.label(done) + " можно прислать с "
                    + unlockDate(g, path).format(DAY_MONTH) + ".";
            else goal = (g.days() ? "Зайди в игру и пришли скриншот персонажа." : "Получи " + g.label(done) + " в игре и пришли скриншот профиля.");
        }
        List<WebStep> steps = new ArrayList<>();
        if (login > 0) steps.add(new WebStep("Вход в игру", RubleText.rub(login), "done"));
        for (int i = 0; i < g.size(); i++) {
            String state = i < done ? "done" : i == done && open(path) ? "now" : "lock";
            steps.add(new WebStep(g.label(i), RubleText.rub(g.exc()[i]), state));
        }
        String hint = g.days() ? "На скриншоте должны быть видны ник и уровень." : "На скриншоте должны быть видны ник и звание.";
        return new WebPath("Мой путь в " + g.name(), RubleText.rub(got), RubleText.rub(total), status, goal,
                blocked(g, path) == null, hint, steps,
                RubleText.rub(path.isActivePaid() ? active : stages.get("active").exc()), path.isActivePaid());
    }

    /** Почему сейчас нельзя прислать скриншот с сайта; null - можно. */
    public synchronized String webBlocked(Long telegramId, String offer) {
        Game g = game(offer);
        GamePath path = g == null ? null : find(telegramId, g);
        return path == null ? "Путь откроется, когда партнёр увидит твой вход в игру." : blocked(g, path);
    }

    /** Скриншот с сайта: null - принят и ушёл на проверку, иначе текст отказа. */
    public synchronized String webShot(AppUser user, String offer, String fileId, String uniqueId) {
        String refusal = webBlocked(user.getTelegramId(), offer);
        if (refusal != null) return refusal;
        if (paths.existsByProofIdsContaining(uniqueId + ";")) return "Этот скриншот уже присылали. Сделай новый.";
        onShot(user, offer, fileId, uniqueId);
        return null;
    }

    // ───────────────────────── проверка ─────────────────────────

    private void sendReviewCard(Long staffId, GamePath path) {
        Game g = game(path.getOffer());
        AppUser user = users.findByTelegramId(path.getTelegramId()).orElse(null);
        int from = path.getStepsDone();
        if (g == null || user == null || from >= g.size() || path.getPendingFileId() == null) return;
        long stamp = path.getLastActivityAt().toEpochSecond(ZoneOffset.UTC);
        String base = path.getId() + ":" + from + ":" + stamp;
        String who = user.getTelegramUsername() != null ? "@" + html(user.getTelegramUsername())
                : "<a href=\"tg://user?id=" + user.getTelegramId() + "\">" + html(String.valueOf(user.getNickname())) + "</a>";
        String what = g.days() ? "уровень" : "звание";
        String caption = "🎖 <b>" + g.name() + " · " + g.label(from) + " · " + RubleText.rub(g.exc()[from]) + "</b>\n\n"
                + "Игрок: " + who + " · <code>" + user.getTelegramId() + "</code>\n"
                + "Уже зачтено: " + from + " из " + g.size() + "\n\n"
                + (g.days() ? "Проверь ник и уровень: он должен быть не ниже прошлого и расти." : "Проверь ник и звание. Кнопка с номером зачтёт все звания до него.");
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        if (g.days()) {
            rows.add(List.of(button("✅ Зачесть", "gp:ok:" + base + ":" + from)));
        } else {
            List<InlineKeyboardButton> row = new ArrayList<>();
            for (int to = from; to < g.size(); to++) {
                row.add(button("✅ " + g.marks()[to], "gp:ok:" + base + ":" + to));
                if (row.size() == 4) {
                    rows.add(row);
                    row = new ArrayList<>();
                }
            }
            if (!row.isEmpty()) rows.add(row);
        }
        rows.add(List.of(button("❌ Не видно ник", "gp:no:" + base + ":0"), button("❌ Не видно " + what, "gp:no:" + base + ":1")));
        rows.add(List.of(button(g.days() ? "❌ Уровень не вырос" : "❌ Звание меньше", "gp:no:" + base + ":2"), button("❌ Чужой скриншот", "gp:no:" + base + ":3")));
        String previous = g.days() ? path.getLastFileId() : path.getFirstFileId();
        if (previous != null && !previous.equals(path.getPendingFileId())) {
            bot.pathPhoto(staffId, previous, g.days() ? "Прошлый зачтённый скриншот этого игрока: ник тот же, уровень был ниже или такой же."
                    : "Первый скриншот этого игрока: ник должен совпадать.", null);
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
        Game g = game(path.getOffer());
        if (g == null) return "Кнопка устарела";
        Long chatId = path.getTelegramId();
        AppUser user = users.findByTelegramId(chatId).orElse(null);
        if (user == null) return "Игрок не найден";
        int arg = Integer.parseInt(p[5]);
        if ("no".equals(p[1])) {
            String what = g.days() ? "уровень" : "звание";
            String[] reasons = {"Не видно ник.", "Не видно " + what + ".",
                    g.days() ? "Уровень не вырос с прошлого раза. Поиграй и пришли новый скриншот." : "Звание на скриншоте пока меньше нужного.",
                    "Это не твой профиль или не тот скриншот."};
            if (arg < 0 || arg >= reasons.length) return "Кнопка устарела";
            path.setPendingFileId(null);
            path.setLastActivityAt(LocalDateTime.now().withNano(0));
            paths.save(path);
            send(chatId, "❌ <b>" + g.name() + ": скриншот не принят</b>\n\n" + reasons[arg]
                            + "\nНа скриншоте должны быть видны ник и " + what + ".",
                    rows(button("📸 Отправить заново", "gp:shot:" + g.offer()), pathButton(g, "🗺 Мой путь в " + g.name())));
            return "Отклонено";
        }
        if (arg < from || arg >= g.size() || g.days() && arg != from) return "Кнопка устарела";
        long sum = 0;
        for (int i = from; i <= arg; i++) {
            if (stageRewards.payOnce(user.getId(), "gamestage." + g.offer() + "." + g.key(i) + "." + user.getId(), g.exc()[i],
                    g.name() + ": " + g.label(i))) sum += g.exc()[i];
        }
        path.setStepsDone(arg + 1);
        path.setLastFileId(path.getPendingFileId());
        path.setLastDoneAt(path.getLastActivityAt());   // когда прислан: долгая проверка не отодвигает следующий срок
        path.setPendingFileId(null);
        path.setLastActivityAt(LocalDateTime.now().withNano(0));
        path.setRemindersSent(0);
        paths.save(path);
        int next = arg + 1;
        boolean more = next < g.size() && open(path);
        String tail;
        if (more && locked(g, path)) tail = "Следующая цель: " + g.label(next) + ". Скриншот можно прислать с " + unlockDate(g, path).format(DAY_MONTH) + ", за него " + gain(g.exc()[next]) + ".";
        else if (more) tail = "Следующая цель: " + g.label(next) + ". За него " + gain(g.exc()[next]) + ".";
        else if (path.isActivePaid()) tail = "Все цели пути выполнены.";
        else tail = "Все цели пути собраны. Осталась главная награда: заходи и играй, пока партнёр не засчитает тебя активным игроком.";
        send(chatId, "✅ <b>" + g.name() + ": " + g.label(arg) + " засчитано</b>\n\n<b>" + gain(sum) + "</b>\n\n" + tail,
                rows(pathButton(g, more ? "➡️ Продолжить путь в " + g.name() : "🗺 Мой путь в " + g.name())));
        return "Зачтено";
    }

    // ───────────────────────── напоминания ─────────────────────────

    /** Раз в день: не больше двух напоминаний о паузе и одно за 3 дня до конца срока; путь по дням напоминает, когда ступень открылась. */
    @Scheduled(cron = "0 0 12 * * *", zone = "Europe/Moscow")
    public void remind() {
        LocalDateTime now = LocalDateTime.now();
        for (GamePath path : paths.findByClosedFalse()) {
            try {
                Game g = game(path.getOffer());
                if (g == null) continue;
                int i = path.getStepsDone();
                if (expired(path) || i >= g.size() || path.getPendingFileId() != null || locked(g, path)) continue;
                String goal = "Цель: " + g.label(i) + ", за него " + gain(g.exc()[i]) + ".";
                String title;
                if (!path.isDeadlineReminded() && daysLeft(path) <= 3) {
                    title = "⏳ <b>" + g.name() + ": до конца пути " + daysLeft(path) + " дн.</b>";
                    path.setDeadlineReminded(true);
                } else if (g.days() && path.getRemindersSent() == 0) {
                    title = "📸 <b>" + g.name() + ": сегодня можно прислать скриншот</b>";
                    path.setRemindersSent(1);
                } else if (path.getRemindersSent() < 2
                        && path.getLastActivityAt().isBefore(now.minusDays((long) SILENT_DAYS * (path.getRemindersSent() + 1)))) {
                    title = "🎖 <b>" + g.name() + ": путь ждёт тебя</b>";
                    path.setRemindersSent(path.getRemindersSent() + 1);
                } else {
                    continue;
                }
                AppUser user = users.findByTelegramId(path.getTelegramId()).orElse(null);
                if (user == null || !notificationGate.tryAcquire(user, NudgeType.GAME_PATH)) continue; // до отметки: повтор завтра
                paths.save(path);
                send(path.getTelegramId(), title + "\n\n" + goal + "\nОсталось: " + daysLeft(path) + " дн.",
                        rows(pathButton(g, "🗺 Мой путь в " + g.name())));
            } catch (Exception e) {
                log.warn("[GamePath] reminder failed for {}", path.getTelegramId(), e);
            }
        }
    }

    // ───────────────────────── мелочи ─────────────────────────

    /** Путь игрока. Если вход оплачен, а строки пути ещё нет (начислили до появления пути) - создаём. */
    private GamePath find(Long telegramId, Game g) {
        GamePath path = paths.findByTelegramIdAndOffer(telegramId, g.offer()).orElse(null);
        if (path != null) return path;
        AppUser user = users.findByTelegramId(telegramId).orElse(null);
        if (user == null || settings.findById("gamestage." + g.offer() + ".login." + user.getId()).isEmpty()) return null;
        path = new GamePath();
        path.setTelegramId(telegramId);
        path.setOffer(g.offer());
        path.setActivePaid(settings.findById("gamestage." + g.offer() + ".active." + user.getId()).isPresent());
        return paths.save(path);
    }

    private String blocked(Game g, GamePath path) {
        if (path.isClosed()) return "Путь закрыт";
        if (path.getStepsDone() >= g.size()) return "Все цели пути уже зачтены";
        if (expired(path)) return "Срок пути закончился";
        if (path.getPendingFileId() != null) return "Прошлый скриншот ещё на проверке";
        if (locked(g, path)) return "Скриншот можно прислать с " + unlockDate(g, path).format(DAY_MONTH);
        return null;
    }

    /** Путь по дням: ступень открывается в свой день от входа и не раньше нужной паузы после прошлого скриншота. */
    private static LocalDate unlockDate(Game g, GamePath path) {
        int i = path.getStepsDone();
        LocalDate date = moscowDate(path.getStartedAt()).plusDays(g.marks()[i] - 1L);
        if (i > 0 && path.getLastDoneAt() != null) {
            LocalDate afterPrevious = moscowDate(path.getLastDoneAt()).plusDays(g.marks()[i] - g.marks()[i - 1]);
            if (afterPrevious.isAfter(date)) date = afterPrevious;
        }
        return date;
    }

    private static boolean locked(Game g, GamePath path) {
        return g.days() && path.getStepsDone() < g.size() && LocalDate.now(MOSCOW).isBefore(unlockDate(g, path));
    }

    private static LocalDate moscowDate(LocalDateTime serverTime) {
        return serverTime.atZone(ZoneId.systemDefault()).withZoneSameInstant(MOSCOW).toLocalDate();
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

    private InlineKeyboardButton pathButton(Game g, String text) {
        return keyboards.callback(text, "gp:path:" + g.offer());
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
