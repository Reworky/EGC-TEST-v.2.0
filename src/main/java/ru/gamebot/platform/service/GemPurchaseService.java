package ru.gamebot.platform.service;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.gamebot.platform.domain.enums.GemPurchaseStatus;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.model.GemPurchaseRequest;
import ru.gamebot.platform.domain.repository.GemPurchaseRequestRepository;

/** Донат по играм — покупка внутриигровой валюты (и не только — см. label в GemPackage) за реальные
 *  деньги, вручную (см. заметки сессии 2026-09-18): игрок платит переводом вне бота, админ вручную
 *  закупает на топап-сервисе и отмечает заявку выполненной. Поставщик — Купикод (kupikod, смена с
 *  donatov.net 2026-09-20: donatov.net перешёл на закупку ТОЛЬКО с входом в аккаунт игрока —
 *  неприемлемо на старте проекта, доверия ещё нет; Купикод доставляет без входа, только по тегу/ID,
 *  как и было у нас реализовано изначально). Цены и XP-бонус — снимок реальных цен Купикод на дату
 *  указанную в комментарии у каждого каталога + 18% наценка; бонус XP откалиброван так, чтобы дойти
 *  до 75 000 XP (потолок лимита вывода — дальше ранги чисто косметические, см.
 *  SinkShopService.getMonthlyLimit) стоило ~110 000₽ независимо от того, каким пакетом набирать —
 *  иначе дешёвые пакеты выглядели бы бесполезными, а самый крупный никто не покупает.
 *  Мультиигровой каталог (2026-09-20, было — только Brawl Stars) — ключи игр совпадают с
 *  purchaseGroup соответствующей RewardItem-группы в «Магазине наград» (см. RewardSeeder). */
@Service
@RequiredArgsConstructor
public class GemPurchaseService {

    /** Наценка клуба над закупочной ценой Купикод — та же 1.18, что использовалась при заведении
     *  каждого priceRub в каталогах ниже (см. project_economic_model). Вынесена в константу, чтобы
     *  GemPackage.costRub() мог восстановить закупочную цену БЕЗ хранения второго числа на пакет —
     *  см. costRub(). */
    public static final double MARKUP_MULTIPLIER = 1.18;

    /** label — необязательное явное название товара для НЕ-валютных позиций (например, "Brawl Pass",
     *  сезонный пропуск) — если задано, используется во всех текстах вместо "N гемов" (см. displayLabel(),
     *  добавлено 2026-09-20 при расширении доната за пределы просто гемов). У валютных пакетов gems>0,
     *  label=null. У не-валютных — gems=0, label задан. */
    public record GemPackage(String key, int gems, long priceRub, long xpBonus, String label) {
        public GemPackage(String key, int gems, long priceRub, long xpBonus) {
            this(key, gems, priceRub, xpBonus, null);
        }

        public String displayLabel() {
            return label != null ? label : gems + " гемов";
        }

        /** Закупочная цена (розница Купикод, БЕЗ наценки клуба) — используется для EGC Pass (донат
         *  по закупке, привилегия подписки, 2026-09-20). Производная от priceRub, а не отдельное
         *  хранимое поле: priceRub изначально считался как round(закупка × 1.18), поэтому обратное
         *  деление восстанавливает исходную закупочную цену с точностью до ±1₽ — не нужно хранить и
         *  синхронизировать второе число на каждый из 57 пакетов вручную. */
        public long costRub() {
            return Math.round(priceRub / MARKUP_MULTIPLIER);
        }
    }

    public static final String BRAWL_STARS = "Brawl Stars";
    public static final String CLASH_ROYALE = "Clash Royale";
    public static final String CLASH_OF_CLANS = "Clash of Clans";
    public static final String PUBG_PC = "PUBG PC";
    public static final String PUBG_MOBILE = "PUBG Mobile";
    public static final String STEAM_TOPUP = "Steam";

