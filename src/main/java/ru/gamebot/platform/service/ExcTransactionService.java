package ru.gamebot.platform.service;

import java.time.LocalDateTime;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.model.ExcTransaction;
import ru.gamebot.platform.domain.repository.AppUserRepository;
import ru.gamebot.platform.domain.repository.ExcTransactionRepository;

@Service
@RequiredArgsConstructor
public class ExcTransactionService {

    private final ExcTransactionRepository repo;
    private final AppUserRepository appUserRepository;
    private final ExchangeRateService exchangeRateService;
    private final org.springframework.context.ApplicationEventPublisher eventPublisher;

    /** Перевод баланса между валютами игрока (смена основной валюты) - только на стороне рублёвого баланса. */
    public static final String CURRENCY_SWITCH = "CURRENCY_SWITCH";

    public static final String QUEST      = "QUEST";
    public static final String BONUS      = "BONUS";
    public static final String DEBIT      = "DEBIT";
    public static final String REFERRAL   = "REFERRAL";
    public static final String DAILY      = "DAILY";
    public static final String CHEST      = "CHEST";
    /** Сундук заданий дня (2026-10-10): 300 EXC за выполнение трёх заданий, суточный потолок - UserService.DAILY_TASKS_DEFAULT_CAP_EXC. */
    public static final String DAILY_TASKS = "DAILY_TASKS";
    /** Разовая награда за задание «Соцсети» (2026-10-11, SocialTaskService): подписка на наш канал. */
    public static final String SOCIAL_TASK = "SOCIAL_TASK";
    public static final String SECOND_QUEST_NUDGE = "SECOND_QUEST_NUDGE";
    public static final String SHOP_BUY   = "SHOP_BUY";
    public static final String SHOP_REFUND= "SHOP_REFUND";
    public static final String SINK       = "SINK";
    public static final String TOURNAMENT = "TOURNAMENT";
    public static final String LEAGUE     = "LEAGUE";
    public static final String POLL       = "POLL";
    public static final String SEASON     = "SEASON";
    public static final String COUNCIL    = "COUNCIL";
    public static final String WITHDRAWAL = "WITHDRAWAL";
    /** Обмен EXC на рубли (13.12.2026): списание EXC и зачисление на рублёвый баланс; в «заработано рублями» не входит. */
    public static final String CONVERT = "CONVERT";
    public static final String TRANSFER       = "TRANSFER";
    public static final String WELCOME_BONUS  = "WELCOME_BONUS";
    public static final String CONFISCATE     = "CONFISCATE";
    public static final String AD_REWARD      = "AD_REWARD";
    /** Разовый бонус ПРИГЛАШЁННОМУ за вступление по ссылке — намеренно ОТДЕЛЬНЫЙ тип от REFERRAL:
     *  findReferralEarningsRankingBetween считает REFERRAL и REFERRAL_FIRST_QUEST_BONUS (заработок самого реферера — инстант-бонус
     *  рефереру + разовые 2 500 за первый квест друга (с 21.12.2026) + % с квестов, см. QuestService.REFERRAL_BONUS_PERCENT), иначе в "топ рефереров" попадали люди, которые сами никого не пригласили,
     *  а просто недавно присоединились по чьей-то ссылке (баг найден 2026-09-06 — все в топ-5 показывали 👥 0). */
    public static final String REFERRAL_WELCOME = "REFERRAL_WELCOME";
    /** Выплата призового пула топ-5 рефереров недели — тоже ОТДЕЛЬНЫЙ тип от REFERRAL: этот перевод создаётся
     *  ровно в 00:00 понедельника (см. WeeklyResetScheduler), т.е. в первую же секунду НОВОЙ недели, и раньше
     *  засчитывался в её рейтинг раньше, чем игрок успевал хоть что-то заработать на этой неделе. */
    public static final String REFERRAL_PRIZE = "REFERRAL_PRIZE";
    /** Разовый бонус РЕФЕРЕРУ за первый одобренный квест приглашённого друга (2026-09-09) —
     *  намеренно ОТДЕЛЬНЫЙ тип от REFERRAL: этот тип уже смешивал инстант-бонус "+300 за
     *  приглашение" и 10%-ручеёк с квестов, различимые только по тексту заметки транзакции —
     *  баг с завышенной вдвое метрикой "средний ручеёк на реферала" в отчёте "Экономика рефералки"
     *  (см. UserService.referralEconomicsSnapshot) уже случился именно из-за этого. Не повторять. */
    public static final String REFERRAL_FIRST_QUEST_BONUS = "REFERRAL_FIRST_QUEST_BONUS";
    /** Разовый бонус ПРИГЛАШЁННОМУ игроку за его же первый одобренный квест (та же механика, что и
     *  REFERRAL_FIRST_QUEST_BONUS выше, только для другой стороны) - до рефакторинга 2026-10-01
     *  ("Единая точка начисления EXC и XP") эта выплата вообще не логировалась в exc_transactions,
     *  найдено при миграции UserService.grantFirstQuestReferralBonus на единую точку. Намеренно
     *  ОТДЕЛЬНЫЙ тип, не переиспользован REFERRAL_WELCOME (тот - для другого события, инстант-бонуса
     *  при подписке на канал) - смешивать разные события под одним типом уже приводило к багам
     *  с задвоенными метриками, см. комментарий REFERRAL_FIRST_QUEST_BONUS выше. */
    public static final String REFERRAL_FIRST_QUEST_WELCOME = "REFERRAL_FIRST_QUEST_WELCOME";
    /** Стрим-пакет (03.12.2026): рубли стримеру-партнёру за активного зрителя (на рублёвый/спонсорский баланс, вместо +2 500 EXC рефереру). */
    public static final String STREAMER_ACTIVE_REWARD = "STREAMER_ACTIVE_REWARD";
    /** Задание партнёра Flyer (FlyWebTasks, 05.12.2026): фиксированная награда за выполненное задание со статусом complete. */
    public static final String FLYER_TASK = "FLYER_TASK";
    /** Еженедельный приз топ-отряда (SquadService.rewardTopSquad) - до рефакторинга 2026-10-01
     *  ("Единая точка начисления EXC и XP") эта выплата вообще не логировалась в exc_transactions,
     *  найдено как раз при миграции на единую точку (фаза 1, SinkShopService). */
    public static final String SQUAD_PRIZE = "SQUAD_PRIZE";
    /** Разовый бонус участникам за рост отряда до 3/5 человек (SquadService.awardSizeMilestoneIfReached,
     *  ТЗ EGC_TZ_otryady, 2026-10-02) - намеренно ОТДЕЛЬНЫЙ тип от SQUAD_PRIZE: тот - еженедельный приз
     *  топ-отряда по рейтингу (повторяется каждую неделю, зависит от места в рейтинге), это - одноразовая
     *  выплата ВСЕМ отрядам, достигшим размера, независимо от рейтинга. Смешивание под одним типом исказило
     *  бы и "средний приз топ-отряда", и подсчёт того, сколько отрядов реально прошли через milestone. */
    public static final String SQUAD_MILESTONE = "SQUAD_MILESTONE";
    /** Награда участнику за выполненную командную цель недели (SquadService.settleWeeklyGoals, 2026-10-03) —
     *  отдельный тип: это не приз за место в рейтинге (SQUAD_PRIZE) и не разовый бонус за размер (SQUAD_MILESTONE). */
    public static final String SQUAD_GOAL = "SQUAD_GOAL";
    /** Награда за «Код дня» (ClubActivityService, 2026-10-17): за 7-й день серии подряд, остальные дни - билет и XP без EXC. */
    public static final String DAILY_CODE = "DAILY_CODE";
    /** Награда за выполненную цель клуба по реакциям (ClubActivityService, 2026-10-17). */
    public static final String CLUB_GOAL = "CLUB_GOAL";
    /** Награда за «Цель недели» (WeeklyGoalService, 2026-10-17): 4 активных дня за неделю. */
    public static final String WEEKLY_GOAL = "WEEKLY_GOAL";
    /** Тапалка (22.12.2026, TapService): отдельный тип, чтобы EXC с тапов не попадали в аналитику «заработано» и не считались игровой активностью. */
    public static final String TAP = "TAP";
    /** Тапалка: покупка улучшения (списание), награда серии входов и шифра дня (26.12.2026). Начисления вне аналитики «заработано», как и TAP. */
    public static final String TAP_UPGRADE = "TAP_UPGRADE";
    public static final String TAP_DAILY = "TAP_DAILY";
    public static final String TAP_CIPHER = "TAP_CIPHER";

