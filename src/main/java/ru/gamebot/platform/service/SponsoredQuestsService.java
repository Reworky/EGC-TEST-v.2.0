package ru.gamebot.platform.service;

import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import ru.gamebot.platform.domain.enums.SubmissionStatus;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.model.Quest;
import ru.gamebot.platform.domain.model.QuestSubmission;

/** Разделы спонсорских квестов и суммы «до N ₽» (15.11.2026): общий источник для мини-аппа; бот берёт список разделов и правило раздела отсюда же.
 *  Сумма считается персонально: квесты, уже выполненные игроком (последняя заявка одобрена), в неё не входят. */
@Service
@RequiredArgsConstructor
public class SponsoredQuestsService {

    /** Раздел: ключ, подпись кнопки, название в заголовке. Порядок - как на экране. */
    public record Category(String key, String label, String title) { }

    /** Огонёк «новое» у спонсорских квестов считаем только с 02.12.2026 (владелец): квесты, добавленные раньше, им не отмечаются. */
    private static final java.time.LocalDateTime FIRE_SINCE = java.time.LocalDateTime.of(2026, 12, 2, 0, 0);

    /** Новый спонсорский квест для огонька: создан не раньше FIRE_SINCE и не старше 7 дней, либо действует ручная подсветка. */
    public static boolean isFresh(Quest q) {
        java.time.LocalDateTime now = java.time.LocalDateTime.now();
        if (q.getHighlightNewUntil() != null && q.getHighlightNewUntil().isAfter(now)) return true;
        return q.getCreatedAt() != null && !q.getCreatedAt().isBefore(FIRE_SINCE) && q.getCreatedAt().isAfter(now.minusDays(7));
    }

    public static final List<Category> CATEGORIES = List.of(
            new Category("games", "🎮 Игровые партнёры", "Игровые партнёры"), // 12.12.2026 (владелец): первым в списке разделов
            new Category("debit", "💳 Дебетовые карты", "Дебетовые карты"),
            new Category("credit", "🏦 Кредитные карты", "Кредитные карты"),
            new Category("mobile", "📱 Мобильная связь", "Мобильная связь"),
            new Category("services", "🛍️ Подписки и сервисы", "Подписки и сервисы")); // 21.12.2026 (владелец): вместо «Подработки»

    /** Раздел спонсорского квеста: партнёрские миссии банка - по ключу (Т-Мобайл - связь, Совкомбанк и ОТП кредитка - кредитные карты, остальные - дебетовые карты); остальные - по словам в названии
     *  («кредит», «подработ», «связь»/«SIM»/«тариф»/«Мегафон», «дебетов»); всё прочее (CPI-офферы, приложения, игры) - «Игровые партнёры». */
    public static String categoryOf(Quest q) {
        if ("yandexplus".equals(q.getExternalOfferId())) return "services";
        PartnerMission pm = PartnerMissions.forQuest(q);
        if (pm != null) return "tmobile".equals(pm.key()) ? "mobile" : ("sovcom".equals(pm.key()) || "otpcredit".equals(pm.key()) || "tbankcredit".equals(pm.key()) || "vtbcredit".equals(pm.key())) ? "credit" : "debit";
        String t = ((q.getTitle() == null ? "" : q.getTitle()) + " " + (q.getGameName() == null ? "" : q.getGameName())).toLowerCase(java.util.Locale.ROOT);
        if (t.contains("кредит")) return "credit";
        if (t.contains("связь") || t.contains("тариф") || t.contains("мегафон") || t.contains("оператор") || t.matches("(?s).*\\bsim\\b.*")) return "mobile";
        if (t.contains("дебетов")) return "debit";
        return "games";
    }

    private final QuestService questService;
    private final EksiPicksService eksiPicksService;
    private final GameStageRewardService gameStageRewardService;
    private final WithdrawBudgetService withdrawBudgetService;

    public List<Quest> activeQuests() {
        return questService.findAllSponsored().stream().filter(Quest::isActive).toList();
    }

    /** Квесты, доступные игроку по стране (30.12.2026: на сайте и в мини-аппе как в боте). Без игрока не показываем только War Thunder, Enlisted и Crossout. */
    public List<Quest> visibleFor(AppUser user, List<Quest> quests) {
        return quests.stream().filter(q -> user == null ? !ForeignGames.isForeign(q) : GeoRules.allowed(user, q)).toList();
    }

    /** Квесты, которые игрок ещё не выполнил (последняя заявка не одобрена). */
    public List<Quest> notDone(AppUser user, List<Quest> quests) {
        return notDone(questService.getLatestSubmissions(user, quests), quests);
    }

    /** То же по уже загруженным последним заявкам (getLatestSubmissions): экран разделов считает их один раз на все разделы. */
    private static List<Quest> notDone(java.util.Map<Long, QuestSubmission> latest, List<Quest> quests) {
        List<Quest> out = new ArrayList<>();
        for (Quest q : quests) {
            QuestSubmission s = latest.get(q.getId());
            if (s != null && s.getStatus() == SubmissionStatus.APPROVED) continue;
            out.add(q);
        }
        return out;
    }