    // Цены — розница Купикод на 2026-09-20 + 18% наценка (та же формула, что раньше с donatov.net,
    // см. класс-javadoc). XP-бонус — по калибровке ~0.68 XP/₽ (см. javadoc).
    // 2026-10-12: Brawl Pass 889 ₽ и Brawl Pass +Plus 1269 ₽ (закупка) -> 1 049 / 1 497 ₽ (×1.18), XP 713 / 1 018 (×0.68).
    // 2026-10-12: пакеты 30/80/170/360 пересчитаны по новой рознице Купикод (скидочные цены 202/483/969/1959 ₽, обычные 260/589/1189/2336 ₽):
    // цена = round(закупка × 1.18), XP = round(цена × 0.68). Остальные пакеты - снимок 2026-09-20, ждут свежих цен поставщика.
    private static final List<GemPackage> BRAWL_ALL_PACKAGES = List.of(
            new GemPackage("30", 30, 238, 162),
            new GemPackage("60", 60, 565, 384),
            new GemPackage("80", 80, 570, 388),
            new GemPackage("110", 110, 951, 647),
            new GemPackage("170", 170, 1_143, 777),
            new GemPackage("200", 200, 1_617, 1_100),
            new GemPackage("250", 250, 2_004, 1_363),
            new GemPackage("360", 360, 2_312, 1_572),
            new GemPackage("440", 440, 3_313, 2_253),
            new GemPackage("530", 530, 4_062, 2_762),
            new GemPackage("950", 950, 7_152, 4_863),
            new GemPackage("1310", 1_310, 9_025, 6_137),
            new GemPackage("2000", 2_000, 12_254, 8_333),
            new GemPackage("4000", 4_000, 25_620, 17_422),
            new GemPackage("6000", 6_000, 38_413, 26_121),
            // Сезонные пропуски (не валюта, gems=0), та же формула. Цена у Купикод плавает (скидки на
            // некоторые номиналы) — снимок на 2026-09-20, сверять периодически.
            new GemPackage("brawlpass", 0, 1_049, 713, "Brawl Pass"),
            new GemPackage("brawlpassplus", 0, 1_497, 1_018, "Brawl Pass +Plus")
    );

    /** Пакеты гемов Brawl Stars, СКРЫТЫЕ от игроков (решение владельца 2026-10-12): оставлены только 30/80/170/360 с актуальными ценами Купикод,
     *  остальные - с устаревшими ценами и слишком крупными суммами. Строки в BRAWL_ALL_PACKAGES не удаляем: вернуть позицию = убрать ключ отсюда
     *  (заодно сначала обновив цену по свежей рознице). Сезонные пропуски (brawlpass*) не скрываются. */
    private static final java.util.Set<String> BRAWL_HIDDEN_KEYS = java.util.Set.of(
            "60", "110", "200", "250", "440", "530", "950", "1310", "2000", "4000", "6000");

    /** Каталог Brawl Stars, видимый игрокам (бот и мини-апп). */
    public static final List<GemPackage> BRAWL_PACKAGES = BRAWL_ALL_PACKAGES.stream()
            .filter(p -> !BRAWL_HIDDEN_KEYS.contains(p.key()))
            .toList();

    // Цены — розница Купикод на 2026-09-20 + 18% наценка, тот же принцип, что у Brawl Stars выше
    // (добавлено в тот же день по запросу пользователя — "такая же история для Clash Royale").
    // 2026-10-12: пакеты 80/500/1200/2500 и Diamond Pass пересчитаны по новой рознице Купикод (107/519/1029/2069 и 1239 ₽): цена = round(закупка × 1.18), XP = round(цена × 0.68).
    private static final List<GemPackage> CLASH_ROYALE_ALL_PACKAGES = List.of(
            new GemPackage("80", 80, 126, 86),
            new GemPackage("160", 160, 280, 190),
            new GemPackage("500", 500, 612, 416),
            new GemPackage("580", 580, 758, 515),
            new GemPackage("1200", 1_200, 1_214, 826),
            new GemPackage("1280", 1_280, 1_363, 927),
            new GemPackage("1700", 1_700, 1_869, 1_271),
            new GemPackage("2500", 2_500, 2_441, 1_660),
            new GemPackage("2580", 2_580, 2_604, 1_771),
            new GemPackage("3000", 3_000, 3_118, 2_120),
            new GemPackage("6500", 6_500, 6_293, 4_279),
            new GemPackage("7700", 7_700, 7_422, 5_047),
            new GemPackage("9000", 9_000, 8_553, 5_816),
            new GemPackage("14000", 14_000, 12_569, 8_547),
            new GemPackage("20500", 20_500, 18_482, 12_568),
            new GemPackage("28000", 28_000, 24_454, 16_629),
            new GemPackage("42000", 42_000, 36_470, 24_800),
            new GemPackage("70000", 70_000, 60_455, 41_109),
            new GemPackage("140000", 140_000, 119_943, 81_561),
            // Сезонные пропуски Clash Royale (у Kupikod называются "Mini Pass"/"Diamond Pass").
            new GemPackage("crminipass", 0, 506, 344, "Mini Pass"),
            new GemPackage("crdiamondpass", 0, 1_462, 994, "Diamond Pass")
    );