    @Transactional(propagation = Propagation.REQUIRED)
    public void log(AppUser user, long amount, String type, String description) {
        ExcTransaction tx = new ExcTransaction();
        tx.setUser(user);
        tx.setAmount(amount);
        tx.setType(type);
        tx.setDescription(description);
        // Вызывается всегда после того, как вызывающий код уже применил изменение к user.coins
        tx.setBalanceAfter(user.getCoins());
        repo.save(tx);
    }

    /** Блокирует строку игрока и подтягивает в переданный объект актуальный баланс из БД. Объект игрока загружается в начале обработки нажатия/запроса,
     *  и если за это время баланс изменили (награда, бонус, мини-апп, второй тап), расчёт «старый баланс ± сумма» затирал чужое изменение
     *  (жалоба игрока 2026-10-19). Блокировка держится до конца текущей транзакции. Вызывать и перед проверкой «хватает ли EXC». */
    @Transactional(propagation = Propagation.REQUIRED)
    public void refreshCoins(AppUser user) {
        if (user.getId() == null) return;
        appUserRepository.findByIdForUpdate(user.getId()).ifPresent(fresh -> {
            user.setCoins(fresh.getCoins());
            user.setSponsorCoins(fresh.getSponsorCoins());
            user.setExchangedRub(fresh.getExchangedRub());
        });
    }

