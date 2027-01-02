package ru.gamebot.platform.service;

import jakarta.persistence.EntityManager;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.gamebot.platform.domain.enums.RewardRequestStatus;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.model.RewardItem;
import ru.gamebot.platform.domain.model.RewardRequest;
import ru.gamebot.platform.domain.repository.AppSettingRepository;
import ru.gamebot.platform.domain.model.AppSetting;
import ru.gamebot.platform.domain.repository.AppUserRepository;
import ru.gamebot.platform.domain.repository.RewardItemRepository;
import ru.gamebot.platform.domain.repository.RewardRequestRepository;

@Service
@RequiredArgsConstructor
public class RewardService {

    private static final String WITHDRAWAL_CATEGORY = "Вывод";
    /** Минимальная сумма вывода в рубли/TON (то же число проверяют бот и мини-апп; здесь — страховка внутри сервиса). */
    public static final long MIN_WITHDRAWAL_EXC = 5_000;
    public static final long MIN_CONVERT_EXC = 1_000;
    /** Спонсорский баланс выводят только целыми рублями (01.12.2026): выплата считается в рублях, и копейки иначе терялись бы при округлении. */
    public static final long UNITS_PER_RUB = 100;
    public static final String WHOLE_RUBLES_ONLY = "Выводим только целые рубли. Копейки останутся на балансе.";

    private final RewardItemRepository rewardItemRepository;
    private final AppSettingRepository appSettingRepository;
    private final PartnerUnlockService partnerUnlockService;
    private final RewardRequestRepository rewardRequestRepository;
    private final UserService userService;
    private final SinkShopService sinkShopService;
    private final WithdrawBudgetService withdrawBudgetService;
    private final ExchangeRateService exchangeRateService;
    private final ShopClosureService shopClosureService;
    private final HealthRatioService healthRatioService;
    private final ShopLimitService shopLimitService;
    private final EntityManager entityManager;
    private final ExcTransactionService excTx;
    private final AppUserRepository appUserRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final BonusCourseService bonusCourseService;
    private final DailyCodeGateService dailyCodeGate;
    private final ru.gamebot.platform.domain.repository.BlockedDestinationRepository blockedDestinationRepository;

    // ── Защита вывода от мультиаккаунтов (решение владельца 2026-10-03) ──
    /** Вывод открывается не раньше, чем через столько дней после регистрации... */
    public static final int WITHDRAWAL_MIN_ACCOUNT_AGE_DAYS = 3;
    /** ...и после стольких одобренных квестов. Схема «зарегистрировался по приглашению, взял бонусы и вывел за час» не проходит. */
    public static final int WITHDRAWAL_MIN_APPROVED_QUESTS = 3;
    /** Через сколько дней после регистрации открывается вывод (23.12.2026). */
    public static final int WITHDRAWAL_UNLOCK_AGE_DAYS = 1;

    /** null — вывод доступен; иначе понятное игроку объяснение, чего не хватает. */
    public String withdrawalEligibilityBlock(AppUser user) {
        if (user.isBlocked()) {
            return "Аккаунт заблокирован администратором. Напишите в поддержку.";
        }
        if (user.isWithdrawalFrozen()) {
            return "Вывод по вашему аккаунту временно приостановлен на проверку. Напишите в поддержку: мы разберёмся и сообщим результат.";
        }
        // 23.12.2026 (владелец): вместо «3 дня и 3 квеста» остался только 1 день после регистрации.
        // Константы WITHDRAWAL_MIN_* остаются порогом реферального бонуса (UserService).
        // 16.11.2026 (владелец): вывод открыт только при N кодах дня за 30 дней (DailyCodeGateService, N в настройке)
        String codeBlock = dailyCodeGate.block(user);
        String ageBlock = unlockAgeBlock(user);
        if (ageBlock == null) return codeBlock;
        return ageBlock + (codeBlock == null ? "" : "\n\n" + codeBlock);
    }

    /** «1 день после регистрации»: null - срок прошёл. */
    public String unlockAgeBlock(AppUser user) {
        LocalDateTime openAt = user.getCreatedAt() == null ? null : user.getCreatedAt().plusDays(WITHDRAWAL_UNLOCK_AGE_DAYS);
        if (openAt == null || !openAt.isAfter(LocalDateTime.now())) return null;
        java.time.Duration left = java.time.Duration.between(LocalDateTime.now(), openAt);
        long hours = Math.max(1, left.toHours() + (left.toMinutesPart() > 0 ? 1 : 0));
        return "Вывод открывается через 1 день после регистрации.\nВам нужно: подождать ещё " + hours + " ч.";
    }

    /** Вывод рублей, звёзды и покупки за рубли (23.12.2026, владелец: проверки перенесены с обмена сюда): блокировка/заморозка, 1 день, страна (номер) и возраст. */
    public String rubPayoutBlock(AppUser user) {
        String block = sponsorWithdrawalBlock(user);
        if (block == null) block = unlockAgeBlock(user);
        if (block == null) block = withdrawalProfileBlock(user);
        if (block == null) block = multiCurrencyBlock(user);
        return block;
    }

    /** Вывод РУБЛЕЙ (спонсорский баланс, решение владельца 06.12.2026): без «3 дня и 3 квеста», кодов дня, телефона, возраста и лимита 1 заявка в сутки.
     *  Остаются минимальная сумма, подписка на канал EGC (её проверяет бот/мини-апп: нужен запрос к Telegram) и проверки адреса; заблокированный и замороженный аккаунт не выводит. */
    public String sponsorWithdrawalBlock(AppUser user) {
        if (user.isBlocked()) {
            return "Аккаунт заблокирован администратором. Напишите в поддержку.";
        }
        if (user.isWithdrawalFrozen()) {
            return "Вывод по вашему аккаунту временно приостановлен на проверку. Напишите в поддержку: мы разберёмся и сообщим результат.";
        }
        return null;
    }

    /** Сколько осталось до открытия вывода по условиям «3 квеста и 3 дня»; 0/0 - условия выполнены (или вывод заморожен: подсказка про условия тогда не нужна). */
    public record WithdrawalProgress(int questsLeft, int daysLeft, int hoursLeft) {
        public boolean unlocked() { return questsLeft == 0 && daysLeft == 0; }

        /** Срок ожидания для подсказки: меньше суток - точно в часах («5 ч.»), иначе в днях («2 дня»). Пусто, если ждать нечего. */
        public String waitText() {
            if (daysLeft == 0) return "";
            if (hoursLeft < 24) return hoursLeft + " ч.";
            return daysLeft + " " + daysWordRu(daysLeft);
        }
    }

    public WithdrawalProgress withdrawalProgress(AppUser user) {
        if (user.isWithdrawalFrozen() || user.getCreatedAt() == null) return new WithdrawalProgress(0, 0, 0);
        LocalDateTime openAt = user.getCreatedAt().plusDays(WITHDRAWAL_UNLOCK_AGE_DAYS);
        if (!openAt.isAfter(LocalDateTime.now())) return new WithdrawalProgress(0, 0, 0);
        long minutes = java.time.Duration.between(LocalDateTime.now(), openAt).toMinutes();
        return new WithdrawalProgress(0, 1, (int) Math.max(1, (minutes + 59) / 60));
    }

    public static String daysWordRu(int n) {
        int m100 = n % 100, m10 = n % 10;
        if (m100 >= 11 && m100 <= 14) return "дней";
        if (m10 == 1) return "день";
        if (m10 >= 2 && m10 <= 4) return "дня";
        return "дней";
    }

    public static String questsWordRu(int n) {
        return questsWord(n);
    }

    private static String questsWord(int n) {
        int m100 = n % 100, m10 = n % 10;
        if (m100 >= 11 && m100 <= 14) return "квестов";
        if (m10 == 1) return "квест";
        if (m10 >= 2 && m10 <= 4) return "квеста";
        return "квестов";
    }

    /** Ключ реквизитов для сравнения между аккаунтами: телефон/карта — только цифры (телефон без +7/8), кошелёк — адрес
     *  в нижнем регистре. Для текста без номера (например, только название банка) ключа нет — такие не сравниваем. */
    /** Рублёвые реквизиты вывода хранятся одной строкой «Банк: Сбербанк | Реквизит: +79001234567» (с 2026-10-10: банк и телефон вводятся отдельно,
     *  модератору показываются двумя строками). Возвращает {банк, реквизит}, а для старых свободных строк («Сбербанк, СБП +7 900…») - null. */
    private static final java.util.regex.Pattern RUB_DETAILS = java.util.regex.Pattern.compile("^Банк:\\s*(.+?)\\s*\\|\\s*Реквизит:\\s*(.+)$", java.util.regex.Pattern.DOTALL);

    public static String[] splitRubDetails(String details) {
        if (details == null) return null;
        java.util.regex.Matcher m = RUB_DETAILS.matcher(details.trim());
        return m.matches() ? new String[] {m.group(1).trim(), m.group(2).trim()} : null;
    }

    static String destinationKey(String details) {
        if (details == null || details.isBlank()) return null;
        String d = details.trim();
        String[] rub = splitRubDetails(d);
        if (rub != null) d = rub[1]; // сравниваем только реквизит: цифры названия банка не должны попадать в ключ
        if (d.regionMatches(true, 0, "TON:", 0, 4) || d.startsWith("USDT")) {
            String after = d.contains(":") ? d.substring(d.indexOf(':') + 1) : d;
            String addr = after.split(":rubles=")[0].trim();
            // UID биржи («Pionex UID 12345678»): короче 20 символов, но это реквизит - сравниваем целиком (06.11.2026)
            if (addr.matches("(?i)(pionex|bybit) uid \\d+")) return "x:" + addr.toLowerCase();
            return addr.length() < 20 ? null : "w:" + addr.toLowerCase();
        }
        String digits = d.replaceAll("\\D", "");
        if (digits.length() < 10) return null;
        if (digits.length() == 11 && (digits.startsWith("7") || digits.startsWith("8"))) digits = digits.substring(1);
        return "d:" + digits;
    }

    /** Ключ юзернейма получателя звёзд для сравнения между аккаунтами: без @, в нижнем регистре; null, если это не похоже на юзернейм Telegram. */
    static String starsUsernameKey(String details) {
        if (details == null) return null;
        String d = details.trim();
        if (d.startsWith("@")) d = d.substring(1);
        d = d.toLowerCase();
        return d.matches("[a-z0-9_]{5,32}") ? "u:" + d : null;
    }

    // ── Запрещённые реквизиты (метка менеджера, 01.12.2026) ──
    private static boolean isStarsRequest(RewardRequest req) {
        return req.getRewardItem() != null && "telegram_stars".equals(req.getRewardItem().getPurchaseGroup());
    }

    /** Ключ реквизита заявки на вывод; null - в заявке нет реквизита, который можно запретить (в том числе это не вывод). */
    public String blockKeyFor(RewardRequest req) {
        if (req.getRewardItem() == null || !WITHDRAWAL_CATEGORY.equals(req.getRewardItem().getCategory())) return null;
        return isStarsRequest(req) ? starsUsernameKey(req.getPayoutDetails()) : destinationKey(req.getPayoutDetails());
    }

    /** Реквизит заявки для показа сотрудникам: номер без банка, адрес кошелька или UID, @юзернейм для звёзд. */
    public String blockShownValue(RewardRequest req) {
        String pd = req.getPayoutDetails() == null ? "" : req.getPayoutDetails().trim();
        if (isStarsRequest(req)) return "@" + pd.replaceFirst("^@", "");
        String[] rub = splitRubDetails(pd);
        if (rub != null) return rub[1];
        if (pd.startsWith("TON:")) return pd.substring(4).split(":rubles=")[0].trim();
        return pd;
    }

    public java.util.Optional<ru.gamebot.platform.domain.model.BlockedDestination> findDestinationBlock(RewardRequest req) {
        String key = blockKeyFor(req);
        return key == null ? java.util.Optional.empty() : blockedDestinationRepository.findByDestKey(key);
    }

    /** false - реквизит уже запрещён или в заявке его нет. */
    @Transactional
    public boolean blockDestination(Long requestId, Long byTelegramId, String byName, String reason) {
        RewardRequest req = getRequest(requestId);
        String key = blockKeyFor(req);
        if (key == null || blockedDestinationRepository.findByDestKey(key).isPresent()) return false;
        ru.gamebot.platform.domain.model.BlockedDestination block = new ru.gamebot.platform.domain.model.BlockedDestination();
        block.setDestKey(key);
        block.setShownValue(cut(blockShownValue(req), 500));
        block.setReason(reason == null || reason.isBlank() ? null : cut(reason.trim(), 500));
        block.setCreatedById(byTelegramId);
        block.setCreatedByName(cut(byName, 200));
        block.setCreatedAt(LocalDateTime.now());
        block.setRequestId(requestId);
        blockedDestinationRepository.save(block);
        return true;
    }