    /** Сумма рублей «до N ₽» (общая для бота и мини-аппа) по ВСЕМ позициям спонсорских квестов (27.11.2026, владелец): выплаты банков и клуба, скины по сумме из карточки
     *  («любой другой скин до N ₽»), награды в EXC/EXCASH (банковских миссий, игровых партнёров со всеми этапами и доплатами, остальных спонсорских квестов) по курсу 100 = 1 ₽. */
    public long bankRub(AppUser user, List<Quest> quests) {
        long sum = 0;
        long exc = 0;
        for (Quest q : quests) {
            PartnerMission pm = PartnerMissions.forQuest(q);
            if (pm != null) {
                sum += PartnerMissions.rubReward(pm) + QuestSkinService.skinRub(pm);
                // компенсация траты уже внутри rubReward, здесь только награда за отчёт и бонус после выплаты банка
                exc += pm.rewardExc() + pm.bonusExc();
            } else {
                exc += gameStageRewardService.remainingMaxExc(q, user == null ? null : user.getId());
            }
        }
        // копейки складываем вместе и отбрасываем остаток один раз: «до N ₽» не должно обещать больше, чем есть
        return sum + exc / 100;
    }

    /** «В обработке» на лету (17.12.2026, владелец): максимум «до N ₽» по взятым и ещё не засчитанным партнёрским квестам игрока, в единицах баланса (100 = 1 ₽).
     *  Ничего не начисляет: отменил квест или истёк срок - сумма уходит, взял снова - возвращается. Засчитанные (APPROVED) квесты сюда не входят: их ждущая сумма в QuestService.pendingClubExcash. */
    public long takenPromiseUnits(AppUser user) {
        return takenPromiseUnits(user, false);
    }

    /** Сколько лимита вывода ещё ждёт подтверждения партнёра по взятым квестам «только лимит». */
    public long limitPendingUnits(AppUser user) {
        return takenPromiseUnits(user, true) + questService.heldGameUnits(user);
    }

    private long takenPromiseUnits(AppUser user, boolean limitOnly) {
        long sum = 0;
        java.util.Set<Long> seen = new java.util.HashSet<>();
        for (QuestSubmission sb : questService.getUserSubmissions(user)) {
            Quest q = sb.getQuest();
            if (q == null || !q.isActive() || !seen.add(q.getId())) continue;
            if (!SponsorBalanceService.isSponsorBalanceQuest(q)) continue;
            if (isBankCardApplication(q)) continue; // заявка на карту: деньги платит банк на карту, не в кошелёк клуба
            if (withdrawBudgetService.limitOnly(q) != limitOnly) continue;
            if (sb.getStatus() == SubmissionStatus.DRAFT && questService.isExpired(sb)) continue;
            if (sb.getBankDeclinedAt() != null) continue;
            sum += bankRub(user, List.of(q)) * 100L;
        }
        return sum;
    }

    /** Всё, что у игрока «В обработке»: обещанное по взятым квестам плюс ждущее подтверждения партнёра по засчитанным. */
    public long inProcessingUnits(AppUser user) {
        return questService.pendingClubExcash(user) + takenPromiseUnits(user);
    }

    /** Заявка на карту при замке вывода (схема «карта = вывод»): выплата банка идёт на карту игрока, в «В обработке» не показывается. */
    public boolean isBankCardApplication(Quest q) {
        try {
            if (q == null || !withdrawBudgetService.lockOn()) return false;
            PartnerMission pm = PartnerMissions.forQuest(q);
            return pm != null && withdrawBudgetService.missionBudgetRub(pm) > 0; // 21.12.2026: любая карта с бюджетом (как isBankCardQuest в боте), раньше только ОТП
        } catch (Exception e) {
            return false;
        }
    }

    /** Есть ли среди квестов награда-скин (поле premium в ответе мини-аппу осталось с прежним именем). */
    public static boolean hasPremium(List<Quest> quests) {
        for (Quest q : quests) {
            PartnerMission pm = PartnerMissions.forQuest(q);
            if (QuestSkinService.isSkinQuest(pm)) return true;
        }
        return false;
    }

    /** Сумма «до N ₽» по всем активным квестам, которые игрок ещё не выполнил. */
    public long prizeRub(AppUser user) {
        return bankRub(user, notDone(user, visibleFor(user, activeQuests())));
    }

    /** done - сколько квестов раздела игрок уже выполнил (03.12.2026): мини-апп показывает «осталось N». */
    public record CategoryView(String key, String label, String title, int count, long prizeRub, boolean premium, int done) { }

    /** «🤝 Экси рекомендует»: партнёрские рекомендации без наград EXC. */
    public record PickView(String key, String title, String description, String buttonLabel, String url, String adLabel) { }

    /** needsCountry - страна игрока неизвестна: карты и игры скрыты, пока он не выберет её в боте. */
    public record Overview(long prizeRub, List<CategoryView> categories, List<PickView> picks, boolean needsCountry) { }

    public Overview overview(AppUser user) {
        List<Quest> active = visibleFor(user, activeQuests());
        java.util.Map<Long, QuestSubmission> latest = questService.getLatestSubmissions(user, active);
        List<CategoryView> cats = new ArrayList<>();
        for (Category c : CATEGORIES) {
            List<Quest> inside = active.stream().filter(q -> c.key().equals(categoryOf(q))).toList();
            List<Quest> left = notDone(latest, inside);
            cats.add(new CategoryView(c.key(), c.label(), c.title(), inside.size(), bankRub(user, left), hasPremium(left), inside.size() - left.size()));
        }
        // «Экси рекомендует» убран 03.12.2026 (владелец): поле оставлено пустым для старых версий мини-аппа
        List<PickView> picks = List.of();
        return new Overview(bankRub(user, notDone(latest, active)), cats, picks, user != null && GeoRules.needsCountry(user));
    }
}
