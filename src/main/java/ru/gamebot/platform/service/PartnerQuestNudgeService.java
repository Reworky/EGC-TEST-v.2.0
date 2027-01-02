package ru.gamebot.platform.service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import ru.gamebot.platform.domain.enums.SubmissionStatus;
import ru.gamebot.platform.domain.model.AppSetting;
import ru.gamebot.platform.domain.model.QuestSubmission;
import ru.gamebot.platform.domain.repository.AppSettingRepository;
import ru.gamebot.platform.domain.repository.LeadgidConversionRepository;
import ru.gamebot.platform.domain.repository.PartnerQuestEventRepository;
import ru.gamebot.platform.domain.repository.QuestSubmissionRepository;
import ru.gamebot.platform.event.PartnerQuestDigestEvent;
import ru.gamebot.platform.event.PartnerQuestNudgeEvent;

/** Напоминания после «Взять» по картам со ссылкой на лендинг: все дебетовые и кредитные миссии (13.12.2026: раньше только ОТП; этапов в боте нет, менеджер не упоминается; тексты - onPartnerQuestNudge в боте, до 30 сообщений за проход). Прежнее описание (10.11.2026, владелец):
 *  Игроку (до трёх, только 10:00-22:00 по Москве, общий лимит уведомлений): 1) взял, но не нажал «Начать» - через 3 часа; 2) нажал «Начать», первая часть не проверена - через сутки после нажатия;
 *  3) последнее - через 3 суток после взятия. Окна узкие нарочно (бэклог): заявка, у которой окно уже прошло, напоминание не получит.
 *  Менеджерам: сводка в 11:00 по Москве (мгновенное уведомление при нажатии «Начать» - в боте). Флаги в app_settings: pq.nudge.player.enabled, pq.nudge.mgr.enabled (по умолчанию включены). */
@Slf4j
@Service
@RequiredArgsConstructor
public class PartnerQuestNudgeService {

    public static final String PLAYER_KEY = "pq.nudge.player.enabled";
    public static final String MGR_KEY = "pq.nudge.mgr.enabled";
    private static final String DIGEST_LAST_KEY = "pq.digest.last";
    private static final String SINCE_KEY = "pq.nudge.since";
    static final int BIT_NO_CLICK = 16;
    static final int BIT_ASK = 32;
    static final int BIT_LAST = 64;
    static final int BIT_ACT_1 = 128;
    static final int BIT_ACT_2 = 256;
    static final int BIT_ACT_3 = 512;
    /** Игрок нажал «Уже сделал» - о действии больше не напоминаем. */
    static final int BIT_ACT_DONE = 1024;
    private static final ZoneId MSK = ZoneId.of("Europe/Moscow");
    private static final int SEND_FROM_HOUR_MSK = 10;
    private static final int SEND_UNTIL_HOUR_MSK = 22;
    private static final int DIGEST_HOUR_MSK = 11;
    private static final int MAX_PER_TICK = 30;

    private final QuestSubmissionRepository submissionRepository;
    private final PartnerQuestEventRepository eventRepository;
    private final LeadgidConversionRepository leadgidRepository;
    private final AppSettingRepository settingRepository;
    private final NotificationGateService notificationGate;
    private final NudgeLaunch nudgeLaunch;
    private final ApplicationEventPublisher eventPublisher;

    public record Row(Long submissionId, String nickname, String username, String status, long days, String quest) { }

    /** Взятие спонсорского квеста за последние сутки. */
    public record Take(Long telegramId, String quest, String nickname, String username, boolean cancelled) { }

    public record Digest(int noClick, int clickedStale, int waitingBank, int bankDue, List<Row> rows, List<Take> takes) {
        public int total() { return noClick + clickedStale + waitingBank; }
    }

    public boolean playerEnabled() { return flag(PLAYER_KEY); }

    public boolean managerEnabled() { return flag(MGR_KEY); }

    public void setFlag(String key, boolean on) {
        AppSetting s = settingRepository.findById(key).orElseGet(AppSetting::new);
        s.setKey(key);
        s.setValue(on ? "true" : "false");
        settingRepository.save(s);
    }

    private boolean flag(String key) {
        return settingRepository.findById(key).map(AppSetting::getValue).map(v -> !"false".equalsIgnoreCase(v.trim())).orElse(true);
    }

    /** Заявка нового флоу (менеджер ведёт лично): игрок не проходил этапы в боте. */
    private static boolean isManagerFlow(QuestSubmission s) {
        return s.getMissionStep() <= 1 && s.getCardActivatedOn() == null && s.getPurchaseReportedOn() == null;
    }