    @Transactional
    public boolean unblockDestination(Long requestId) {
        var block = findDestinationBlock(getRequest(requestId));
        block.ifPresent(blockedDestinationRepository::delete);
        return block.isPresent();
    }

    private static String cut(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }

    private void checkDestinationNotBlocked(AppUser lockedUser, String key, String shown) {
        if (key == null) return;
        blockedDestinationRepository.findByDestKey(key).ifPresent(block -> {
            eventPublisher.publishEvent(new ru.gamebot.platform.event.BlockedDestinationAttemptEvent(this, lockedUser, shown, block.getReason()));
            throw new BlockedDestinationException();
        });
    }

    /** Один юзернейм получателя звёзд - один аккаунт игрока. Если на него уже ведёт живая заявка другого аккаунта, игроку НЕ показываем,
     *  что заметили (иначе он просто сменит реквизит и продолжит мультиаккаунт): заявка создаётся, аккаунт помечается подозрительным,
     *  админам уходит сигнал, решение - за ними. */
    private void checkStarsUsernameNotShared(AppUser lockedUser, String username) {
        String key = starsUsernameKey(username);
        if (key == null) return;
        List<AppUser> others = rewardRequestRepository.findActiveWithdrawalsWithDetailsOfOtherUsers(lockedUser.getId()).stream()
                .filter(r -> "telegram_stars".equals(r.getRewardItem().getPurchaseGroup()))
                .filter(r -> key.equals(starsUsernameKey(r.getPayoutDetails())))
                .map(RewardRequest::getUser)
                .distinct()
                .toList();
        if (!others.isEmpty()) {
            lockedUser.setFraudSuspect(true);
            eventPublisher.publishEvent(new ru.gamebot.platform.event.WithdrawalDestinationConflictEvent(this, lockedUser, others, username));
        }
    }

    /** Если те же реквизиты уже использует другой аккаунт: игроку НЕ показываем, что заметили (иначе он просто сменит реквизит и продолжит
     *  мультиаккаунт), заявка создаётся как обычно, аккаунт помечается подозрительным, админам уходит сигнал. */
    private void checkDestinationNotShared(AppUser lockedUser, String payoutDetails) {
        String key = destinationKey(payoutDetails);
        if (key == null) return;
        List<AppUser> others = rewardRequestRepository.findActiveWithdrawalsWithDetailsOfOtherUsers(lockedUser.getId()).stream()
                .filter(r -> key.equals(destinationKey(r.getPayoutDetails())))
                .map(RewardRequest::getUser)
                .distinct()
                .toList();
        if (!others.isEmpty()) {
            lockedUser.setFraudSuspect(true);
            eventPublisher.publishEvent(new ru.gamebot.platform.event.WithdrawalDestinationConflictEvent(this, lockedUser, others, payoutDetails));
        }
    }

    /** 24.12.2026 (владелец): подтверждение номера при выводе РУБЛЕЙ выключено «пока что»; true - вернуть. Покупки за EXC не затрагивает.
     *  25.12.2026: для крипты (GRAM/TON) и звёзд номер обязателен всегда, см. requireCryptoStarsPhone. */
    public static final boolean WITHDRAWAL_PHONE_REQUIRED = false;

    /** 08.11.2026 (решение владельца): без страны, возраста и телефона из Telegram вывод закрыт для ЛЮБОГО способа (рубли, TON, звёзды).
     *  null - профиль заполнен. Отдельно от {@link #withdrawalEligibilityBlock}: та проверка открывает экран вывода в боте, где страну, возраст
     *  и телефон игрок как раз и заполняет, а эта стоит в точке создания заявки (бот, мини-апп и сайт приходят сюда одним путём). */
    public String withdrawalProfileBlock(AppUser user) {
        if (!WITHDRAWAL_PHONE_REQUIRED) return null;
        String todo = profileGap(user);
        return todo == null ? null : "Для вывода нужно " + todo + ".";
    }

    /** То же условие для трат EXC на товары с реальной ценностью (VPN за EXC и т.п., где нет общей проверки магазина); null - профиль заполнен.
     *  Оплата деньгами (Stars, рубли, TON) сюда не относится (решение владельца 08.11.2026). Статический: им пользуется и отдельный VPN-бот. */
    public static String spendProfileBlock(AppUser user) {
        String todo = profileGap(user);
        return todo == null ? null : "Чтобы платить EXC, нужно " + todo + ".";
    }

    /** Номер есть, но без отметки проверки (сохранён до 01.12.2026): перед выводом и покупкой за EXC его нужно один раз подтвердить заново. */
    public static boolean needsPhoneReconfirm(AppUser user) {
        return !user.isPhoneTelegramVerified() && user.getPhoneNumber() != null && !user.getPhoneNumber().isBlank();
    }

    /** Страна есть только вместе с подтверждённым номером: берётся строго из него, введённая раньше вручную без номера не считается (владелец, 01.12.2026). */
    public static boolean hasPhoneCountry(AppUser user) {
        return user.isPhoneTelegramVerified() && user.getPhoneNumber() != null && !user.getPhoneNumber().isBlank()
                && user.getCountry() != null && !user.getCountry().isBlank();
    }

    /** Чего не хватает профилю: страна (из номера телефона), возраст, телефон из Telegram. null - всё заполнено. */
    private static String profileGap(AppUser user) {
        // 23.12.2026 (владелец): возраст больше не спрашиваем ни при выводе, ни перед картой - только номер (страна)
        if (hasPhoneCountry(user)) return null;
        return needsPhoneReconfirm(user)
                ? "один раз подтвердить номер телефона ещё раз в боте EGC (мы усилили проверку страны): откройте «Профиль» или «Вывод EXC» и поделитесь контактом"
                : "подтвердить номер телефона кнопкой «Поделиться номером» в боте: по нему определяется страна (вручную номер и страну ввести нельзя)";
    }

    /** Вывод в крипте и звёздах - только с подтверждённым номером (владелец, 25.12.2026); бот, мини-апп и сайт приходят сюда. */
    private void requireCryptoStarsPhone(AppUser user) { // без повторной загрузки: она бы закэшировала игрока до блокировки строки
        if (!hasPhoneCountry(user)) {
            throw new IllegalArgumentException("Для вывода в GRAM и звёздах нужно " + profileGap(user) + ".");
        }
    }

    private void checkWithdrawalAllowed(AppUser lockedUser) {
        String block = withdrawalEligibilityBlock(lockedUser);
        if (block == null) block = withdrawalProfileBlock(lockedUser);
        if (block != null) {
            throw new IllegalArgumentException(block);
        }
    }

    public List<RewardItem> findAvailableRewards() {
        // Категория "Вывод" (сейчас — Telegram Stars) сознательно исключена из общего каталога магазина
        // (бот и мини-апп используют этот метод) — это способ вывода, доступный только через меню
        // вывода (shop:group:telegram_stars), где уже применена проверка "1 заявка на вывод в сутки".
        // В общем каталоге эта проверка не срабатывает вообще.
        return rewardItemRepository.findAllByActiveTrueOrderByPriceCoinsAsc().stream()
                .filter(item -> !"Вывод".equals(item.getCategory()))
                .toList();
    }

    public List<RewardItem> findByPurchaseGroup(String purchaseGroup) {
        return rewardItemRepository.findAllByActiveTrueAndPurchaseGroupOrderByPriceCoinsAsc(purchaseGroup);
    }

    public List<RewardItem> findComingSoon() {
        return rewardItemRepository.findAllByComingSoonTrueOrderByTitle();
    }

    public RewardItem getRewardItem(Long rewardId) {
        return rewardItemRepository.findById(rewardId)
                .orElseThrow(() -> new IllegalArgumentException("Награда не найдена."));
    }

    // 3.2 Level B: effective price adjusted by Health Ratio (worse HR → higher EXC price).
    // Сама формула теперь в HealthRatioService — общий источник истины с ShopLimitService
    // (иначе статус товара и реальная проверка лимита при оформлении расходятся, см. её javadoc).
    public long effectivePrice(RewardItem item) {
        return healthRatioService.effectivePrice(item);
    }

    /**
     * Строка пользователя блокируется на всё время проверок лимитов ({@link AppUserRepository#findByIdForUpdate}) —
     * без этого два почти одновременных запроса могли пройти все 4 слоя лимитов до того, как первый
     * успеет сохраниться, и превысить месячный лимит/лимит группы товара на 1 покупку.
     */
    @Transactional
    public RewardRequest createRewardRequest(AppUser user, RewardItem rewardItem) {
        return createRewardRequest(user, rewardItem, null);
    }

    public RewardRequest createRewardRequest(AppUser user, RewardItem rewardItem, String userData) {
        return createRewardRequest(user, rewardItem, userData, false);
    }

    /** Цена позиции в токенах СПОНСОРСКОГО баланса (18.11.2026, решение владельца): обычная цена магазина (sponsorShopPrice, без партнёрского коэффициента - выгоднее клубу);
     *  звёзды - по цене партнёра (курс 100%, как у вывода спонсорского баланса). */
    public long sponsorPriceFor(AppUser user, RewardItem item) {
        return "telegram_stars".equals(item.getPurchaseGroup())
                ? healthRatioService.starsPriceFor(user, item, true)
                : healthRatioService.sponsorShopPrice(item); // с 17.12.2026 - закупка x 1,18 в целых рублях, без «номинала каталога» для мелочи
    }

    /** С этой даты следующий скин нельзя купить, пока нет отзыва о прошлом выданном (25.11.2026, решение владельца). */
    public static final LocalDateTime SKIN_REVIEW_LOCK_SINCE = LocalDateTime.of(2026, 11, 25, 0, 0);

    /** userData - то, что игрок ввёл при покупке (для вывода в Stars это юзернейм получателя): проверяется ДО списания EXC.
     *  fromSponsor: оплата токенами спонсорского баланса (18.11.2026): без месячных лимитов трат и вывода и проверок ценовых слоёв магазина; блок CS2, возраст, пауза, регион (checkProtectionBlocks) и «1 заявка вывода в сутки» остаются. */
    @Transactional
    private boolean partnerOnlyWithdrawal() {
        return !appSettingRepository.findById("exc.convert.partner.only")
                .map(ru.gamebot.platform.domain.model.AppSetting::getValue)
                .map(v -> "false".equalsIgnoreCase(v.trim()))
                .orElse(false);
    }

    public RewardRequest createRewardRequest(AppUser user, RewardItem rewardItem, String userData, boolean fromSponsor) {
        return createRewardRequest(user, rewardItem, userData, fromSponsor, false);
    }

    /** Пакет звёзд с баланса звёзд: лимит вывода списывается по 1,75 ₽ за звезду, защитные проверки те же, что у покупки за рубли. */
    @Transactional
    public RewardRequest createStarsRequest(AppUser user, RewardItem rewardItem, String userData) {
        if (!withdrawBudgetService.lockOn()) throw new IllegalArgumentException("Вывод звёзд сейчас недоступен.");
        requireCryptoStarsPhone(user);
        return createRewardRequest(user, rewardItem, userData, true, true);
    }

    /** Курс звезды (23.12.2026, владелец согласовал): 1 ⭐ = 175 EXC = 1,75 ₽ (в единицах рублёвого баланса тоже 175). */
    public static final long EXC_PER_STAR = 175;
    public static final long STAR_RUB_UNITS = 175;
    public static final int STARS_MAX_PACKAGE = 500;