    /** Сколько из списываемой суммы рублёвого баланса (100 = 1 ₽) пришлось бы на рубли, полученные обменом EXC: сначала тратятся они (16.12.2026, правило владельца для модератора).
     *  Вызывать ДО creditSponsor со знаком минус; результат кладётся в RewardRequest.exchangedPart. */
    @Transactional(propagation = Propagation.REQUIRED)
    public long exchangedShareOf(AppUser user, long debitUnits) {
        refreshCoins(user);
        return Math.max(0, Math.min(user.getExchangedRub(), debitUnits));
    }

    /** Единая точка изменения баланса EXC (ТЗ "Единая точка начисления EXC и XP", 2026-10-01) -
     *  применяет дельту к coins и логирует операцию одним вызовом вместо двух соседних действий,
     *  разбросанных сейчас по 30+ мест в коде. На этом этапе НЕ добавляет новых проверок/ограничений -
     *  воспроизводит ровно тот же паттерн (setCoins -> save -> log), что уже был на каждом месте
     *  вызова: любая проверка (например "хватает ли EXC") остаётся на стороне вызывающего кода,
     *  единая точка ей не занимается. Миграция остальных мест (QuestService, UserService и т.д.) -
     *  следующими фазами, по одному сервису за раз, не одним большим изменением сразу.
     *  amount может быть отрицательным (списание) или положительным (начисление). */
    @Transactional(propagation = Propagation.REQUIRED)
    public void creditExc(AppUser user, long amount, String type, String description) {
        refreshCoins(user);
        user.setCoins(user.getCoins() + amount);
        appUserRepository.save(user);
        log(user, amount, type, description);
    }