    @Scheduled(fixedDelay = 1_800_000, initialDelay = 240_000)
    public void sendNudges() {
        int hour = ZonedDateTime.now(MSK).getHour();
        if (hour < SEND_FROM_HOUR_MSK || hour >= SEND_UNTIL_HOUR_MSK || !playerEnabled()) return;
        LocalDateTime now = LocalDateTime.now();
        // 13.12.2026 (владелец): этапов в боте нет, только ссылка на лендинг; три напоминания после «Взять» по всем картам со ссылкой (дебетовые и кредитные).
        // Не больше MAX_PER_TICK за проход: на первом запуске у части банков уже есть открытые заявки, залпа быть не должно.
        java.util.Set<String> games = new java.util.LinkedHashSet<>();
        for (PartnerMission pm : PartnerMissions.ALL) {
            if (pm.applyLink() != null) games.add(pm.gameName());
        }
        // Только заявки, взятые после первого запуска этой версии: за прошлые (упущенные) напоминания не шлём (владелец, 13.12.2026)
        LocalDateTime since = nudgesSince(now);
        int budget = MAX_PER_TICK;
        for (String game : games) {
            for (QuestSubmission s : submissionRepository.findPartnerMissionOpen(game, now.minusDays(8))) {
                if (budget <= 0) return;
                try {
                    if (s.getStatus() != SubmissionStatus.DRAFT || !isManagerFlow(s) || s.getUser() == null || s.getUser().isBlocked() || s.getCreatedAt() == null || s.getCreatedAt().isBefore(since)) continue;
                    PartnerMission pm = PartnerMissions.forQuest(s.getQuest());
                    if (pm == null || pm.applyLink() == null) continue;
                    if (!s.getQuest().isActive()) continue; // квест выключен (оффер остановлен): не зовём оформлять
                    // По заявке уже пришла конверсия от партнёрки (любой статус): игрок оформил карту, «оформи заявку» не шлём (владелец, 25.12.2026)
                    if (leadgidRepository.existsBySubmissionId(s.getId())) continue;
                    int sent = s.getMissionRemindersSent();
                    Duration age = Duration.between(s.getCreatedAt(), now);
                    boolean ok = false;
                    if ((sent & BIT_LAST) == 0 && age.toDays() >= 3 && age.toDays() <= 6) {
                        ok = deliver(s, BIT_LAST | BIT_ASK | BIT_NO_CLICK, PartnerQuestNudgeEvent.KIND_LAST); // пропущенные ранние не догоняем
                    } else if ((sent & BIT_ASK) == 0 && age.toHours() >= 24 && age.toDays() <= 3) {
                        ok = deliver(s, BIT_ASK | BIT_NO_CLICK, PartnerQuestNudgeEvent.KIND_ASK);
                    } else if ((sent & BIT_NO_CLICK) == 0 && age.toHours() >= 3 && age.toHours() < 24) {
                        ok = deliver(s, BIT_NO_CLICK, PartnerQuestNudgeEvent.KIND_NO_CLICK);
                    }
                    if (ok) budget--;
                } catch (Exception e) {
                    log.warn("Failed to process partner quest nudge for submission {}", s.getId(), e);
                }
            }
        }
    }

    /** Что сделать по карте: ключ банка -> фраза после «Осталось». Нет в списке - действие не нужно или напомнить нечем. */
    public static String cardAction(String key) {
        return switch (key) {
            case "otp" -> "сделать по карте ОТП одну покупку от 100 ₽ одной операцией";
            case "vtb" -> "потратить по карте ВТБ 1 000 ₽ в сумме, можно несколькими покупками";
            case "alfa" -> "оплатить картой Альфа-Банка любую покупку";
            case "fora" -> "пополнить карту Фора-Банка и сделать одну покупку от 500 ₽";
            case "psb" -> "сделать по карте ПСБ одну покупку от 1 000 ₽";
            case "ubrr" -> "сделать по карте УБРиР одну покупку от 1 000 ₽";
            case "renessans" -> "потратить по карте Ренессанс Банка 1 000 ₽ в сумме (переводы и СБП не считаются)";
            case "mtsmoney" -> "сделать пластиковой картой МТС Деньги покупку от 500 ₽";
            case "tbankblack" -> "активировать карту Black в приложении Т-Банка и сделать первую операцию на любую сумму";
            case "tbankcredit" -> "активировать кредитную карту Т-Банка и сделать по ней операцию";
            case "otpcredit" -> "сделать по кредитной карте ОТП одну покупку от 1 000 ₽";
            case "vtbcredit" -> "сделать по кредитной карте ВТБ расходную операцию от 2 000 ₽";
            default -> null;
        };
    }