    /** Пакеты гемов Clash Royale, СКРЫТЫЕ от игроков (решение владельца 2026-10-12, как у Brawl Stars): оставлены только 80/500/1200/2500
     *  с актуальными ценами Купикод (скриншот 2026-10-12: 107/519/1029/2069 ₽ закупки -> ×1.18). Пропуска (Mini/Diamond Pass) не скрываются.
     *  Вернуть позицию = убрать ключ отсюда (и обновить цену по свежей рознице). */
    private static final java.util.Set<String> CLASH_ROYALE_HIDDEN_KEYS = java.util.Set.of(
            "160", "580", "1280", "1700", "2580", "3000", "6500", "7700", "9000", "14000", "20500", "28000", "42000", "70000", "140000");

    /** Каталог Clash Royale, видимый игрокам (бот и мини-апп). */
    public static final List<GemPackage> CLASH_ROYALE_PACKAGES = CLASH_ROYALE_ALL_PACKAGES.stream()
            .filter(p -> !CLASH_ROYALE_HIDDEN_KEYS.contains(p.key()))
            .toList();

    // Цены — розница Купикод на 2026-09-20 + 18% наценка, тот же принцип (добавлено в тот же вечер
    // по запросу пользователя — "тоже самое для Clash of Clans").
    // 2026-10-12: пакеты 80/500/1200/2500 и Gold Pass пересчитаны по новой рознице Купикод (107/519/1029/2069 и 729 ₽): цена = round(закупка × 1.18), XP = round(цена × 0.68).
    private static final List<GemPackage> CLASH_OF_CLANS_ALL_PACKAGES = List.of(
            new GemPackage("80", 80, 126, 86),
            new GemPackage("160", 160, 287, 195),
            new GemPackage("500", 500, 612, 416),
            new GemPackage("580", 580, 761, 517),
            new GemPackage("1200", 1_200, 1_214, 826),
            new GemPackage("1280", 1_280, 1_369, 931),
            new GemPackage("1700", 1_700, 1_876, 1_276),
            new GemPackage("2500", 2_500, 2_441, 1_660),
            new GemPackage("2580", 2_580, 2_618, 1_780),
            new GemPackage("3000", 3_000, 3_132, 2_130),
            new GemPackage("6500", 6_500, 6_554, 4_457),
            new GemPackage("7700", 7_700, 7_452, 5_067),
            new GemPackage("9000", 9_000, 8_579, 5_834),
            new GemPackage("14000", 14_000, 12_897, 8_770),
            new GemPackage("20500", 20_500, 18_494, 12_576),
            new GemPackage("28000", 28_000, 24_168, 16_434),
            new GemPackage("42000", 42_000, 36_490, 24_813),
            new GemPackage("70000", 70_000, 60_495, 41_137),
            new GemPackage("140000", 140_000, 121_213, 82_425),
            // Единственный пропуск Clash of Clans у Kupikod называется "Gold Pass".
            new GemPackage("cocgoldpass", 0, 860, 585, "Gold Pass")
    );

    /** PUBG PC (G-Coins, 2026-10-12): закупка Купикод 100 / «500 + 10» / «1000 + 50» / «2500 + 200» = 75 / 437 / 849 / 2169 ₽, цена = round(закупка × 1.18),
     *  XP = round(цена × 0.68). key совпадает с числом в названии EXC-товара «PUBG PC - G-Coin N» (так RewardSeeder сверяет цены), gems - сколько монет
     *  получит игрок (с бонусом поставщика), label - подпись пакета (у валютных пакетов label не делает их «пропусками»: пропуск = gems <= 0). */
    public static final List<GemPackage> PUBG_PC_PACKAGES = List.of(
            new GemPackage("100", 100, 89, 61, "100 G-Coins"),
            new GemPackage("500", 510, 516, 351, "500 + 10 G-Coins"),
            new GemPackage("1000", 1_050, 1_002, 681, "1000 + 50 G-Coins"),
            new GemPackage("2500", 2_700, 2_559, 1_740, "2500 + 200 G-Coins")
    );