    /** Начисление/списание на СПОНСОРСКОМ балансе (18.11.2026): тот же паттерн, что creditExc, но меняет sponsorCoins; запись истории помечена sponsor=true,
     *  balanceAfter - спонсорский баланс после операции. Проверка «хватает ли токенов» остаётся на вызывающем коде. */
    @Transactional(propagation = Propagation.REQUIRED)
    public void creditSponsor(AppUser user, long amount, String type, String description) {
        creditSponsor(user, amount, type, description, 0);
    }

    /** Происхождение рублей (16.12.2026): обмен EXC (тип CONVERT) увеличивает счётчик «обменянных» рублей, любое списание сначала уменьшает его,
     *  возврат по отменённой или отклонённой заявке возвращает в него returnedExchanged (RewardRequest.exchangedPart), остальные начисления (деньги партнёров) его не трогают. */
    @Transactional(propagation = Propagation.REQUIRED)
    public void creditSponsor(AppUser user, long amount, String type, String description, long returnedExchanged) {
        refreshCoins(user);
        // 23.12.2026 (владелец): если основная валюта игрока GRAM или звёзды, начисление в рублях переводим в неё
        String moveTo = null;
        if (amount > 0 && !CONVERT.equals(type) && !CURRENCY_SWITCH.equals(type) && !SHOP_REFUND.equals(type)) {
            moveTo = appUserRepository.findById(user.getId())
                    .map(u -> MainCurrency.of(user.getSponsorCoins(), u.getGramUnits(), u.getStarsBalance()))
                    .orElse(null);
        }
        long balance = user.getSponsorCoins() + amount;
        user.setSponsorCoins(balance);
        long exchanged = user.getExchangedRub();
        if (amount < 0) {
            exchanged -= Math.min(exchanged, -amount);
        } else if (CONVERT.equals(type) || CURRENCY_SWITCH.equals(type)) {
            exchanged += amount;
        } else if (returnedExchanged > 0) {
            exchanged += Math.min(returnedExchanged, amount);
        }
        user.setExchangedRub(Math.max(0, Math.min(exchanged, balance)));
        appUserRepository.save(user);
        ExcTransaction tx = new ExcTransaction();
        tx.setUser(user);
        tx.setAmount(amount);
        tx.setType(type);
        tx.setDescription(description);
        tx.setSponsor(true);
        tx.setBalanceAfter(user.getSponsorCoins());
        repo.save(tx);
        if ("gram".equals(moveTo) || "stars".equals(moveTo)) moveRublesTo(user, moveTo);
    }

    /** Весь рублёвый баланс (начисление и копеечный остаток) уходит в основную валюту. Нет курса GRAM - оставляем рублями. */
    private void moveRublesTo(AppUser user, String currency) {
        long units = user.getSponsorCoins();
        long spent;
        long received;
        if ("gram".equals(currency)) {
            java.math.BigDecimal rate = exchangeRateService.getTonRubRate();
            if (exchangeRateService.isUsingFallback() || rate == null || rate.signum() <= 0) return;
            received = RewardService.gramUnitsForExc(units, rate);
            spent = units;
        } else {
            received = units / RewardService.STAR_RUB_UNITS;
            spent = received * RewardService.STAR_RUB_UNITS;
        }
        if (received <= 0) return;
        creditSponsor(user, -spent, CURRENCY_SWITCH, "Награда переведена в " + MainCurrency.name(currency));
        if ("gram".equals(currency)) appUserRepository.addGram(user.getId(), received);
        else appUserRepository.addStars(user.getId(), received);
        eventPublisher.publishEvent(new ru.gamebot.platform.event.MainCurrencyCreditEvent(user.getTelegramId(), spent, currency, received));
    }

    public List<ExcTransaction> getHistory(AppUser user, int page, int pageSize) {
        return repo.findByUserOrderByCreatedAtDesc(user, PageRequest.of(page, pageSize));
    }

    public List<ExcTransaction> getSponsorHistory(AppUser user, int page, int pageSize) {
        return repo.findByUserAndSponsorTrueOrderByCreatedAtDesc(user, PageRequest.of(page, pageSize));
    }