    /** Срок действия для игрока; пусто, если банк его не называет. */
    public static String cardActionDeadline(String key) {
        return switch (key) {
            case "otp", "vtb", "alfa", "fora", "ubrr", "renessans" -> "Успей в течение 30 дней после получения карты.";
            case "psb", "mtsmoney" -> "Успей в течение 60 дней с заявки.";
            case "otpcredit" -> "Успей в течение 90 дней после заявки.";
            default -> "Не откладывай: у банка есть срок на это.";
        };
    }

    /** Через сколько дней после взятия квеста напоминать уже поздно. */
    private static int cardActionWindowDays(String key) {
        return switch (key) {
            case "otpcredit" -> 90;
            case "psb", "mtsmoney" -> 60;
            default -> 30;
        };
    }

    /** Напоминания о действии по карте (28.12.2026): заявка у банка «на проверке» - значит, карта оформлена, а действие может быть не сделано.
     *  Через 1, 10 и 23 дня после первой такой конверсии. Накопившимся уходит одно сообщение (пройденные шаги помечаются разом), после срока - ничего. */
    @Scheduled(fixedDelay = 1_800_000, initialDelay = 270_000)
    public void sendActionReminders() {
        int hour = ZonedDateTime.now(MSK).getHour();
        if (hour < SEND_FROM_HOUR_MSK || hour >= SEND_UNTIL_HOUR_MSK || !playerEnabled()) return;
        LocalDateTime now = LocalDateTime.now();
        java.util.Map<Long, LocalDateTime> firstSeen = new java.util.HashMap<>();
        for (var c : leadgidRepository.findByStatusNormAndSubmissionIdIsNotNull(ru.gamebot.platform.domain.model.LeadgidConversion.PENDING)) {
            firstSeen.merge(c.getSubmissionId(), c.getCreatedAt(), (a, b) -> a.isBefore(b) ? a : b);
        }
        int budget = MAX_PER_TICK;
        for (var entry : firstSeen.entrySet()) {
            if (budget <= 0) return;
            try {
                long days = Duration.between(entry.getValue(), now).toDays();
                int bit = days >= 23 ? BIT_ACT_3 : days >= 10 ? BIT_ACT_2 : days >= 1 ? BIT_ACT_1 : 0;
                if (bit == 0) continue;
                QuestSubmission s = submissionRepository.findWithUserAndQuestById(entry.getKey()).orElse(null);
                if (s == null || s.getUser() == null || s.getUser().isBlocked() || s.getCreatedAt() == null) continue;
                int sent = s.getMissionRemindersSent();
                if ((sent & (bit | BIT_ACT_DONE)) != 0) continue;
                // Накопившимся до деплоя, кому о действии ещё ни разу не писали, не пишем (02.01.2027, владелец)
                if (entry.getValue().isBefore(nudgeLaunch.since()) && (sent & (BIT_ACT_1 | BIT_ACT_2 | BIT_ACT_3)) == 0) continue;
                if (s.getStatus() == SubmissionStatus.REJECTED || s.getStatus() == SubmissionStatus.CANCELLED
                        || s.getBonusPaidAt() != null || s.getBankDeclinedAt() != null) continue;
                if (leadgidRepository.existsBySubmissionIdAndStatusNorm(s.getId(), ru.gamebot.platform.domain.model.LeadgidConversion.APPROVED)) continue;
                PartnerMission pm = PartnerMissions.forQuest(s.getQuest());
                if (pm == null || cardAction(pm.key()) == null) continue;
                if (s.getCreatedAt().plusDays(cardActionWindowDays(pm.key())).isBefore(now)) continue;
                int passed = bit == BIT_ACT_3 ? BIT_ACT_1 | BIT_ACT_2 | BIT_ACT_3 : bit == BIT_ACT_2 ? BIT_ACT_1 | BIT_ACT_2 : BIT_ACT_1;
                if (deliver(s, passed, PartnerQuestNudgeEvent.KIND_ACTION)) budget--;
            } catch (Exception e) {
                log.warn("Failed to send card action reminder for submission {}", entry.getKey(), e);
            }
        }
    }

    /** Кнопка «Уже сделал»; false - заявка не этого игрока. */
    public boolean markActionDone(Long submissionId, Long userId) {
        QuestSubmission s = submissionRepository.findWithUserAndQuestById(submissionId).orElse(null);
        if (s == null || s.getUser() == null || !s.getUser().getId().equals(userId)) return false;
        s.setMissionRemindersSent(s.getMissionRemindersSent() | BIT_ACT_DONE);
        submissionRepository.save(s);
        return true;
    }

    /** Момент первого запуска напоминаний по всем картам; хранится в app_settings, чтобы переживать перезапуски. */
    private LocalDateTime nudgesSince(LocalDateTime now) {
        AppSetting st = settingRepository.findById(SINCE_KEY).orElse(null);
        if (st != null) {
            try {
                return LocalDateTime.parse(st.getValue().trim());
            } catch (Exception ignored) {
                // повреждённое значение - ставим заново ниже
            }
        }
        AppSetting n = st != null ? st : new AppSetting();
        n.setKey(SINCE_KEY);
        n.setValue(now.toString());
        settingRepository.save(n);
        return now;
    }