    public static int starsInPackage(RewardItem item) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+)\\s*⭐").matcher(item.getTitle());
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    /** Обмен EXC на звёзды: списывается ровно за целые звёзды. Возвращает число звёзд. */
    @Transactional
    public long convertExcToStars(AppUser user, long excAmount) {
        if (!withdrawBudgetService.lockOn()) throw new IllegalArgumentException("Обмен на звёзды сейчас недоступен.");
        AppUser lockedUser = appUserRepository.findByIdForUpdate(user.getId())
                .orElseThrow(() -> new IllegalArgumentException("Пользователь не найден."));
        String block = sponsorWithdrawalBlock(lockedUser);
        if (block != null) throw new IllegalArgumentException(block);
        requireCurrency(lockedUser, "stars");
        if (excAmount < MIN_CONVERT_EXC) throw new IllegalArgumentException("Минимальная сумма обмена — 1 000 EXC.");
        long stars = excAmount / EXC_PER_STAR;
        long cost = stars * EXC_PER_STAR;
        if (cost > lockedUser.getCoins()) throw new IllegalArgumentException("Недостаточно EXC. Ваш баланс: " + lockedUser.getCoins() + " EXC.");
        excTx.creditExc(lockedUser, -cost, ExcTransactionService.CONVERT, "Обмен на звёзды → " + stars + " ⭐");
        appUserRepository.addStars(lockedUser.getId(), stars);
        return stars;
    }

    private RewardRequest createRewardRequest(AppUser user, RewardItem rewardItem, String userData, boolean fromSponsor, boolean starsPay) {
        AppUser lockedUser = appUserRepository.findByIdForUpdate(user.getId())
                .orElseThrow(() -> new IllegalArgumentException("Пользователь не найден."));

        // Покупать можно только то, что реально лежит в каталоге: раньше POST /api/shop/items/{id}/purchase принимал ЛЮБОЙ id —
        // в том числе скрытые «виртуальные» позиции чужих выводов («Вывод N EXC → M ₽», active=false), что обходило проверки
        // вывода и позволяло взять старый курс (аудит вывода 2026-10-03).
        if (!rewardItem.isActive() || rewardItem.isComingSoon()) {
            throw new IllegalArgumentException("Эта позиция сейчас недоступна.");
        }
        // 22.12.2026 (владелец): при замке вывода магазин открывает лимит вывода (покупка за рубли списывает его 1:1), общий выключатель /shopclose тогда не действует
        if (shopClosureService.closed() && !withdrawBudgetService.lockOn() && !WITHDRAWAL_CATEGORY.equals(rewardItem.getCategory()) && !"Кастомизация".equals(rewardItem.getCategory())) {
            throw new IllegalArgumentException(ShopClosureService.MESSAGE);
        }
        // 21-22.12.2026 (владелец): при замке вывода покупки за рубли (звёзды Telegram, Steam, CS2 и др. из каталога наград) возможны только в пределах лимита вывода:
        // лимит списывается 1:1 ниже и возвращается при отмене/отказе. Кастомизация (рамки) лимит не тратит.
        boolean starsFromLimit = fromSponsor && withdrawBudgetService.lockOn() && !"Кастомизация".equals(rewardItem.getCategory()) && !"avatar_frame".equals(rewardItem.getPurchaseGroup());
        boolean starsItem = "telegram_stars".equals(rewardItem.getPurchaseGroup());
        int packStars = starsPay ? starsInPackage(rewardItem) : 0;
        if (starsPay && (!starsItem || packStars <= 0 || packStars > STARS_MAX_PACKAGE)) {
            throw new IllegalArgumentException("Эта позиция сейчас недоступна.");
        }
        // 23.12.2026 (владелец): звёзды за рубли убраны - только из баланса звёзд
        if (!starsPay && starsItem && fromSponsor && withdrawBudgetService.lockOn()) {
            throw new IllegalArgumentException("Звёзды теперь обмениваются из EXC: «Кошелёк» → «Обменять EXC» → «В звёзды».");
        }
        // Кейсы и скины CS2 (24.11.2026): ссылка обмена Steam проверяется до списания EXC - по ней автовыдача отправляет предмет
        if (Cs2CaseAutoIssueService.isAutoGroup(rewardItem.getPurchaseGroup()) && Cs2CaseAutoIssueService.parseTradeUrl(userData) == null) {
            throw new IllegalArgumentException("Неверная ссылка обмена Steam. Нужна ссылка вида steamcommunity.com/tradeoffer/new/?partner=…&token=… "
                    + "(Steam → Инвентарь → Предложения обмена → «Кто может отправлять мне предложения обмена?»).");
        }
        // 17.12.2026 (владелец): покупки за EXC в магазине (кейсы, скины, подарочные карты и т.д.) - тоже способ вывести накопленные токены,
        // поэтому открываются тем же условием, что обмен на рубли. Кастомизация (бесплатна для проекта) и оплата спонсорским балансом не затрагиваются.
        if (!fromSponsor && partnerOnlyWithdrawal() && !WITHDRAWAL_CATEGORY.equals(rewardItem.getCategory())
                && !"Кастомизация".equals(rewardItem.getCategory()) && !partnerUnlockService.isUnlocked(lockedUser.getId())) {
            throw new IllegalArgumentException("Покупки за EXC в магазине открываются после квестов от партнёров: " + partnerUnlockService.progressText(lockedUser.getId())
                    + ".\nИх можно взять в «Спонсорских квестах» и «Игровых партнёрах», накопленные EXC остаются у тебя.");
        }
        if (WITHDRAWAL_CATEGORY.equals(rewardItem.getCategory())) {
            // Вывод через каталог — только Telegram Stars; рубли и TON идут своими методами. «1 заявка в сутки» проверяем
            // здесь, под блокировкой игрока: раньше она стояла только на входе в меню и обходилась старыми кнопками и параллельными запросами.
            if (!"telegram_stars".equals(rewardItem.getPurchaseGroup())) {
                throw new IllegalArgumentException("Эта позиция сейчас недоступна.");
            }
            // 17.12.2026 (владелец): звёзды за EXC - тоже вывод накопленных токенов, как и обмен на рубли: только после карты банка-партнёра.
            // Оплата токенами спонсорского баланса (fromSponsor) не затрагивается. Выключатель: app_settings 'exc.convert.partner.only' = false.
            if (!fromSponsor && partnerOnlyWithdrawal() && !partnerUnlockService.isUnlocked(lockedUser.getId())) {
                throw new IllegalArgumentException("Вывод в звёзды открывается после квестов от партнёров: " + partnerUnlockService.progressText(lockedUser.getId())
                        + ".\nИх можно взять в «Спонсорских квестах» и «Игровых партнёрах», накопленные EXC остаются у тебя.");
            }
            // Телефон нужен для ВСЕХ способов вывода (раньше звёзды обходили проверку: дубли аккаунтов ловятся именно по номеру, 05.10.2026)
            if (!lockedUser.isPhoneTelegramVerified()) {
                throw new IllegalArgumentException("Для вывода нужно подтвердить номер телефона.");
            }
            checkDestinationNotBlocked(lockedUser, starsUsernameKey(userData), "@" + String.valueOf(userData).trim().replaceFirst("^@", ""));
            checkStarsUsernameNotShared(lockedUser, userData);
            checkWithdrawalAllowed(lockedUser);
            if (hasWithdrawalTodayOrPending(lockedUser)) {
                throw new IllegalArgumentException("Лимит: 1 заявка на вывод в сутки. Следующую можно создать через 24 часа после предыдущей.");
            }
        }

        // 4-layer shop limits check (throws IllegalArgumentException on violation); токены спонсорского баланса уже оплачены спонсором, лимитов нет
        if (!fromSponsor) {
            shopLimitService.checkAllLimits(lockedUser, rewardItem);
        } else {
            shopLimitService.checkProtectionBlocks(lockedUser, rewardItem); // блок, возраст, пауза и регион действуют и при оплате EXCASH (29.11.2026)
        }

        // Замок отзыва о скине: бот предупреждает раньше (экран со звёздами), здесь он закрывает покупку из мини-аппа и по старым кнопкам
        if (Cs2SkinCatalog.GROUP.equals(rewardItem.getPurchaseGroup())
                && !rewardRequestRepository.findIssuedWithoutReview(lockedUser, Cs2SkinCatalog.GROUP, SKIN_REVIEW_LOCK_SINCE).isEmpty()) {
            throw new IllegalArgumentException("⭐ Сначала оцените прошлый скин: в боте откройте «Скины CS2», выберите любой и нажмите «Обменять» - бот попросит оценку.");
        }

        boolean isAvatarFrame = "avatar_frame".equals(rewardItem.getPurchaseGroup());

        // Донат-игры (гемы, UC, G-Coin, Steam): за EXC только скидка в звёздах (06.11.2026), 100% EXC закрыты; целиком рублями с баланса можно (17.12.2026)
        if (!fromSponsor && rewardItem.getPurchaseGroup() != null && !GemPurchaseService.packagesFor(rewardItem.getPurchaseGroup()).isEmpty()) {
            throw new IllegalArgumentException("Этот товар оплачивается звёздами в боте или рублями на сайте egc-club.online.");
        }

        if (isAvatarFrame && isFrameOwned(lockedUser, rewardItem.getAvatarFrameImage())) {
            throw new IllegalArgumentException("Эта рамка уже в вашей коллекции. Переключитесь бесплатно в профиле.");
        }

        long price = starsPay ? packStars * STAR_RUB_UNITS
                : fromSponsor ? sponsorPriceFor(lockedUser, rewardItem) : healthRatioService.effectivePriceFor(lockedUser, rewardItem);

        // 3.3 Withdrawal limit check (min 5000 EXC per model)
        if (!fromSponsor && price < 5_000) {
            price = rewardItem.getPriceCoins(); // small items bypass withdrawal tracking
        }

        if (starsPay) {
            if (lockedUser.getStarsBalance() < packStars) {
                throw new IllegalArgumentException("Не хватает звёзд. Нужно " + packStars + " ⭐.");
            }
        } else if (fromSponsor) {
            if (lockedUser.getSponsorCoins() < price) {
                throw new IllegalArgumentException("Не хватает рублей. Нужно " + RubleText.rub(price) + ".");
            }
        } else if (lockedUser.getCoins() < price) {
            throw new IllegalArgumentException("Недостаточно EXC. Нужно " + price + " EXC.");
        }

        boolean isWithdrawalItem = WITHDRAWAL_CATEGORY.equals(rewardItem.getCategory());
        if (!isAvatarFrame && !fromSponsor) {
            // Звёзды (категория «Вывод») идут в лимит вывода, остальные товары - в отдельный лимит трат в магазине (5 x лимит вывода)
            long remaining = isWithdrawalItem ? sinkShopService.getRemainingWithdrawalLimit(lockedUser) : sinkShopService.getRemainingShopLimit(lockedUser);
            if (price > remaining) {
                throw new IllegalArgumentException((isWithdrawalItem ? "Превышен месячный лимит вывода. Доступно ещё: " : "Превышен месячный лимит трат в магазине. Доступно ещё: ")
                        + remaining + " EXC.");
            }
        }

        long exchangedPart = starsPay ? price : fromSponsor ? excTx.exchangedShareOf(lockedUser, price) : 0;
        long starsBudgetSpent = 0;
        if (starsFromLimit) {
            long limitLeft = withdrawBudgetService.budgetUnits(lockedUser.getId());
            if (limitLeft < price) {
                throw new IllegalArgumentException(limitLeft <= 0
                        ? "Покупки открываются после лимита вывода. Увеличить лимит можно любым удобным способом."
                        : "Не хватает лимита: нужно " + RubleText.rub(price) + ", доступно " + RubleText.rub(limitLeft) + ". Увеличить лимит можно любым удобным способом.");
            }
            String payoutBlock = rubPayoutBlock(lockedUser);
            if (payoutBlock != null) throw new IllegalArgumentException(payoutBlock);
            withdrawBudgetService.spend(lockedUser, price); // не хватает лимита - исключение с понятным текстом, ничего не списано
            starsBudgetSpent = price;
        }
        if (starsPay) {
            if (appUserRepository.spendStars(lockedUser.getId(), packStars) == 0) {
                throw new IllegalArgumentException("Не хватает звёзд.");
            }
        } else if (fromSponsor) {
            excTx.creditSponsor(lockedUser, -price, ExcTransactionService.SHOP_BUY, "Покупка за рубли: " + rewardItem.getTitle());
        } else {
            excTx.creditExc(lockedUser, -price, ExcTransactionService.SHOP_BUY, "Покупка: " + rewardItem.getTitle());
        }
        if (!isAvatarFrame && !fromSponsor) {
            // Рамки не учитываются в месячном лимите трат и не ставят cooldown — по требованию пользователя,
            // они полностью без ограничений и не должны мешать другим покупкам в магазине.
            if (isWithdrawalItem) {
                sinkShopService.recordWithdrawal(lockedUser, price);
            } else {
                sinkShopService.recordShopSpend(lockedUser, price);
            }
            // Вывод в звёздах не должен ставить общий ценовой cooldown — иначе он блокировал бы
            // покупку несвязанных товаров магазина в том же ценовом диапазоне (см. ShopLimitService.checkAllLimits).
            // кулдаун между покупками отменён 06.11.2026 (recordPurchaseCooldown больше не вызывается)
        }

        RewardRequest request = new RewardRequest();
        request.setFromSponsor(fromSponsor);
        request.setExchangedPart(exchangedPart);
        request.setUser(lockedUser);
        request.setRewardItem(rewardItem);
        request.setCreatedAt(LocalDateTime.now());
        request.setDisplayId(rewardRequestRepository.findMaxShopDisplayId() + 1);
        // Снимок реально списанной суммы — rewardItem переиспользуется всеми покупками этой позиции,
        // а effectivePrice меняется вместе с Health Ratio, так что позже (при отмене/отклонении) без
        // этого снимка невозможно узнать, сколько было списано именно в этот раз.
        request.setPaidPriceCoins(price);
        request.setBudgetSpentUnits(starsBudgetSpent);
        request.setStarsSpent(packStars);
        if (userData != null && !userData.isBlank()) {
            request.setPayoutDetails(userData);
        }

        if (rewardItem.getAvatarFrameColor() != null) {
            // Цифровая косметика — применяется мгновенно, без очереди на одобрение администратора
            lockedUser.setAvatarFrameColor(rewardItem.getAvatarFrameColor());
            lockedUser.setAvatarFrameImage(rewardItem.getAvatarFrameImage());
            addOwnedFrame(lockedUser, rewardItem.getAvatarFrameImage());
            userService.save(lockedUser);
            request.setStatus(RewardRequestStatus.APPROVED);
        } else {
            request.setStatus(RewardRequestStatus.PENDING);
        }
        RewardRequest savedRequest = rewardRequestRepository.save(request);
        eventPublisher.publishEvent(new ru.gamebot.platform.event.RewardRequestStatusEvent(this, savedRequest.getId()));
        if (Cs2CaseAutoIssueService.isAutoGroup(rewardItem.getPurchaseGroup())) {
            eventPublisher.publishEvent(new Cs2CaseAutoIssueService.Created(savedRequest.getId())); // автовыдача стартует после коммита
        }
        return savedRequest;
    }

    public List<RewardRequest> findPendingRequests() {
        List<RewardRequest> pending = rewardRequestRepository.findAllByStatusOrderByCreatedAtAsc(RewardRequestStatus.PENDING);
        List<RewardRequest> inProgress = rewardRequestRepository.findAllByStatusOrderByCreatedAtAsc(RewardRequestStatus.IN_PROGRESS);
        return java.util.stream.Stream.concat(pending.stream(), inProgress.stream())
                .filter(r -> !"Вывод".equals(r.getRewardItem().getCategory()))
                .toList();
    }

    /** Очередь заявок на вывод. Приоритет EGC Pass (одна из привилегий подписки) реализован именно здесь —
     *  подписчики (на момент просмотра очереди) идут первыми, внутри каждой группы порядок по времени
     *  создания. Раньше «приоритет» был лишь бейджем внутри карточки заявки, а сама очередь сортировалась
     *  только по дате — обещание подписки ничего не значило на практике. sorted() у упорядоченного потока
     *  стабилен, поэтому порядок по createdAt внутри групп сохраняется. */
    public List<RewardRequest> findPendingWithdrawals() {
        return rewardRequestRepository.findAllByStatusAndRewardItemCategoryOrderByCreatedAtAsc(
                        RewardRequestStatus.PENDING, "Вывод")
                .stream()
                .sorted(java.util.Comparator.comparing((RewardRequest r) -> !userService.isEgcPassActive(r.getUser())))
                .toList();
    }

    /** Фраза для подтверждения заявки на вывод — только у подписчиков EGC Pass (и только пока подписка
     *  активна). Пустая строка для остальных, чтобы можно было просто дописывать к сообщению. */
    public String withdrawalPriorityNote(AppUser user) {
        return userService.isEgcPassActive(user)
                ? " ⭐ Приоритет EGC Pass: ваша заявка рассматривается в первую очередь, обычно в течение " + PassPayoutSlaService.SLA_HOURS + " часов."
                : "";
    }

    public org.springframework.data.domain.Page<RewardRequest> findWithdrawalHistory(int page) {
        return rewardRequestRepository.findAllByRewardItemCategoryOrderByCreatedAtDesc(
                "Вывод", org.springframework.data.domain.PageRequest.of(page, 10));
    }

    public boolean hasPendingWithdrawal(AppUser user) {
        return rewardRequestRepository.countPendingWithdrawalsByUser(user) > 0;
    }

    /** id игроков, которым уже выплачивался вывод. */
    public java.util.Set<Long> userIdsWithPaidWithdrawals() {
        return new java.util.HashSet<>(rewardRequestRepository.findUserIdsWithPaidWithdrawals());
    }

    public long countIssuedShopRewards(AppUser user) {
        return rewardRequestRepository.countIssuedShopRewardsByUser(user);
    }

    /** Проверка гибридной оплаты доната: можно ли игроку заплатить excAmount EXC за позицию item (ранг, защита, лимит трат, баланс); null - можно, иначе текст отказа. */
    public String hybridPurchaseBlock(AppUser user, RewardItem item, long excAmount) {
        try {
            shopLimitService.checkLevelAccess(user, item);
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
        String eligibility = shopLimitService.shopEligibilityBlock(user);
        if (eligibility != null) return eligibility;
        String ageBlock = shopLimitService.realValueAgeBlock(user, item);
        if (ageBlock != null) return ageBlock;
        if (user.getCoins() < excAmount) {
            return "Недостаточно EXC: нужно " + excAmount + ", у вас " + user.getCoins() + ".";
        }
        long remaining = sinkShopService.getRemainingShopLimit(user);
        if (excAmount > remaining) {
            return "Достигнут лимит трат в магазине: осталось " + remaining + " EXC в этом месяце.";
        }
        return null;
    }

    /** Скидка за рубли при донате: можно ли списать units (100 = 1 ₽) с рублёвого баланса за позицию item (ранг, допуск к покупкам, возраст, баланс); null - можно, иначе текст отказа. Лимит трат EXC сюда не относится. */
    public String hybridSponsorBlock(AppUser user, RewardItem item, long units) {
        try {
            shopLimitService.checkLevelAccess(user, item);
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
        String eligibility = shopLimitService.shopEligibilityBlock(user);
        if (eligibility != null) return eligibility;
        String ageBlock = shopLimitService.realValueAgeBlock(user, item);
        if (ageBlock != null) return ageBlock;
        if (user.getSponsorCoins() < units) {
            return "Недостаточно рублей: нужно " + RubleText.rub(units) + ", у вас " + RubleText.rub(user.getSponsorCoins()) + ".";
        }
        return null;
    }

    /** Списывает рублёвую часть скидки за рубли (после успешной оплаты звёзд): баланс проверяется под блокировкой игрока. */
    @Transactional
    public void chargeHybridSponsor(AppUser user, long units, String description) {
        if (withdrawBudgetService.lockOn()) throw WithdrawBudgetService.closedMethod();
        AppUser locked = appUserRepository.findByIdForUpdate(user.getId())
                .orElseThrow(() -> new IllegalArgumentException("Пользователь не найден."));
        if (locked.getSponsorCoins() < units) {
            throw new IllegalArgumentException("Недостаточно рублей для оплаты.");
        }
        excTx.creditSponsor(locked, -units, ExcTransactionService.SHOP_BUY, description);
    }

    /** Списывает EXC-часть гибридной оплаты (после успешной оплаты звёзд): баланс и лимит проверяются под блокировкой игрока. */
    @Transactional
    public void chargeHybridExc(AppUser user, long excAmount, String description) {
        AppUser locked = appUserRepository.findByIdForUpdate(user.getId())
                .orElseThrow(() -> new IllegalArgumentException("Пользователь не найден."));
        if (locked.getCoins() < excAmount) {
            throw new IllegalArgumentException("Недостаточно EXC для гибридной оплаты.");
        }
        if (excAmount > sinkShopService.getRemainingShopLimit(locked)) {
            throw new IllegalArgumentException("Превышен лимит трат в магазине.");
        }
        excTx.creditExc(locked, -excAmount, ExcTransactionService.SHOP_BUY, description);
        sinkShopService.recordShopSpend(locked, excAmount);
    }

    /** Последние данные для выдачи (email/ID), которые игрок указывал в заявках этой группы наград; null - не указывал. */
    public String lastPayoutDetails(AppUser user, String purchaseGroup) {
        if (purchaseGroup == null || purchaseGroup.isBlank()) return null;
        if (Cs2CaseAutoIssueService.isAutoGroup(purchaseGroup)) return lastTradeUrl(user);
        List<String> found = rewardRequestRepository.findRecentPayoutDetails(user, purchaseGroup, org.springframework.data.domain.PageRequest.of(0, 1));
        return found.isEmpty() ? null : found.get(0);
    }

    /** Ссылка обмена Steam общая для кейсов, скинов и капсул (29.11.2026): берём из самой свежей заявки любой из этих групп, в том числе отклонённой
     *  или отменённой (непринятый обмен или скрытый инвентарь ссылку неверной не делают). Ссылки, отклонённые как неподошедшие, не предлагаем. */
    private String lastTradeUrl(AppUser user) {
        java.util.Set<String> bad = new java.util.HashSet<>();
        for (Object[] row : rewardRequestRepository.findRecentPayoutRows(user, Cs2CaseAutoIssueService.AUTO_GROUPS,
                org.springframework.data.domain.PageRequest.of(0, 30))) {
            String link = ((String) row[0]).trim();
            String comment = row[2] == null ? "" : (String) row[2];
            if (row[1] == RewardRequestStatus.REJECTED && comment.contains(Cs2CaseAutoIssueService.BAD_LINK_REASON)) {
                bad.add(link);
            } else if (!bad.contains(link) && Cs2CaseAutoIssueService.parseTradeUrl(link) != null) {
                return link;
            }
        }
        return null;
    }

    /** EXC, выведенные игроком за всё время любым способом (без отклонённых и отменённых заявок). */
    public long totalWithdrawnExc(AppUser user) {
        return rewardRequestRepository.sumActiveWithdrawalExcByUser(user);
    }

    public boolean hasWithdrawalTodayOrPending(AppUser user) {
        LocalDateTime since = LocalDateTime.now().minusHours(24);
        return rewardRequestRepository.countWithdrawalsByUserSince(user, since) > 0
                || rewardRequestRepository.countPendingWithdrawalsByUser(user) > 0;
    }

    public long countPaidWithdrawalsByUser(AppUser user) {
        return rewardRequestRepository.countPaidWithdrawalsByUser(user);
    }

    public long countPendingWithdrawalsByUser(AppUser user) {
        return rewardRequestRepository.countPendingWithdrawalsByUser(user);
    }

    /** Последние выплаченные выводы (самые свежие первыми) - для ленты выплат в боте. */
    public List<RewardRequest> recentApprovedWithdrawals(int limit) {
        return rewardRequestRepository.findRecentApprovedWithdrawals(org.springframework.data.domain.PageRequest.of(0, Math.max(1, limit)));
    }

    /** Последние выданные награды магазина (самые свежие первыми) - для ленты выплат рядом с выводами. */
    public List<RewardRequest> recentIssuedRewards(int limit) {
        return rewardRequestRepository.findRecentIssuedRewards(org.springframework.data.domain.PageRequest.of(0, Math.max(1, limit)));
    }

    /** Выданные награды магазина, закрытые не раньше since (итоги ленты выплат). */
    public List<RewardRequest> issuedRewardsSince(java.time.LocalDateTime since) {
        return rewardRequestRepository.findIssuedRewardsSince(since);
    }

    /** Рублёвый эквивалент выданной награды магазина: фиксируется при выдаче (approveRequest) по курсу фонда на этот момент;
     *  у наград, выданных до появления фиксации, - пересчёт по текущему курсу. */
    public long shopRewardRub(RewardRequest req) {
        if (req.getFixedRubValue() != null) {
            return req.getFixedRubValue();
        }
        return Math.round(actualPaidPrice(req) * healthRatioService.getCurrentRatio() / 100.0);
    }

    /** Выплаченные выводы, созданные не раньше since (для итогов ленты: за сутки, за неделю). */
    public List<RewardRequest> approvedWithdrawalsSince(java.time.LocalDateTime since) {
        return rewardRequestRepository.findApprovedWithdrawalsSince(since);
    }

    public List<RewardRequest> findDuplicateDestinationWithdrawals(RewardRequest req) {
        String pd = req.getPayoutDetails();
        if (pd == null || pd.isBlank()) return List.of();
        String key;
        if (pd.startsWith("TON:")) {
            String after = pd.substring(4);
            String exchangeAddr = after.split(":rubles=")[0].trim();
            if (exchangeAddr.matches("(?i)(pionex|bybit) uid \\d+")) {
                key = exchangeAddr; // UID биржи целиком: иначе ключом становилось бы слово «Pionex» и ловились бы все чужие заявки
            } else {
                int space = after.indexOf(' ');
                key = (space > 0 ? after.substring(0, space) : after).trim();
            }
        } else {
            String[] rub = splitRubDetails(pd);
            key = rub != null ? rub[1] : pd.trim();
        }
        if (key.isBlank()) return List.of();
        return rewardRequestRepository.findApprovedWithdrawalsWithPayoutDetailsContaining("%" + key + "%", req.getUser());
    }

    /** Другие аккаунты с живой заявкой на те же реквизиты (рубли/кошелёк по нормализованному ключу, Stars - по юзернейму): тот же критерий, что у алерта
     *  «Вывод на чужие реквизиты» (checkDestinationNotShared), чтобы модератор видел это прямо в карточке заявки и в проверке игрока. */
    public List<AppUser> findOtherAccountsSharingDestination(RewardRequest req) {
        String pd = req.getPayoutDetails();
        if (pd == null || pd.isBlank() || req.getUser() == null) return List.of();
        boolean stars = req.getRewardItem() != null && "telegram_stars".equals(req.getRewardItem().getPurchaseGroup());
        String key = stars ? starsUsernameKey(pd) : destinationKey(pd);
        if (key == null) return List.of();
        return rewardRequestRepository.findActiveWithdrawalsWithDetailsOfOtherUsers(req.getUser().getId()).stream()
                .filter(o -> stars
                        ? "telegram_stars".equals(o.getRewardItem().getPurchaseGroup()) && key.equals(starsUsernameKey(o.getPayoutDetails()))
                        : key.equals(destinationKey(o.getPayoutDetails())))
                .map(RewardRequest::getUser)
                .distinct()
                .toList();
    }

    /** Другие аккаунты, у которых есть заявка на награду с теми же данными выдачи (email/ID): признак мультиаккаунта. Служебные подстановки («данные запросит модератор») не сравниваются. */
    public List<AppUser> findOtherAccountsSharingRewardData(RewardRequest req) {
        String pd = req.getPayoutDetails();
        if (pd == null || pd.isBlank() || req.getUser() == null) return List.of();
        String key = pd.trim().toLowerCase();
        if (key.length() < 4 || key.contains("запросит модератор")) return List.of();
        return rewardRequestRepository.findOtherUsersRewardRequestsWithData(key, req.getUser()).stream()
                .map(RewardRequest::getUser)
                .distinct()
                .toList();
    }

    public List<RewardRequest> findUserRequests(AppUser user) {
        return rewardRequestRepository.findAllByUserOrderByCreatedAtDesc(user);
    }

    /** Сколько лимита вывода игрок уже израсходовал живыми и выплаченными заявками (единицы). */
    public long budgetSpentByUser(AppUser user) {
        return rewardRequestRepository.sumBudgetSpentByUser(user);
    }

    public long countPendingRequests() {
        return rewardRequestRepository.countNonWithdrawalByStatusIn(
                java.util.List.of(RewardRequestStatus.PENDING, RewardRequestStatus.IN_PROGRESS));
    }

    public long totalPaidOutExc() {
        return rewardRequestRepository.sumApprovedWithdrawalExc();
    }

    public long totalPaidOutExcSince(java.time.LocalDateTime since) {
        return rewardRequestRepository.sumApprovedWithdrawalExcSince(since);
    }

    /** Возвращает [rubTotal, tonRubEquivalent, starsTotal] — суммы в рублях по рублёвым и GRAM-выводам
     *  отдельно, и суммарное число звёзд Telegram по выводам через реселлера. */
    public long[] totalPaidOutRubAndTonRub() {
        return rubAndTonRubOf(rewardRequestRepository.findAllApprovedWithdrawals());
    }

    /** Номинал Stars в заявке на вывод («Telegram Stars - 1000 ⭐» → 1000); 0, если номинал не удалось прочитать. */
    public long starsAmountOf(RewardRequest r) {
        String title = r.getRewardItem() != null && r.getRewardItem().getTitle() != null ? r.getRewardItem().getTitle() : "";
        try {
            return Long.parseLong(title.replaceAll(".*- (\\d+).*", "$1"));
        } catch (Exception e) {
            return 0;
        }
    }

    private long[] rubAndTonRubOf(List<RewardRequest> requests) {
        long rubTotal = 0;
        long tonRubTotal = 0;
        long starsTotal = 0;
        for (var r : requests) {
            String pd = r.getPayoutDetails();
            RewardItem item = r.getRewardItem();
            String title = item != null ? item.getTitle() : "";
            if ("telegram_stars".equals(item != null ? item.getPurchaseGroup() : null)) {
                // "Telegram Stars - 50 ⭐" — номинал сразу после дефиса.
                String num = title.replaceAll(".*- (\\d+).*", "$1");
                try { starsTotal += Long.parseLong(num); } catch (Exception ignored) {}
            } else if (pd != null && (pd.startsWith("TON:") || pd.startsWith("USDT"))) {
                if (pd.contains("rubles=")) {
                    String num = pd.substring(pd.indexOf("rubles=") + 7).split("[^0-9]")[0];
                    try { tonRubTotal += Long.parseLong(num); } catch (Exception ignored) {}
                }
            } else if (title.contains("→") && title.contains("₽")) {
                // "Вывод N EXC → M ₽"
                String part = title.substring(title.lastIndexOf("→") + 2).trim();
                String num = part.split("[^0-9]")[0];
                try { rubTotal += Long.parseLong(num); } catch (Exception ignored) {}
            }
        }
        return new long[]{rubTotal, tonRubTotal, starsTotal};
    }

    /** Одна выплаченная заявка на вывод для аналитики. method: RUB, TON или STARS; exc - только выводы токенами EXC (у выводов с баланса рублей, GRAM и звёзд 0);
     *  rub - сумма в рублях (у старых выводов в Stars и старых заявок 0). */
    public record WithdrawalRow(long userId, LocalDateTime at, long exc, long rub, String method) {
        /** Рубли выплаты; если в заявке их нет - оценка по курсу EXC. */
        public long rubValue(double ratio) { return rub > 0 ? rub : Math.round(exc * ratio / 100.0); }
    }

    public List<WithdrawalRow> approvedWithdrawalRows() {
        List<WithdrawalRow> rows = new java.util.ArrayList<>();
        for (Object[] r : rewardRequestRepository.findApprovedWithdrawalRows()) {
            String group = (String) r[4];
            String details = (String) r[5];
            String method = "telegram_stars".equals(group) ? "STARS"
                    : (details != null && (details.startsWith("TON:") || details.startsWith("USDT"))) ? "TON" : "RUB";
            // paidPriceCoins у вывода с рублёвого баланса - это «копейки» (100 = 1 ₽), а не EXC
            boolean fromBalance = Boolean.TRUE.equals(r[6]);
            long units = ((Number) r[2]).longValue();
            long rub = ((Number) r[3]).longValue();
            if (fromBalance && rub <= 0) rub = units / UNITS_PER_RUB;
            rows.add(new WithdrawalRow(((Number) r[0]).longValue(), (LocalDateTime) r[1], fromBalance ? 0 : units, rub, method));
        }
        return rows;
    }

    public long countUniqueWithdrawalRecipients() {
        return rewardRequestRepository.countDistinctUsersWithApprovedWithdrawals();
    }

    public record WithdrawalPeriodStats(long count, long totalExc, long totalRub, long totalTonRub, long totalStars) {}

    /** Для поста в канал (недельный/месячный отчёт по выполненным выводам) — см. запрос пользователя
     *  2026-09-09. Период — скользящее окно от now-N дней, как и остальные N-дневные метрики в проекте
     *  (см. sendAdminStats), а не календарная неделя/месяц. */
    public WithdrawalPeriodStats withdrawalStatsSince(java.time.LocalDateTime since) {
        List<RewardRequest> requests = rewardRequestRepository.findApprovedWithdrawalsSince(since);
        long totalExc = requests.stream().mapToLong(this::actualPaidPrice).sum();
        long[] rubAndTon = rubAndTonRubOf(requests);
        return new WithdrawalPeriodStats(requests.size(), totalExc, rubAndTon[0], rubAndTon[1], rubAndTon[2]);
    }

    /** Выплаты админской статистики за [from, to) по дате выплаты. totalExc - только выводы токенами EXC. */
    public WithdrawalPeriodStats withdrawalStatsBetween(java.time.LocalDateTime from, java.time.LocalDateTime to) {
        List<RewardRequest> requests = rewardRequestRepository.findApprovedWithdrawalsPaidBetween(from, to);
        long totalExc = requests.stream().filter(r -> !r.isFromSponsor()).mapToLong(this::actualPaidPrice).sum();
        long[] rubAndTon = rubAndTonRubOf(requests);
        return new WithdrawalPeriodStats(requests.size(), totalExc, rubAndTon[0], rubAndTon[1], rubAndTon[2]);
    }

    /** Вывод со спонсорского баланса за окно [from, to): выплаченное (число, токены, ₽, TON в ₽, звёзды) и очередь (число заявок и токены). Аналитика, 18.11.2026. */
    public record SponsorWithdrawalStats(WithdrawalPeriodStats paid, long pendingCount, long pendingExc) {}

    public SponsorWithdrawalStats sponsorWithdrawalStats(java.time.LocalDateTime from, java.time.LocalDateTime to) {
        List<RewardRequest> paid = rewardRequestRepository.findApprovedSponsorWithdrawalsBetween(from, to);
        long[] rubAndTon = rubAndTonRubOf(paid);
        WithdrawalPeriodStats stats = new WithdrawalPeriodStats(paid.size(), paid.stream().mapToLong(this::actualPaidPrice).sum(),
                rubAndTon[0], rubAndTon[1], rubAndTon[2]);
        List<RewardRequest> pending = rewardRequestRepository.findPendingSponsorWithdrawals();
        stats = new WithdrawalPeriodStats(stats.count(), stats.totalExc() + rewardRequestRepository.sumApprovedMixedSponsorPartBetween(from, to),
                rubAndTon[0], rubAndTon[1], rubAndTon[2]);
        return new SponsorWithdrawalStats(stats, pending.size(),
                pending.stream().mapToLong(this::actualPaidPrice).sum() + rewardRequestRepository.sumPendingMixedSponsorPart());
    }

    /** Сколько из выплаченных за окно [from, to) выводов рублями получено обменом EXC (единицы, 100 = 1 ₽): эта часть - расход фонда, остальное оплатили партнёры. */
    public long sponsorWithdrawalExchangedPaid(java.time.LocalDateTime from, java.time.LocalDateTime to) {
        return rewardRequestRepository.sumApprovedSponsorExchangedBetween(from, to);
    }

    /** То же для заявок, ждущих выплаты. */
    public long sponsorWithdrawalExchangedPending() {
        return rewardRequestRepository.sumPendingSponsorExchanged();
    }

    public RewardRequest getRequest(Long requestId) {
        return rewardRequestRepository.findWithUserAndRewardItemById(requestId)
                .orElseThrow(() -> new IllegalArgumentException("Заявка не найдена."));
    }

    /** Блокирует строку заявки и возвращает её с игроком и позицией. Все изменения статуса идут через этот метод. */
    private RewardRequest lockAndGet(Long requestId) {
        rewardRequestRepository.findByIdForUpdate(requestId)
                .orElseThrow(() -> new IllegalArgumentException("Заявка не найдена."));
        return getRequest(requestId);
    }

    /** Понятное объяснение, почему с заявкой в этом статусе уже нельзя ничего делать. */
    private static String alreadyHandledMessage(RewardRequestStatus status) {
        return switch (status) {
            case APPROVED -> "Заявка уже выполнена (одобрена) — повторно ничего делать не нужно.";
            case REJECTED -> "Заявка уже отклонена, EXC возвращены игроку.";
            case CANCELLED -> "Заявка отменена игроком, EXC уже возвращены ему. Деньги или награду по ней НЕ выдавайте.";
            default -> "Заявка уже обработана.";
        };
    }

    @Transactional
    public RewardRequest takeInProgressRequest(Long requestId) {
        RewardRequest req = lockAndGet(requestId);
        if (req.getStatus() != RewardRequestStatus.PENDING) {
            throw new IllegalArgumentException(alreadyHandledMessage(req.getStatus()));
        }
        req.setStatus(RewardRequestStatus.IN_PROGRESS);
        eventPublisher.publishEvent(new ru.gamebot.platform.event.RewardRequestStatusEvent(this, req.getId()));
        return rewardRequestRepository.save(req);
    }

    @Transactional
    public RewardRequest approveRequest(Long requestId) {
        RewardRequest req = lockAndGet(requestId);
        if (req.getStatus() != RewardRequestStatus.PENDING && req.getStatus() != RewardRequestStatus.IN_PROGRESS) {
            throw new IllegalArgumentException(alreadyHandledMessage(req.getStatus()));
        }
        req.setStatus(RewardRequestStatus.APPROVED);
        eventPublisher.publishEvent(new ru.gamebot.platform.event.RewardRequestStatusEvent(this, req.getId()));
        req.setPaidAt(java.time.LocalDateTime.now());
        if (WITHDRAWAL_CATEGORY.equals(req.getRewardItem().getCategory())) {
            long rubles = parseRubFromTitle(req.getRewardItem().getTitle(), req.getRewardItem().getPriceCoins());
            healthRatioService.deductFromPayoutPool(rubles);
        } else if (req.getFixedRubValue() == null) {
            // Награда магазина: фиксируем рублёвый эквивалент на момент выдачи - для итогов ленты выплат (курс фонда потом меняется).
            // Только запись числа; на фонд, выплаты и отчёты по выводам не влияет (все они фильтруют категорию «Вывод»).
            try {
                req.setFixedRubValue(Math.round(actualPaidPrice(req) * healthRatioService.getCurrentRatio() / 100.0));
            } catch (Exception e) {
                // без эквивалента награда всё равно выдаётся, лента посчитает по текущему курсу
            }
        }
        return rewardRequestRepository.save(req);
    }

    private long parseRubFromTitle(String title, long excFallback) {
        if (title != null && title.contains("→")) {
            try {
                String after = title.substring(title.lastIndexOf('→') + 1).trim();
                return Long.parseLong(after.replaceAll("[^0-9]", ""));
            } catch (NumberFormatException ignored) {}
        }
        return excFallback / 100;
    }

    /** Сколько EXC реально было списано при создании ЭТОЙ заявки — приоритет у снимка paidPriceCoins
     *  (не совпадает с текущей rewardItem.getPriceCoins()/effectivePrice(), если Health Ratio с момента
     *  покупки изменился, а сам RewardItem — общий переиспользуемый каталог, не персональная копия).
     *  Фолбэк на старую логику — для заявок, созданных до появления этого поля. */
    public long actualPaidPrice(RewardRequest req) {
        if (req.getPaidPriceCoins() != null) {
            return req.getPaidPriceCoins();
        }
        boolean isWithdrawal = "Вывод".equals(req.getRewardItem().getCategory());
        return isWithdrawal ? req.getRewardItem().getPriceCoins() : effectivePrice(req.getRewardItem());
    }

    @Transactional
    public RewardRequest cancelRequest(Long requestId, AppUser requester) {
        RewardRequest req = lockAndGet(requestId);
        // Без этой проверки любой пользователь мог отменить ЧУЖУЮ заявку по угаданному/подобранному ID
        // и получить возврат EXC на СВОЙ баланс — реальная уязвимость, найдена при разработке API кошелька.
        if (!req.getUser().getTelegramId().equals(requester.getTelegramId())) {
            throw new IllegalArgumentException("Это не ваша заявка.");
        }
        if (req.getStatus() != RewardRequestStatus.PENDING) {
            throw new IllegalArgumentException("Заявку можно отменить только в статусе «Ожидает».");
        }
        req.setStatus(RewardRequestStatus.CANCELLED);
        eventPublisher.publishEvent(new ru.gamebot.platform.event.RewardRequestStatusEvent(this, req.getId()));
        long price = actualPaidPrice(req);
        if (req.getGramSpentUnits() > 0) return refundGramRequest(req, requester);
        if (req.getStarsSpent() > 0) return refundStarsRequest(req, requester);
        if (req.isFromSponsor()) {
            // Заявка со спонсорского баланса: токены возвращаются туда же, месячные счётчики вывода и трат не затрагиваются (их при создании не трогали)
            excTx.creditSponsor(requester, price, ExcTransactionService.SHOP_REFUND, "Отмена заявки: " + req.getRewardItem().getTitle(), req.getExchangedPart());
            withdrawBudgetService.refund(requester, req.getBudgetSpentUnits());
            return rewardRequestRepository.save(req);
        }
        excTx.creditExc(requester, price, ExcTransactionService.SHOP_REFUND, "Отмена заявки: " + req.getRewardItem().getTitle());
        if (req.getSponsorPart() > 0) { // смешанный вывод: рублёвая часть возвращается на рублёвый баланс
            excTx.creditSponsor(requester, req.getSponsorPart(), ExcTransactionService.SHOP_REFUND, "Отмена заявки: " + req.getRewardItem().getTitle());
        }
        // звёзды (категория «Вывод») возвращаются в лимит вывода, остальные товары - в лимит трат магазина (с 05.11.2026)
        // 09.11.2026: лимит возвращаем только если заявка создана в ЭТОМ месяце. Заявка прошлого месяца уже не лежит в счётчике (он обнулился),
        // и вычитание ломало бы лимит текущего месяца (игрок с живым выводом в новом месяце получал лишний лимит, отменяя старую заявку).
        if (createdInCurrentMonth(req)) {
            if (WITHDRAWAL_CATEGORY.equals(req.getRewardItem().getCategory())) {
                sinkShopService.reverseWithdrawal(requester, price);
            } else {
                sinkShopService.reverseShopSpend(requester, price);
            }
        }
        bonusCourseService.releaseBudget(req);
        return rewardRequestRepository.save(req);
    }

    /** Заявка создана в текущем календарном месяце (по часовому поясу сервера, тому же, что у месячных счётчиков вывода и трат). */
    private static boolean createdInCurrentMonth(RewardRequest req) {
        return req.getCreatedAt() == null || java.time.YearMonth.from(req.getCreatedAt()).equals(java.time.YearMonth.now());
    }

    /** Получатель отменил уже принятый обмен CS2: ставим метку в комментарий выданной заявки (по ней ShopLimitService держит 30-дневный блок).
     *  Статус и EXC не меняются. false - метка уже стоит, блок снят вручную или заявка не в статусе «выдана». */
    @Transactional
    public boolean markRecipientReversal(Long requestId, String marker) {
        RewardRequest req = lockAndGet(requestId);
        String old = req.getAdminComment() == null ? "" : req.getAdminComment();
        if (req.getStatus() != RewardRequestStatus.APPROVED || old.startsWith(marker) || old.startsWith("[блок снят вручную]")) {
            return false;
        }
        String comment = old.isEmpty() ? marker : marker + " " + old;
        req.setAdminComment(comment.length() > 255 ? comment.substring(0, 255) : comment);
        rewardRequestRepository.save(req);
        return true;
    }

    @Transactional
    public RewardRequest rejectRequest(Long requestId, String comment) {
        RewardRequest req = lockAndGet(requestId);
        if (req.getStatus() != RewardRequestStatus.PENDING && req.getStatus() != RewardRequestStatus.IN_PROGRESS) {
            throw new IllegalArgumentException(alreadyHandledMessage(req.getStatus()));
        }
        req.setStatus(RewardRequestStatus.REJECTED);
        eventPublisher.publishEvent(new ru.gamebot.platform.event.RewardRequestStatusEvent(this, req.getId()));
        req.setAdminComment(comment);
        AppUser user = req.getUser();
        boolean isWithdrawal = "Вывод".equals(req.getRewardItem().getCategory());
        long price = actualPaidPrice(req);
        if (req.getGramSpentUnits() > 0) return refundGramRequest(req, user);
        if (req.getStarsSpent() > 0) return refundStarsRequest(req, user);
        if (req.isFromSponsor()) {
            excTx.creditSponsor(user, price, ExcTransactionService.SHOP_REFUND, "Возврат (отклонение): " + req.getRewardItem().getTitle(), req.getExchangedPart());
            withdrawBudgetService.refund(user, req.getBudgetSpentUnits());
            return rewardRequestRepository.save(req);
        }
        excTx.creditExc(user, price, ExcTransactionService.SHOP_REFUND, "Возврат (отклонение): " + req.getRewardItem().getTitle());
        if (req.getSponsorPart() > 0) {
            excTx.creditSponsor(user, req.getSponsorPart(), ExcTransactionService.SHOP_REFUND, "Возврат (отклонение): " + req.getRewardItem().getTitle());
        }
        if (createdInCurrentMonth(req)) { // см. cancelRequest: заявка прошлого месяца месячный счётчик не трогает
            if (isWithdrawal) {
                sinkShopService.reverseWithdrawal(user, price);
            } else {
                sinkShopService.reverseShopSpend(user, price);
            }
        }
        bonusCourseService.releaseBudget(req);
        // Отклонение — не вина игрока, поэтому снимаем cooldown по ценовому диапазону товара (Layer 4)
        if (!isWithdrawal) {
            shopLimitService.reverseCooldown(user, req.getRewardItem().getPriceCoins());
        }
        return rewardRequestRepository.save(req);
    }

    public List<RewardItem> findAllRewards() {
        return rewardItemRepository.findAll().stream()
                .filter(i -> !WITHDRAWAL_CATEGORY.equals(i.getCategory()))
                .toList();
    }

    @Transactional
    public RewardItem save(RewardItem item) {
        return rewardItemRepository.save(item);
    }

    @Transactional
    public void deleteRewardItem(Long id) {
        RewardItem item = rewardItemRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Награда не найдена."));
        rewardRequestRepository.deleteAllByRewardItem(item);
        rewardItemRepository.delete(item);
    }

    @Transactional
    public RewardItem createRewardItem(String title, String description, String category, long priceCoins) {
        return createRewardItem(title, description, category, priceCoins, null);
    }

    @Transactional
    public RewardItem createRewardItem(String title, String description, String category, long priceCoins, String photoFileId) {
        RewardItem item = new RewardItem();
        item.setTitle(title);
        item.setDescription(description);
        item.setPhotoFileId(photoFileId);
        item.setCategory(category);
        item.setPriceCoins(priceCoins);
        item.setActive(true);
        item.setCreatedAt(LocalDateTime.now());
        return rewardItemRepository.save(item);
    }

    /** Строка пользователя блокируется на всё время проверки лимита ({@link AppUserRepository#findByIdForUpdate}) —
     * та же защита от гонки состояний, что и в {@link #createRewardRequest}. */
    @Transactional
    public RewardRequest createTonWithdrawalRequest(AppUser user, long excAmount, long rubles, long fixedRubUsed, String tonWallet) {
        return createTonWithdrawalRequest(user, excAmount, rubles, fixedRubUsed, tonWallet, false);
    }

    /** fromSponsor: оплата со спонсорского баланса (18.11.2026): без месячного лимита, порога и «курса дня»; проверки аккаунта (телефон, возраст, квесты, заморозка, 1 заявка в сутки, общий адрес) остаются. */
    @Transactional
    public RewardRequest createTonWithdrawalRequest(AppUser user, long excAmount, long rubles, long fixedRubUsed, String tonWallet, boolean fromSponsor) {
        // при замке GRAM выводится только с GRAM-баланса (createGramWithdrawalRequest)
        requireCryptoStarsPhone(user);
        if (fromSponsor && withdrawBudgetService.lockOn()) throw WithdrawBudgetService.closedMethod();
        AppUser lockedUser = appUserRepository.findByIdForUpdate(user.getId())
                .orElseThrow(() -> new IllegalArgumentException("Пользователь не найден."));

        if (fromSponsor) {
            String sponsorBlock = rubPayoutBlock(lockedUser);
            if (sponsorBlock != null) throw new IllegalArgumentException(sponsorBlock);
        } else {
            checkWithdrawalAllowed(lockedUser);
        }
        if (excAmount < MIN_WITHDRAWAL_EXC) {
            throw new IllegalArgumentException("Минимальная сумма вывода — 5 000 EXC.");
        }
        if (!fromSponsor && hasWithdrawalTodayOrPending(lockedUser)) {
            throw new IllegalArgumentException("Лимит: 1 заявка на вывод в сутки. Следующую можно создать через 24 часа после предыдущей.");
        }
        checkDestinationNotBlocked(lockedUser, destinationKey("TON:" + tonWallet), tonWallet);
        checkDestinationNotShared(lockedUser, "TON:" + tonWallet);

        if (fromSponsor) {
            if (excAmount % UNITS_PER_RUB != 0) {
                throw new IllegalArgumentException(WHOLE_RUBLES_ONLY);
            }
            if (excAmount > lockedUser.getSponsorCoins()) {
                throw new IllegalArgumentException("Недостаточно баланса.");
            }
        } else {
            long remaining = sinkShopService.getRemainingWithdrawalLimit(lockedUser);
            if (excAmount > remaining) {
                throw new IllegalArgumentException("Превышен месячный лимит вывода. Доступно ещё: " + remaining + " EXC.");
            }
            if (excAmount > lockedUser.getCoins()) {
                throw new IllegalArgumentException("Недостаточно EXC. Ваш баланс: " + lockedUser.getCoins() + " EXC.");
            }
        }

        // «Курс дня»: бонус к сумме в рублях (резерв бюджета под той же блокировкой игрока); итог входит в fixedRubValue, название заявки и сумму в TON. Со спонсорского баланса бонуса нет
        BonusCourseService.Applied bonus = fromSponsor ? null : bonusCourseService.applyToWithdrawal(lockedUser, rubles);
        long bonusRub = bonus == null ? 0 : bonus.bonusRub();
        rubles += bonusRub;

        RewardItem withdrawItem = new RewardItem();
        withdrawItem.setTitle("Вывод " + (fromSponsor ? "рублей" : excAmount + " EXC") + " → " + rubles + " ₽ (GRAM/TON)");
        withdrawItem.setDescription("Заявка на вывод в GRAM (TON) · Кошелёк: " + tonWallet);
        withdrawItem.setCategory("Вывод");
        withdrawItem.setPriceCoins(excAmount);
        withdrawItem.setActive(false);
        withdrawItem.setCreatedAt(LocalDateTime.now());
        RewardItem saved = rewardItemRepository.save(withdrawItem);

        long exchangedPart = fromSponsor ? excTx.exchangedShareOf(lockedUser, excAmount) : 0;
        if (fromSponsor) {
            excTx.creditSponsor(lockedUser, -excAmount, ExcTransactionService.WITHDRAWAL, "Вывод рублей → TON");
        } else {
            sinkShopService.recordWithdrawal(lockedUser, excAmount);
            if (fixedRubUsed > 0) {
                lockedUser.setFixedRubBalance(Math.max(0, lockedUser.getFixedRubBalance() - fixedRubUsed));
            }
            excTx.creditExc(lockedUser, -excAmount, ExcTransactionService.WITHDRAWAL, "Вывод → TON");
        }

        RewardRequest request = new RewardRequest();
        request.setFromSponsor(fromSponsor);
        request.setExchangedPart(exchangedPart);
        request.setUser(lockedUser);
        request.setRewardItem(saved);
        request.setStatus(RewardRequestStatus.PENDING);
        request.setCreatedAt(LocalDateTime.now());
        // Префикс "TON:" — новый формат. Старые заявки могли быть сохранены с "USDT·TON:" (до перехода на TON) —
        // код чтения (isCryptoWithdrawal/cryptoWalletFromPayoutDetails в GamePlatformBot) понимает оба варианта.
        request.setPayoutDetails("TON:" + tonWallet + ":rubles=" + rubles);
        request.setDisplayId(rewardRequestRepository.findMaxWithdrawalDisplayId() + 1);
        request.setFixedRubValue(rubles);
        request.setPaidPriceCoins(excAmount);
        applyBonusFields(request, bonus);
        RewardRequest savedWithdrawal = rewardRequestRepository.save(request);
        eventPublisher.publishEvent(new ru.gamebot.platform.event.RewardRequestStatusEvent(this, savedWithdrawal.getId()));
        return savedWithdrawal;
    }

    /** Строка пользователя блокируется на всё время проверки лимита ({@link AppUserRepository#findByIdForUpdate}) —
     * та же защита от гонки состояний, что и в {@link #createRewardRequest}. Лимит/баланс проверяются здесь
     * повторно (defense-in-depth) — раньше единственная проверка была на шаге ввода суммы, ДО этого метода. */
    @Transactional
    public RewardRequest createWithdrawalRequestWithDetails(AppUser user, long excAmount, long rubles, long fixedRubUsed, String payoutDetails) {
        return createWithdrawalRequestWithDetails(user, excAmount, rubles, fixedRubUsed, payoutDetails, false);
    }

    public boolean excConvertedInLastDay(AppUser user) {
        return excTx.convertedInLastDay(user);
    }

    /** Всего выведено и обменяно EXC (заявки на вывод и обмены на рубли): по этой сумме считается порог 10 000 EXC до карты банка-партнёра. */
    public long totalWithdrawnAndConvertedExc(AppUser user) {
        return totalWithdrawnExc(user) + excTx.convertedExcTotal(user);
    }

    /** Обмен EXC на рубли (13.12.2026, владелец): вместо вывода токенов. Те же допуски и месячный лимит ранга, что у вывода; курс передаёт вызывающий (ratio 0..1).
     *  Списывает EXC, зачисляет целые рубли на рублёвый баланс (sponsorCoins), возвращает зачисленные единицы (100 = 1 ₽). */
    @Transactional
    public long convertExcToRubles(AppUser user, long excAmount, double ratio) {
        AppUser lockedUser = appUserRepository.findByIdForUpdate(user.getId())
                .orElseThrow(() -> new IllegalArgumentException("Пользователь не найден."));
        // 23.12.2026 (владелец): обмен свободный - номер, возраст и срок проверяются на выводе рублей
        String exchangeBlock = sponsorWithdrawalBlock(lockedUser);
        if (exchangeBlock != null) throw new IllegalArgumentException(exchangeBlock);
        requireCurrency(lockedUser, "rub");
        // 20.12.2026 (владелец): лимит «1 обмен в сутки» снят, минимум обмена - 1 000 EXC (10 ₽).
        if (excAmount < MIN_CONVERT_EXC) {
            throw new IllegalArgumentException("Минимальная сумма обмена — 1 000 EXC.");
        }
        boolean freeConvert = withdrawBudgetService.lockOn(); // обмен свободный: вывод рублей ограничивает бюджет карты
        long remaining = freeConvert ? Long.MAX_VALUE : sinkShopService.getRemainingWithdrawalLimit(lockedUser);
        if (excAmount > remaining) {
            throw new IllegalArgumentException("Превышен месячный лимит ранга. Доступно ещё: " + remaining + " EXC.");
        }
        if (excAmount > lockedUser.getCoins()) {
            throw new IllegalArgumentException("Недостаточно EXC. Ваш баланс: " + lockedUser.getCoins() + " EXC.");
        }
        long units = (long) Math.floor(excAmount * ratio / UNITS_PER_RUB) * UNITS_PER_RUB;
        if (units <= 0) {
            throw new IllegalArgumentException("Сумма слишком мала для обмена.");
        }
        if (!freeConvert) sinkShopService.recordWithdrawal(lockedUser, excAmount);
        excTx.creditExc(lockedUser, -excAmount, ExcTransactionService.CONVERT, "Обмен на рубли → " + (units / UNITS_PER_RUB) + " ₽");
        excTx.creditSponsor(lockedUser, units, ExcTransactionService.CONVERT, "Обмен " + excAmount + " EXC на рубли");
        return units;
    }

    /** 23.12.2026 (владелец): пока на балансе есть основная валюта, EXC меняются только на неё. */
    private void requireCurrency(AppUser user, String target) {
        if (!withdrawBudgetService.lockOn()) return;
        List<String> held = MainCurrency.held(user.getSponsorCoins(), user.getGramUnits(), user.getStarsBalance());
        if (held.size() > 1) throw new IllegalArgumentException(multiCurrencyBlock(user));
        if (!held.isEmpty() && !held.contains(target)) {
            throw new IllegalArgumentException("Сейчас твоя валюта — " + MainCurrency.name(held.get(0)) + ".\nСменить её можно в разделе «Вывод».");
        }
    }

    /** 23.12.2026 (владелец): при нескольких балансах вывод и обмен закрыты, пока всё не переведено в одну валюту. */
    private String multiCurrencyBlock(AppUser user) {
        if (!withdrawBudgetService.lockOn()
                || MainCurrency.held(user.getSponsorCoins(), user.getGramUnits(), user.getStarsBalance()).size() < 2) return null;
        return "На балансе несколько валют.\nСначала переведи всё в одну в разделе «Вывод».";
    }

    /** Смена основной валюты - не чаще раза в 30 дней, чтобы нельзя было зарабатывать на курсе GRAM. */
    public static final int CURRENCY_SWITCH_DAYS = 30;
    private static final String CURRENCY_SWITCHED_KEY = "cur.switched.";

    /** Сколько дней ждать до следующей смены; 0 - можно сейчас. */
    public long currencySwitchWaitDays(Long telegramId) {
        return appSettingRepository.findById(CURRENCY_SWITCHED_KEY + telegramId)
                .map(AppSetting::getValue)
                .map(v -> {
                    try {
                        long passed = java.time.temporal.ChronoUnit.DAYS.between(java.time.LocalDate.parse(v), java.time.LocalDate.now());
                        return Math.max(0, CURRENCY_SWITCH_DAYS - passed);
                    } catch (java.time.format.DateTimeParseException e) {
                        return 0L;
                    }
                })
                .orElse(0L);
    }

    /** Снимает 30-дневную паузу смены валюты (по обращению игрока в поддержку). */
    public void resetCurrencySwitchWait(Long telegramId) {
        appSettingRepository.findById(CURRENCY_SWITCHED_KEY + telegramId).ifPresent(appSettingRepository::delete);
    }

    /** Что получится при переводе всех балансов в target: единицы этой валюты (рубли 100 = 1 ₽, GRAM 10 000 = 1, звёзды штуками). */
    public long currencySwitchPreview(AppUser user, String target) {
        long total = currencySwitchRubUnits(user, target);
        if ("gram".equals(target)) return gramUnitsForExc(total, liveGramRate()) + user.getGramUnits();
        if ("stars".equals(target)) return total / STAR_RUB_UNITS + user.getStarsBalance();
        return total + user.getSponsorCoins();
    }

    /** Рублёвая стоимость (единицы 100 = 1 ₽) всего, что уходит из остальных валют. */
    private long currencySwitchRubUnits(AppUser user, String target) {
        long total = 0;
        if (!"rub".equals(target)) total += Math.max(0, user.getSponsorCoins());
        if (!"gram".equals(target) && MainCurrency.held(0, user.getGramUnits(), 0).contains("gram")) {
            total += java.math.BigDecimal.valueOf(user.getGramUnits()).multiply(liveGramRate())
                    .divide(java.math.BigDecimal.valueOf(GRAM_UNIT / UNITS_PER_RUB), 0, java.math.RoundingMode.DOWN).longValue();
        }
        if (!"stars".equals(target)) total += Math.max(0, user.getStarsBalance()) * STAR_RUB_UNITS;
        return total;
    }

    /** Переводит все балансы в target и делает её основной. */
    @Transactional
    public void switchCurrency(AppUser user, String target) {
        if (!withdrawBudgetService.lockOn()) throw new IllegalArgumentException("Смена валюты сейчас недоступна.");
        AppUser lockedUser = appUserRepository.findByIdForUpdate(user.getId())
                .orElseThrow(() -> new IllegalArgumentException("Пользователь не найден."));
        String block = sponsorWithdrawalBlock(lockedUser);
        if (block != null) throw new IllegalArgumentException(block);
        List<String> held = MainCurrency.held(lockedUser.getSponsorCoins(), lockedUser.getGramUnits(), lockedUser.getStarsBalance());
        long wait = held.size() > 1 ? 0 : currencySwitchWaitDays(lockedUser.getTelegramId()); // сбор в одну валюту обязателен, его не задерживаем
        if (wait > 0) throw new IllegalArgumentException("Сменить валюту снова можно через " + wait + " дн.");
        if (held.stream().allMatch(target::equals)) throw new IllegalArgumentException("Переводить нечего.");
        long total = currencySwitchRubUnits(lockedUser, target);
        long received = "gram".equals(target) ? gramUnitsForExc(total, liveGramRate()) : "stars".equals(target) ? total / STAR_RUB_UNITS : total;
        if (received <= 0) throw new IllegalArgumentException("Сумма слишком мала для перевода.");
        long gram = lockedUser.getGramUnits();
        long stars = lockedUser.getStarsBalance();
        long rub = lockedUser.getSponsorCoins();
        String note = "Смена валюты на " + MainCurrency.name(target);
        if (!"gram".equals(target) && held.contains("gram") && appUserRepository.spendGram(lockedUser.getId(), gram) == 0) {
            throw new IllegalArgumentException("Баланс изменился, попробуй ещё раз.");
        }
        if (!"stars".equals(target) && stars > 0 && appUserRepository.spendStars(lockedUser.getId(), stars) == 0) {
            throw new IllegalArgumentException("Баланс изменился, попробуй ещё раз.");
        }
        if (!"rub".equals(target) && rub > 0) excTx.creditSponsor(lockedUser, -rub, ExcTransactionService.CURRENCY_SWITCH, note);
        if ("gram".equals(target)) {
            appUserRepository.addGram(lockedUser.getId(), received);
        } else if ("stars".equals(target)) {
            appUserRepository.addStars(lockedUser.getId(), received);
            long rest = total - received * STAR_RUB_UNITS; // меньше одной звезды - остаётся рублями
            if (rest > 0) excTx.creditSponsor(lockedUser, rest, ExcTransactionService.CURRENCY_SWITCH, note);
        } else {
            excTx.creditSponsor(lockedUser, received, ExcTransactionService.CURRENCY_SWITCH, note);
        }
        String key = CURRENCY_SWITCHED_KEY + lockedUser.getTelegramId();
        AppSetting setting = appSettingRepository.findById(key).orElseGet(() -> {
            AppSetting created = new AppSetting();
            created.setKey(key);
            return created;
        });
        setting.setValue(java.time.LocalDate.now().toString());
        appSettingRepository.save(setting);
    }

    public static final long GRAM_UNIT = 10_000L;
    private static final long GRAM_CENT = GRAM_UNIT / 100;

    /** Курс GRAM в рублях только настоящий: по запасному (биржа недоступна) не меняем и не выводим. */
    public java.math.BigDecimal liveGramRate() {
        java.math.BigDecimal rate = exchangeRateService.getTonRubRate();
        if (exchangeRateService.isUsingFallback() || rate == null || rate.signum() <= 0) {
            throw new IllegalArgumentException("Курс GRAM сейчас недоступен.\nПопробуй позже.");
        }
        return rate;
    }

    /** Сколько GRAM (десятитысячные) даёт excAmount EXC: 100 EXC = 1 ₽, делим на курс, вниз. */
    public static long gramUnitsForExc(long excAmount, java.math.BigDecimal rate) {
        return java.math.BigDecimal.valueOf(excAmount).multiply(java.math.BigDecimal.valueOf(100))
                .divide(rate, 0, java.math.RoundingMode.DOWN).longValueExact();
    }

    /** «1,66» - два знака, вниз. */
    public static String gramText(long units) {
        return String.format("%d,%02d", units / GRAM_UNIT, units % GRAM_UNIT / GRAM_CENT);
    }

    /** Сколько GRAM можно вывести сейчас: баланс и остаток лимита вывода по курсу, кратно 0,01. */
    public static long withdrawableGram(long balanceUnits, long budgetUnits, java.math.BigDecimal rate) {
        long byBudget = java.math.BigDecimal.valueOf(budgetUnits).multiply(java.math.BigDecimal.valueOf(GRAM_UNIT / UNITS_PER_RUB))
                .divide(rate, 0, java.math.RoundingMode.DOWN).longValue();
        long units = Math.max(0, Math.min(balanceUnits, byBudget));
        return units - units % GRAM_CENT;
    }

    /** Рублёвая стоимость GRAM по курсу, целые рубли вниз. */
    public static long gramRubles(long units, java.math.BigDecimal rate) {
        return java.math.BigDecimal.valueOf(units).multiply(rate)
                .divide(java.math.BigDecimal.valueOf(GRAM_UNIT), 0, java.math.RoundingMode.DOWN).longValue();
    }

    /** Обмен EXC на GRAM (23.12.2026, владелец): свободный, без лимитов; количество GRAM фиксируется в момент обмена. */
    @Transactional
    public long convertExcToGram(AppUser user, long excAmount, java.math.BigDecimal rate) {
        if (!withdrawBudgetService.lockOn()) throw new IllegalArgumentException("Обмен на GRAM сейчас недоступен.");
        AppUser lockedUser = appUserRepository.findByIdForUpdate(user.getId())
                .orElseThrow(() -> new IllegalArgumentException("Пользователь не найден."));
        String block = sponsorWithdrawalBlock(lockedUser);
        if (block != null) throw new IllegalArgumentException(block);
        requireCurrency(lockedUser, "gram");
        if (excAmount < MIN_CONVERT_EXC) throw new IllegalArgumentException("Минимальная сумма обмена — 1 000 EXC.");
        if (excAmount > lockedUser.getCoins()) throw new IllegalArgumentException("Недостаточно EXC. Ваш баланс: " + lockedUser.getCoins() + " EXC.");
        long units = gramUnitsForExc(excAmount, rate);
        if (units <= 0) throw new IllegalArgumentException("Сумма слишком мала для обмена.");
        excTx.creditExc(lockedUser, -excAmount, ExcTransactionService.CONVERT, "Обмен на GRAM → " + gramText(units));
        appUserRepository.addGram(lockedUser.getId(), units);
        return units;
    }

    /** Вывод с GRAM-баланса: лимит вывода списывается по курсу на момент заявки, игроку отправляется ровно gramUnits. */
    @Transactional
    public RewardRequest createGramWithdrawalRequest(AppUser user, long gramUnits, String tonWallet) {
        if (!withdrawBudgetService.lockOn()) throw new IllegalArgumentException("Вывод GRAM сейчас недоступен.");
        java.math.BigDecimal rate = liveGramRate();
        AppUser lockedUser = appUserRepository.findByIdForUpdate(user.getId())
                .orElseThrow(() -> new IllegalArgumentException("Пользователь не найден."));
        requireCryptoStarsPhone(lockedUser);
        String block = rubPayoutBlock(lockedUser);
        if (block != null) throw new IllegalArgumentException(block);
        long rubles = gramRubles(gramUnits, rate);
        long rubUnits = rubles * UNITS_PER_RUB;
        if (gramUnits <= 0 || rubUnits < MIN_WITHDRAWAL_EXC) {
            throw new IllegalArgumentException("Минимум для вывода GRAM — на " + RubleText.rub(MIN_WITHDRAWAL_EXC) + " по курсу.");
        }
        checkDestinationNotBlocked(lockedUser, destinationKey("TON:" + tonWallet), tonWallet);
        checkDestinationNotShared(lockedUser, "TON:" + tonWallet);
        withdrawBudgetService.spend(lockedUser, rubUnits);
        if (appUserRepository.spendGram(lockedUser.getId(), gramUnits) == 0) {
            throw new IllegalArgumentException("Недостаточно GRAM.");
        }

        RewardItem withdrawItem = new RewardItem();
        withdrawItem.setTitle("Вывод " + gramText(gramUnits) + " GRAM (≈" + rubles + " ₽)");
        withdrawItem.setDescription("Заявка на вывод GRAM (TON) · Кошелёк: " + tonWallet);
        withdrawItem.setCategory("Вывод");
        withdrawItem.setPriceCoins(rubUnits);
        withdrawItem.setActive(false);
        withdrawItem.setCreatedAt(LocalDateTime.now());

        RewardRequest request = new RewardRequest();
        request.setFromSponsor(true);
        request.setExchangedPart(rubUnits); // GRAM появляется только обменом EXC
        request.setBudgetSpentUnits(rubUnits);
        request.setGramSpentUnits(gramUnits);
        request.setUser(lockedUser);
        request.setRewardItem(rewardItemRepository.save(withdrawItem));
        request.setStatus(RewardRequestStatus.PENDING);
        request.setCreatedAt(LocalDateTime.now());
        request.setPayoutDetails("TON:" + tonWallet + ":rubles=" + rubles);
        request.setDisplayId(rewardRequestRepository.findMaxWithdrawalDisplayId() + 1);
        request.setFixedRubValue(rubles);
        request.setPaidPriceCoins(rubUnits);
        RewardRequest saved = rewardRequestRepository.save(request);
        eventPublisher.publishEvent(new ru.gamebot.platform.event.RewardRequestStatusEvent(this, saved.getId()));
        return saved;
    }

    /** Возврат по отменённой или отклонённой заявке на звёзды с баланса звёзд: звёзды и лимит. */
    private RewardRequest refundStarsRequest(RewardRequest req, AppUser owner) {
        appUserRepository.addStars(owner.getId(), req.getStarsSpent());
        withdrawBudgetService.refund(owner, req.getBudgetSpentUnits());
        return rewardRequestRepository.save(req);
    }

    /** Возврат по отменённой или отклонённой GRAM-заявке: GRAM и лимит. */
    private RewardRequest refundGramRequest(RewardRequest req, AppUser owner) {
        appUserRepository.addGram(owner.getId(), req.getGramSpentUnits());
        withdrawBudgetService.refund(owner, req.getBudgetSpentUnits());
        return rewardRequestRepository.save(req);
    }

    /** fromSponsor: оплата со спонсорского баланса (18.11.2026), см. createTonWithdrawalRequest. */
    @Transactional
    public RewardRequest createWithdrawalRequestWithDetails(AppUser user, long excAmount, long rubles, long fixedRubUsed, String payoutDetails, boolean fromSponsor) {
        AppUser lockedUser = appUserRepository.findByIdForUpdate(user.getId())
                .orElseThrow(() -> new IllegalArgumentException("Пользователь не найден."));

        if (fromSponsor) {
            String sponsorBlock = rubPayoutBlock(lockedUser);
            if (sponsorBlock != null) throw new IllegalArgumentException(sponsorBlock);
        } else {
            checkWithdrawalAllowed(lockedUser);
        }
        if (excAmount < MIN_WITHDRAWAL_EXC) {
            throw new IllegalArgumentException("Минимальная сумма вывода — 5 000 EXC.");
        }
        if (!fromSponsor && hasWithdrawalTodayOrPending(lockedUser)) {
            throw new IllegalArgumentException("Лимит: 1 заявка на вывод в сутки. Следующую можно создать через 24 часа после предыдущей.");
        }
        String[] rubParts = splitRubDetails(payoutDetails);
        checkDestinationNotBlocked(lockedUser, destinationKey(payoutDetails), rubParts != null ? rubParts[1] : payoutDetails);
        checkDestinationNotShared(lockedUser, payoutDetails);

        if (fromSponsor) {
            if (excAmount % UNITS_PER_RUB != 0) {
                throw new IllegalArgumentException(WHOLE_RUBLES_ONLY);
            }
            if (excAmount > lockedUser.getSponsorCoins()) {
                throw new IllegalArgumentException("Недостаточно баланса.");
            }
        } else {
            long remaining = sinkShopService.getRemainingWithdrawalLimit(lockedUser);
            if (excAmount > remaining) {
                throw new IllegalArgumentException("Превышен месячный лимит вывода. Доступно ещё: " + remaining + " EXC.");
            }
            if (excAmount > lockedUser.getCoins()) {
                throw new IllegalArgumentException("Недостаточно EXC. Ваш баланс: " + lockedUser.getCoins() + " EXC.");
            }
        }

        // «Курс дня»: см. createTonWithdrawalRequest
        BonusCourseService.Applied bonus = fromSponsor ? null : bonusCourseService.applyToWithdrawal(lockedUser, rubles);
        long bonusRub = bonus == null ? 0 : bonus.bonusRub();
        rubles += bonusRub;

        RewardItem withdrawItem = new RewardItem();
        withdrawItem.setTitle("Вывод " + (fromSponsor ? "рублей" : excAmount + " EXC") + " → " + rubles + " ₽");
        withdrawItem.setDescription("Заявка на вывод средств");
        withdrawItem.setCategory("Вывод");
        withdrawItem.setPriceCoins(excAmount);
        withdrawItem.setActive(false);
        withdrawItem.setCreatedAt(LocalDateTime.now());
        RewardItem saved = rewardItemRepository.save(withdrawItem);

        long exchangedPart = fromSponsor ? excTx.exchangedShareOf(lockedUser, excAmount) : 0;
        long budgetSpent = 0;
        if (fromSponsor) {
            // Схема «фарм + карта партнёра» (20.12.2026): вывод рублей только в пределах бюджета, который открывает карта банка-партнёра
            if (withdrawBudgetService.lockOn()) {
                withdrawBudgetService.spend(lockedUser, excAmount);
                budgetSpent = excAmount;
            }
            excTx.creditSponsor(lockedUser, -excAmount, ExcTransactionService.WITHDRAWAL, "Вывод рублей → " + rubles + " ₽");
        } else {
            sinkShopService.recordWithdrawal(lockedUser, excAmount);
            if (fixedRubUsed > 0) {
                lockedUser.setFixedRubBalance(Math.max(0, lockedUser.getFixedRubBalance() - fixedRubUsed));
            }
            excTx.creditExc(lockedUser, -excAmount, ExcTransactionService.WITHDRAWAL, "Вывод → " + rubles + " ₽");
        }

        RewardRequest request = new RewardRequest();
        request.setBudgetSpentUnits(budgetSpent);
        request.setFromSponsor(fromSponsor);
        request.setExchangedPart(exchangedPart);
        request.setUser(lockedUser);
        request.setRewardItem(saved);
        request.setStatus(RewardRequestStatus.PENDING);
        request.setPayoutDetails(payoutDetails);
        request.setCreatedAt(LocalDateTime.now());
        request.setDisplayId(rewardRequestRepository.findMaxWithdrawalDisplayId() + 1);
        request.setFixedRubValue(rubles);
        request.setPaidPriceCoins(excAmount);
        applyBonusFields(request, bonus);
        RewardRequest savedWithdrawal = rewardRequestRepository.save(request);
        eventPublisher.publishEvent(new ru.gamebot.platform.event.RewardRequestStatusEvent(this, savedWithdrawal.getId()));
        return savedWithdrawal;
    }

    private static void applyBonusFields(RewardRequest request, BonusCourseService.Applied bonus) {
        if (bonus == null) return;
        request.setBonusId(bonus.bonusId());
        request.setBonusPercent(bonus.percent());
        request.setBonusAmountRub(bonus.bonusRub());
    }

    public boolean isFrameOwned(AppUser user, String frameKey) {
        if (frameKey == null || user.getOwnedFramesCsv() == null) return false;
        return Arrays.asList(user.getOwnedFramesCsv().split(",")).contains(frameKey);
    }

    public void addOwnedFrame(AppUser user, String frameKey) {
        if (frameKey == null) return;
        String csv = user.getOwnedFramesCsv();
        if (csv == null || csv.isBlank()) {
            user.setOwnedFramesCsv(frameKey);
        } else if (!Arrays.asList(csv.split(",")).contains(frameKey)) {
            user.setOwnedFramesCsv(csv + "," + frameKey);
        }
    }

}