    /** PUBG Mobile (UC, 2026-10-12): закупка Купикод (скидочная) 60 / «300 + 25» / «600 + 60» / «1500 + 300» UC = 86 / 418 / 899 / 2249 ₽
     *  (обычная 99 / 525 / 1099 / 2699), цена = round(закупка × 1.18), XP = round(цена × 0.68). key совпадает с числом в названии EXC-товара
     *  «PUBG Mobile - UC N», gems - сколько UC получит игрок (с бонусом поставщика), label - подпись пакета. */
    public static final List<GemPackage> PUBG_MOBILE_PACKAGES = List.of(
            new GemPackage("60", 60, 101, 69, "60 UC"),
            new GemPackage("300", 325, 493, 335, "300 + 25 UC"),
            new GemPackage("600", 660, 1_061, 721, "600 + 60 UC"),
            new GemPackage("1500", 1_800, 2_654, 1_805, "1500 + 300 UC")
    );

    /** Пакеты гемов Clash of Clans, СКРЫТЫЕ от игроков (решение владельца 2026-10-12, как у Brawl Stars и Clash Royale): оставлены только
     *  80/500/1200/2500 с актуальными ценами Купикод. Gold Pass не скрывается. Вернуть позицию = убрать ключ отсюда (и обновить цену). */
    private static final java.util.Set<String> CLASH_OF_CLANS_HIDDEN_KEYS = java.util.Set.of(
            "160", "580", "1280", "1700", "2580", "3000", "6500", "7700", "9000", "14000", "20500", "28000", "42000", "70000", "140000");

    /** Каталог Clash of Clans, видимый игрокам (бот и мини-апп). */
    public static final List<GemPackage> CLASH_OF_CLANS_PACKAGES = CLASH_OF_CLANS_ALL_PACKAGES.stream()
            .filter(p -> !CLASH_OF_CLANS_HIDDEN_KEYS.contains(p.key()))
            .toList();

    /** Пополнение баланса Steam (22.10.2026, для России и стран СНГ: Узбекистан, Россия, Армения, Беларусь, Казахстан, Киргизия, Молдова, Таджикистан, Туркменистан).
     *  Реселлер берёт комиссию 8% поверх суммы пополнения (владелец: пополнение на 100 ₽ обходится в 108 ₽), поэтому закупка = сумма × 1.08, цена = round(закупка × 1.18),
     *  XP = round(цена × 0.68) - те же формулы, что у игровой валюты. Ключ пакета = сумма пополнения в рублях (gems = та же сумма, label - название);
     *  реселлер принимает любую сумму от 100 до 12 000 ₽, в каталоге только ходовые номиналы. costRub() = закупка (EGC Pass). Нужен только логин Steam. */
    public static final List<GemPackage> STEAM_TOPUP_PACKAGES = List.of(
            new GemPackage("100", 100, 127, 86, "Steam 100 ₽"),
            new GemPackage("200", 200, 255, 173, "Steam 200 ₽"),
            new GemPackage("500", 500, 637, 433, "Steam 500 ₽"),
            new GemPackage("1000", 1_000, 1_274, 866, "Steam 1000 ₽")
    );

    /** gameKey (purchaseGroup, например "brawl_stars"/"clash_royale") -> (отображаемое имя игры,
     *  каталог пакетов). Единая точка для добавления новой игры в донат — остальной код (GamePlatformBot)
     *  работает через packagesFor/gameName/findPackage, не зная конкретных игр напрямую. */
    private static final Map<String, String> GAME_NAMES = new LinkedHashMap<>();
    private static final Map<String, List<GemPackage>> CATALOG = new LinkedHashMap<>();
    static {
        GAME_NAMES.put("brawl_stars", BRAWL_STARS);
        CATALOG.put("brawl_stars", BRAWL_PACKAGES);
        GAME_NAMES.put("clash_royale", CLASH_ROYALE);
        CATALOG.put("clash_royale", CLASH_ROYALE_PACKAGES);
        GAME_NAMES.put("clash_of_clans", CLASH_OF_CLANS);
        CATALOG.put("clash_of_clans", CLASH_OF_CLANS_PACKAGES);
        GAME_NAMES.put("pubg_pc", PUBG_PC);
        CATALOG.put("pubg_pc", PUBG_PC_PACKAGES);
        GAME_NAMES.put("pubg_mobile", PUBG_MOBILE);
        CATALOG.put("pubg_mobile", PUBG_MOBILE_PACKAGES);
        GAME_NAMES.put("steam_topup", STEAM_TOPUP);
        CATALOG.put("steam_topup", STEAM_TOPUP_PACKAGES);
    }