    private boolean deliver(QuestSubmission s, int bit, int kind) {
        if (!notificationGate.tryAcquire(s.getUser(), NudgeType.OTP_MISSION)) return false; // до отметки заявки: повтор на следующем тике
        s.setMissionRemindersSent(s.getMissionRemindersSent() | bit);
        submissionRepository.save(s);
        eventPublisher.publishEvent(new PartnerQuestNudgeEvent(this, s.getUser().getTelegramId(), s.getId(), kind));
        return true;
    }

    @Scheduled(fixedDelay = 900_000, initialDelay = 300_000)
    public void sendDigest() {
        ZonedDateTime msk = ZonedDateTime.now(MSK);
        if (msk.getHour() != DIGEST_HOUR_MSK || !managerEnabled()) return;
        String today = msk.toLocalDate().toString();
        if (today.equals(settingRepository.findById(DIGEST_LAST_KEY).map(AppSetting::getValue).orElse(null))) return;
        try {
            Digest digest = buildDigest();
            AppSetting mark = settingRepository.findById(DIGEST_LAST_KEY).orElseGet(AppSetting::new);
            mark.setKey(DIGEST_LAST_KEY);
            mark.setValue(today);
            settingRepository.save(mark);
            if (digest.total() > 0 || !digest.takes().isEmpty()) eventPublisher.publishEvent(new PartnerQuestDigestEvent(this, digest));
        } catch (Exception e) {
            log.warn("Failed to build partner quest digest", e);
        }
    }

    /** Кто взял спонсорские квесты (партнёрские, с оплатой от спонсора, карты банков) начиная с since. */
    private List<Take> takesSince(LocalDateTime since) {
        return submissionRepository.findTakenSince(since).stream()
                .filter(s -> s.getQuest().isSponsored() || s.getQuest().isExternalAutoApprove() || PartnerMissions.forQuest(s.getQuest()) != null)
                .map(s -> new Take(s.getUser().getTelegramId(), s.getQuest().getTitle(), s.getUser().getNickname(), s.getUser().getTelegramUsername(),
                        s.getStatus() == SubmissionStatus.CANCELLED))
                .toList();
    }

    /** Считает сводку по заявкам последних 30 дней (используется и командой /partnernudge digest). */
    public Digest buildDigest() {
        LocalDateTime now = LocalDateTime.now();
        LocalDate today = LocalDate.now();
        int noClick = 0, clickedStale = 0, waitingBank = 0, bankDue = 0;
        List<Row> rows = new ArrayList<>();
        PartnerMission pm = PartnerMissions.OTP;
        for (QuestSubmission s : submissionRepository.findPartnerMissionOpen(pm.gameName(), now.minusDays(30))) {
            if (!isManagerFlow(s) || s.getUser() == null || s.getUser().isBlocked() || s.getCreatedAt() == null) continue;
            long days = Math.max(0, Duration.between(s.getCreatedAt(), now).toDays());
            if (s.getStatus() == SubmissionStatus.DRAFT) {
                LocalDateTime click = eventRepository.findFirstClickAt(s.getUser().getTelegramId(), s.getCreatedAt());
                if (click == null) {
                    noClick++;
                    rows.add(new Row(s.getId(), s.getUser().getNickname(), s.getUser().getTelegramUsername(), "не открыл чат", days, s.getQuest().getTitle()));
                } else if (Duration.between(click, now).toHours() >= 24) {
                    clickedStale++;
                    rows.add(new Row(s.getId(), s.getUser().getNickname(), s.getUser().getTelegramUsername(), "открыл чат, нет проверки", days, s.getQuest().getTitle()));
                }
            } else if (s.getStatus() == SubmissionStatus.APPROVED && s.getBonusPaidAt() == null) {
                waitingBank++;
                LocalDate base = s.getUpdatedAt() != null ? s.getUpdatedAt().toLocalDate() : s.getCreatedAt().toLocalDate();
                if (!pm.bankDate(base).isAfter(today)) {
                    bankDue++;
                    rows.add(new Row(s.getId(), s.getUser().getNickname(), s.getUser().getTelegramUsername(), "банк мог выплатить", days, s.getQuest().getTitle()));
                }
            }
        }
        rows.sort(Comparator.comparingLong(Row::days).reversed());
        return new Digest(noClick, clickedStale, waitingBank, bankDue, rows.size() > 10 ? new ArrayList<>(rows.subList(0, 10)) : rows, takesSince(now.minusHours(24)));
    }
}