    /** Заработано рублями за всё время (единицы 100 = 1 ₽): без возвратов, переводов и переноса админом из EXC. */
    public long sumSponsorEarnedTotal(AppUser user) {
        return repo.sumSponsorEarnedByUserSince(user, java.time.LocalDateTime.of(2000, 1, 1, 0, 0));
    }

    /** EXC, обменянные на рубли за всё время. */
    public long convertedExcTotal(AppUser user) {
        return repo.sumConvertedExc(user);
    }

    /** Был ли обмен EXC на рубли за последние 24 часа (правило «1 обмен в сутки»). */
    public boolean convertedInLastDay(AppUser user) {
        return repo.countByUserAndTypeAndSponsorFalseAndCreatedAtAfter(user, CONVERT, java.time.LocalDateTime.now().minusHours(24)) > 0;
    }

    public long countSponsor(AppUser user) {
        return repo.countByUserAndSponsorTrue(user);
    }

    public long countAll(AppUser user) {
        return repo.countByUser(user);
    }

    public long sumEarnedSince(LocalDateTime since) {
        return repo.sumEarnedSince(since);
    }

    /** Начислено на спонсорские балансы в окне [from, to) (аналитика, 18.11.2026). */
    public long sumSponsorEarnedBetween(LocalDateTime from, LocalDateTime to) {
        return repo.sumSponsorEarnedBetween(from, to);
    }

    /** Потрачено токенов спонсорского баланса в магазине в окне [from, to) (≤ 0). */
    public long sumSponsorShopSpentBetween(LocalDateTime from, LocalDateTime to) {
        return repo.sumSponsorShopSpentBetween(from, to);
    }

    public List<Object[]> findReferralEarningsRankingBetween(LocalDateTime from, LocalDateTime to) {
        return repo.findReferralEarningsRankingBetween(from, to);
    }

    public static String typeLabel(String type) {
        return switch (type) {
            case QUEST      -> "🎯 Квест";
            case BONUS      -> "🎁 Бонус";
            case DEBIT      -> "➖ Списание";
            case REFERRAL   -> "🤝 Реферал";
            case DAILY      -> "📅 Ежедневный";
            case SHOP_BUY   -> "🛍️ Магазин";
            case SHOP_REFUND-> "↩️ Возврат";
            case SINK       -> "⚡ Предметы";
            case TOURNAMENT -> "🏆 Турнир";
            case LEAGUE     -> "🥇 Лига";
            case POLL       -> "🗳️ Опрос";
            case SEASON     -> "🎫 Battle Pass";
            case COUNCIL    -> "🛡️ Council";
            case WITHDRAWAL -> "💸 Вывод";
            case TRANSFER       -> "🔄 Перевод";
            case WELCOME_BONUS  -> "🎉 Приветственный бонус";
            case CONFISCATE     -> "🚫 Конфискация";
            case AD_REWARD      -> "🎬 За рекламу";
            case REFERRAL_WELCOME -> "🤝 Бонус за вступление";
            case REFERRAL_PRIZE   -> "🏆 Приз топ-рефереров";
            case REFERRAL_FIRST_QUEST_BONUS -> "🤝 Бонус за первый квест друга";
            case SQUAD_MILESTONE -> "👨‍👩‍👧‍👦 Бонус за рост отряда";
            case SQUAD_GOAL -> "🎯 Командная цель отряда";
            case DAILY_TASKS -> "📋 Сундук заданий дня";
            case SOCIAL_TASK -> "🌐 Соцсети";
            case DAILY_CODE -> "🔑 Код дня";
            case CLUB_GOAL -> "🎯 Цель клуба";
            case WEEKLY_GOAL -> "📅 Цель недели";
            case TAP -> "👆 Тапалка";
            case TAP_UPGRADE -> "⚡ Улучшение тапалки";
            case TAP_DAILY -> "📅 Серия тапалки";
            case TAP_CIPHER -> "🔑 Шифр дня";
            default             -> "📌 Прочее";
        };
    }
}