    /** Отображаемое имя игры для gameName заявки/текстов — если ключ не найден (донат для этой игры
     *  не настроен), возвращает сам ключ как запасной вариант. */
    public static String gameName(String gameKey) {
        return GAME_NAMES.getOrDefault(gameKey, gameKey);
    }

    /** Каталог доната для игры — пустой список, если для этой игры донат не настроен (используется
     *  вызывающим кодом, чтобы решить, показывать ли вообще донат-опцию для этой игры/группы). */
    public static List<GemPackage> packagesFor(String gameKey) {
        return CATALOG.getOrDefault(gameKey, List.of());
    }

    /** Все игры, для которых настроен донат — используется RewardSeeder.checkGemPricingMargin(),
     *  чтобы сверять EXC-цены со всеми донат-каталогами, не хардкодя список игр в другом классе. */
    public static java.util.Set<String> donationGameKeys() {
        return CATALOG.keySet();
    }

    private final GemPurchaseRequestRepository repository;
    private final UserService userService;
    private final ExcTransactionService excTx;
    private final SinkShopService sinkShopService;
    private final HealthRatioService healthRatioService;

    /** Выполненные заявки на донат для ленты выплат (последние limit штук, новые первыми). */
    public List<GemPurchaseRequest> recentCompleted(int limit) {
        return repository.findRecentByStatus(GemPurchaseStatus.APPROVED, org.springframework.data.domain.PageRequest.of(0, Math.max(1, limit)));
    }

    /** Выполненные заявки на донат, закрытые не раньше since (итоги ленты). */
    public List<GemPurchaseRequest> completedSince(java.time.LocalDateTime since) {
        return repository.findByStatusSince(GemPurchaseStatus.APPROVED, since);
    }

    /** Закупочная стоимость выполненного доната в рублях для ленты выплат (что клуб заплатил поставщику); нет пакета в каталоге - цена заявки. */
    public long purchaseCostRub(GemPurchaseRequest req) {
        for (Map.Entry<String, String> game : GAME_NAMES.entrySet()) {
            if (game.getValue().equals(req.getGameName())) {
                Optional<GemPackage> pkg = findPackage(game.getKey(), req.getPackageKey());
                if (pkg.isPresent()) return Math.min(req.getPriceRub(), pkg.get().costRub());
            }
        }
        return req.getPriceRub();
    }

    /** Подпись выполненного доната для ленты: «Brawl Stars 30 гемов». */
    public String feedLabel(GemPurchaseRequest req) {
        return req.getGameName() + " " + req.displayLabel();
    }

    public Optional<GemPackage> findPackage(String gameKey, String packageKey) {
        return packagesFor(gameKey).stream().filter(p -> p.key().equals(packageKey)).findFirst();
    }

    /** GRAM (TON) — заявка создаётся сразу при выборе способа оплаты, БЕЗ кода платежа и скриншота:
     *  адрес кошелька клуба не публикуется в боте всем подряд (решение 2026-09-20) — модератор лично
     *  связывается с игроком, уточняет детали и сам проверяет оплату. См. GamePlatformBot.requestGemPurchaseTon.
     *  priceRub передаётся явно (а не берётся из pkg.priceRub() внутри) — вызывающий код (GamePlatformBot)
     *  решает, обычная это цена или закупочная для EGC Pass (см. gemPurchasePriceFor, 2026-09-20). */
    @Transactional
    public GemPurchaseRequest createManualRequest(AppUser user, String gameKey, GemPackage pkg, long priceRub, String gameTag, String paymentMethod) {
        GemPurchaseRequest req = new GemPurchaseRequest();
        req.setDisplayId(repository.findMaxDisplayId() + 1);
        req.setUser(user);
        req.setGameName(gameName(gameKey));
        req.setPackageKey(pkg.key());
        req.setGems(pkg.gems());
        req.setPriceRub(priceRub);
        req.setXpBonus(pkg.xpBonus());
        req.setItemLabel(pkg.label());
        req.setGameTag(gameTag);
        req.setPaymentMethod(paymentMethod);
        req.setStatus(GemPurchaseStatus.PENDING);
        req.setCreatedAt(LocalDateTime.now());
        req.setUpdatedAt(LocalDateTime.now());
        return repository.save(req);
    }

