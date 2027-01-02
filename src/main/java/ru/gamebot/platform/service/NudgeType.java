package ru.gamebot.platform.service;

/** Виды напоминаний, на которые действует лимит частоты (NotificationGateService). Ответы на действия игрока (награда за
 * квест, автозачёт, приз, оплата, достижение, ответ модерации) сюда НЕ входят и лимитом не блокируются.
 * priority: при нескольких кандидатах в одном окне проходит более важный (дедлайн > серия > кулдаун > второй квест > ...). */
public enum NudgeType {
    QUEST_DEADLINE(100, true, "⏰ Дедлайн квеста"),
    STREAK_BROKEN(95, true, "💔 Серия прервалась"),
    STREAK_AT_RISK(90, false, "🔥 Серия под угрозой"),
    QUEST_NO_PLAY(85, false, "🎮 Взял квест, но не играл"),
    COOLDOWN_EXPIRED(80, false, "🎮 Кулдаун снят"),
    ONBOARDING(75, false, "👋 Онбординг"),
    SECOND_QUEST(70, false, "🎁 Второй квест"),
    SPONSOR_QUEST(65, false, "💼 Спонсорский квест"),
    OTP_MISSION(66, false, "💳 Миссия «ОТП Карта»"),
    // 28.11.2026: напоминания о предложениях (спонсорские квесты и VPN), общий антиспам - PromoGateService
    PROMO_BANK(64, false, "💳 Взял квест банка"),
    PROMO_GAME(63, false, "🎮 Взял игровой квест партнёра"),
    PROMO_OFFER(62, false, "🎯 Предложение после награды"),
    PROMO_NEXT_CARD(48, false, "💳 Следующая карта"),
    PROMO_VIEWED(42, false, "💎 Смотрел квест, не взял"),
    PROMO_VPN(35, false, "🔐 Напоминание про VPN"),
    PROMO_GAMES(41, false, "🎮 Есть игровые партнёры (раз в 2 недели)"),
    ABOUT_PROMPT(44, false, "🎁 Анкета: возраст и страна"),
    WITHDRAWAL_OPEN(55, false, "💸 Вывод открыт"),
    EXC_CONVERT(54, false, "💰 EXC можно обменять"),
    WITHDRAW_READY(56, false, "💸 Деньги можно вывести"),
    PAYOUT_RETURN(57, false, "🔥 Вернуться после выплаты"),
    WEEKEND_BOOST(58, false, "🔥 Буст выходных"),
    GOLDEN_HOUR(52, false, "⚡ Золотой час"),
    SQUAD_RACE(51, false, "🛡️ Гонка отрядов"),
    HALL_RACE(50, false, "🏁 Гонка за Зал славы"),
    PACK_ROTATION(49, false, "🎮 Новые квесты по игре"),
    GAME_PLAY(62, false, "🎮 Загляни в игру партнёра"),
    REFERRAL(48, false, "👥 Про приглашённого друга"),
    GAME_PATH(61, false, "🗺 Мой путь"),
    DORMANCY(60, false, "💤 Возвращение (14/30/60 дн.)"),
    QUEST_GAP(50, false, "👀 Квесты не берёшь"),
    COOLDOWN_REMINDER(45, false, "⏰ Повтор про кулдаун"),
    SILENT_GAP(40, false, "📭 Затих на 4-13 дней"),
    WEEKLY_DIGEST(30, false, "📊 Недельный дайджест"),
    EGC_PASS_TEASER(20, false, "⭐ EGC Pass");

    private final int priority;
    private final boolean bypassLimit;
    private final String label;

    NudgeType(int priority, boolean bypassLimit, String label) {
        this.priority = priority;
        this.bypassLimit = bypassLimit;
        this.label = label;
    }

    public int getPriority() { return priority; }
    /** true - идёт сверх лимита (иначе игрок потеряет заявку), но всё равно пишется в журнал. */
    public boolean isBypassLimit() { return bypassLimit; }
    public String getLabel() { return label; }
}