    /** Донат гемов, оплаченный Telegram Stars (2026-09-20) — заявка создаётся СРАЗУ после реального
     *  списания (см. GamePlatformBot.grantStarsPurchase) — сама оплата уже подтверждена Telegram, в
     *  отличие от createManualRequest (GRAM/TON), где оплаты ещё не было и её лично проверяет модератор.
     *  Гемы всё равно закупаются администратором вручную на топап-сервисе (см. approve), автоматизирована
     *  только оплата. priceRub — см. комментарий у createManualRequest выше (₽-эквивалент того, что
     *  реально было выставлено к оплате в Stars, для админ-текстов/учёта, не влияет на сам платёж). */
    @Transactional
    public GemPurchaseRequest createStarsRequest(AppUser user, String gameKey, GemPackage pkg, long priceRub, String gameTag, int starsAmount, String telegramPaymentChargeId) {
        GemPurchaseRequest req = new GemPurchaseRequest();
        req.setDisplayId(repository.findMaxDisplayId() + 1);
        req.setUser(user);
        req.setGameName(gameName(gameKey));
        req.setPackageKey(pkg.key());
        req.setGems(pkg.gems());
        req.setPriceRub(priceRub);
        req.setXpBonus(pkg.xpBonus());
        req.setItemLabel(pkg.label());
        req.setGameTag(gameTag);
        req.setPaymentMethod("STARS");
        req.setStarsAmount(starsAmount);
        req.setTelegramPaymentChargeId(telegramPaymentChargeId);
        req.setStatus(GemPurchaseStatus.PENDING);
        req.setCreatedAt(LocalDateTime.now());
        req.setUpdatedAt(LocalDateTime.now());
        return repository.save(req);
    }

    public Optional<GemPurchaseRequest> findById(Long id) {
        return repository.findWithUserById(id);
    }

    public List<GemPurchaseRequest> findPending() {
        return repository.findAllByStatusOrderByCreatedAtAsc(GemPurchaseStatus.PENDING);
    }

    public List<GemPurchaseRequest> findByUser(AppUser user) {
        return repository.findAllByUserOrderByCreatedAtDesc(user);
    }

    /** Одобрение — считается моментом РЕАЛЬНОЙ ручной закупки на топап-сервисе (администратор уже
     *  зачислил гемы на тег игрока), поэтому именно тут начисляется XP-бонус, не при создании заявки. */
    @Transactional
    public GemPurchaseRequest approve(Long requestId) {
        GemPurchaseRequest req = repository.findWithUserById(requestId)
                .orElseThrow(() -> new IllegalArgumentException("Заявка не найдена."));
        if (req.getStatus() != GemPurchaseStatus.PENDING) {
            return req;
        }
        req.setStatus(GemPurchaseStatus.APPROVED);
        req.setUpdatedAt(LocalDateTime.now());
        repository.save(req);
        // excType=null: coins всегда 0 здесь (чистый XP-бонус), логировать нечего.
        userService.addReward(req.getUser(), req.getXpBonus(), 0, null, null);
        return req;
    }

    @Transactional
    public GemPurchaseRequest reject(Long requestId, String reason) {
        GemPurchaseRequest req = repository.findWithUserById(requestId)
                .orElseThrow(() -> new IllegalArgumentException("Заявка не найдена."));
        boolean alreadyRejected = req.getStatus() == GemPurchaseStatus.REJECTED;
        req.setStatus(GemPurchaseStatus.REJECTED);
        req.setRejectReason(reason);
        req.setUpdatedAt(LocalDateTime.now());
        // Гибридная оплата «EXC + звёзды»: EXC-часть возвращается игроку при отклонении (один раз)
        if (!alreadyRejected && req.getExcPaid() > 0) {
            excTx.creditExc(req.getUser(), req.getExcPaid(), ExcTransactionService.SHOP_REFUND, "Возврат EXC (отклонение доната Д-" + req.getDisplayId() + ")");
            sinkShopService.reverseShopSpend(req.getUser(), req.getExcPaid());
        }
        if (!alreadyRejected && req.getSponsorPaid() > 0) {
            excTx.creditSponsor(req.getUser(), req.getSponsorPaid(), ExcTransactionService.SHOP_REFUND, "Возврат рублей (отклонение доната Д-" + req.getDisplayId() + ")");
        }
        return repository.save(req);
    }

    /** Курс звезды в рублях для учёта доплаты (как GEM_PURCHASE_STARS_RUB_RATE в боте). */
    private static final double STARS_RUB_RATE = 1.4;

    /** Списывает из фонда выплат реальные деньги за выданную гибридную покупку («EXC + звёзды»): закупка пакета минус доплата звёздами. Одно списание на заявку; возвращает сумму в рублях (0 - нечего списывать или уже списано). Вызывать после approve(). */
    @Transactional
    public long chargeFundForHybrid(Long requestId) {
        GemPurchaseRequest req = repository.findWithUserById(requestId)
                .orElseThrow(() -> new IllegalArgumentException("Заявка не найдена."));
        if (req.getExcPaid() <= 0 || req.getPoolDeductedRub() > 0 || req.getStatus() != GemPurchaseStatus.APPROVED) {
            return 0;
        }
        long cost = req.getPriceRub();
        for (Map.Entry<String, String> game : GAME_NAMES.entrySet()) {
            if (game.getValue().equals(req.getGameName())) {
                cost = findPackage(game.getKey(), req.getPackageKey()).map(GemPackage::costRub).orElse(req.getPriceRub());
                break;
            }
        }
        long real = Math.max(req.getRubPaid(), req.getStarsAmount() == null ? 0 : Math.round(req.getStarsAmount() * STARS_RUB_RATE));
        long net = Math.max(0, cost - real);
        if (net <= 0) return 0;
        healthRatioService.deductFromPayoutPool(net);
        req.setPoolDeductedRub(net);
        req.setUpdatedAt(LocalDateTime.now());
        repository.save(req);
        return net;
    }

    /** Заявка на донат при гибридной оплате «токены + рубли»: рублёвую часть подтвердил менеджер, EXC уже списаны. paymentMethod RUB (ручной перевод). */
    @Transactional
    public GemPurchaseRequest createHybridRubRequest(AppUser user, String gameKey, GemPackage pkg, long priceRub, String gameTag, long rubPaid, long excPaid) {
        GemPurchaseRequest req = new GemPurchaseRequest();
        req.setDisplayId(repository.findMaxDisplayId() + 1);
        req.setUser(user);
        req.setGameName(gameName(gameKey));
        req.setPackageKey(pkg.key());
        req.setGems(pkg.gems());
        req.setPriceRub(priceRub);
        req.setXpBonus(pkg.xpBonus());
        req.setItemLabel(pkg.label());
        req.setGameTag(gameTag);
        req.setPaymentMethod("RUB");
        req.setRubPaid(rubPaid);
        req.setExcPaid(excPaid);
        req.setStatus(GemPurchaseStatus.PENDING);
        req.setCreatedAt(LocalDateTime.now());
        req.setUpdatedAt(LocalDateTime.now());
        return repository.save(req);
    }

    /** Фиксирует рублёвую часть (с баланса) скидки за рубли в заявке на донат. */
    @Transactional
    public GemPurchaseRequest markSponsorPaid(GemPurchaseRequest req, long sponsorPaid) {
        req.setSponsorPaid(sponsorPaid);
        req.setUpdatedAt(LocalDateTime.now());
        return repository.save(req);
    }

    /** Фиксирует EXC-часть гибридной оплаты в заявке на донат. */
    @Transactional
    public GemPurchaseRequest markExcPaid(GemPurchaseRequest req, long excPaid) {
        req.setExcPaid(excPaid);
        req.setUpdatedAt(LocalDateTime.now());
        return repository.save(req);
    }
}
