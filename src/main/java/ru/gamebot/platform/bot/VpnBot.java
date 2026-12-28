package ru.gamebot.platform.bot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.telegram.telegrambots.bots.DefaultBotOptions;
import org.telegram.telegrambots.bots.TelegramLongPollingBot;
import org.telegram.telegrambots.meta.TelegramBotsApi;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.AnswerPreCheckoutQuery;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.send.SendPhoto;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.InputFile;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.payments.PreCheckoutQuery;
import org.telegram.telegrambots.meta.api.objects.payments.SuccessfulPayment;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.updatesreceivers.DefaultBotSession;
import ru.gamebot.platform.config.AppProperties;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.model.Vpn2Account;
import ru.gamebot.platform.domain.model.Vpn2CryptoInvoice;
import ru.gamebot.platform.domain.model.Vpn2Feedback;
import ru.gamebot.platform.domain.model.Vpn2ManualPayment;
import ru.gamebot.platform.domain.model.Vpn2Payment;
import ru.gamebot.platform.domain.repository.Vpn2AccountRepository;
import ru.gamebot.platform.domain.repository.Vpn2CryptoInvoiceRepository;
import ru.gamebot.platform.domain.repository.Vpn2FeedbackRepository;
import ru.gamebot.platform.domain.repository.Vpn2ManualPaymentRepository;
import ru.gamebot.platform.event.AnalyticsAlertEvent;
import ru.gamebot.platform.event.Vpn2TechAlertEvent;
import ru.gamebot.platform.service.AdminService;
import ru.gamebot.platform.service.AnalyticsService;
import ru.gamebot.platform.service.CryptoPayClient;
import ru.gamebot.platform.service.ExcTransactionService;
import ru.gamebot.platform.service.TrafficSourceService;
import ru.gamebot.platform.service.UserService;
import ru.gamebot.platform.service.Vpn2HealthService;
import ru.gamebot.platform.service.Vpn2Service;
import ru.gamebot.platform.service.Vpn2Service.Tariff;
import ru.gamebot.platform.service.VpnPanelClient;
import ru.gamebot.platform.service.VpnService.VpnException;

/** Отдельный бот EGC VPN под общим брендом: тарифы, ключ, установка, рефералка, оплата Telegram Stars. Живёт в том же приложении, но со своим токеном
 *  (VPN2_BOT_TOKEN) и своей панелью (VPN2_*): основной бот и пилот VPN не затронуты. Без токена/имени не регистрируется.
 *  Пока VPN2_OPEN не true, отвечает только админам и VPN2_TEST_IDS, остальным «скоро открытие». */
@Slf4j
@Component
@RequiredArgsConstructor
public class VpnBot extends TelegramLongPollingBot {

    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm");
    private static final DateTimeFormatter DATE_SHORT = DateTimeFormatter.ofPattern("dd.MM HH:mm");
    private static final String TRAFFIC_SOURCE_CODE = "egc_vpn";
    private static final int REMIND_SOON_DAYS = 2;
    private static final int REMIND_EXPIRED_WINDOW_DAYS = 3;
    private static final String APP_IOS = "https://apps.apple.com/app/happ-proxy-utility/id6504287215";
    private static final String APP_ANDROID = "https://play.google.com/store/apps/details?id=com.happproxy";
    private static final String APP_DESKTOP = "https://github.com/Happ-proxy/happ-desktop/releases/latest";

    private final Vpn2Service vpn;
    private final AdminService adminService;
    private final AnalyticsService analytics;
    private final ru.gamebot.platform.service.NewbieFunnelService newbieFunnel;
    private final AppProperties appProperties;
    private final UserService userService;
    private final ExcTransactionService excTransactionService;
    private final KeyboardFactory keyboardFactory;
    private final GamePlatformBot egcBot;
    private final ru.gamebot.platform.service.SubgramService subgram;
    private final TrafficSourceService trafficSourceService;
    private final Vpn2AccountRepository accountRepository;
    private final ru.gamebot.platform.domain.repository.Vpn2UserRepository userRepository;
    private final ru.gamebot.platform.domain.repository.Vpn2PaymentRepository paymentRepository;
    private final Vpn2FeedbackRepository feedbackRepository;
    private final Vpn2ManualPaymentRepository manualPaymentRepository;
    private final Vpn2CryptoInvoiceRepository cryptoInvoiceRepository;
    private final CryptoPayClient cryptoPay;
    private final Vpn2HealthService health;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher eventPublisher;
    private final java.net.http.HttpClient http = java.net.http.HttpClient.newHttpClient();
    /** Ссылки на инвойс не зависят от человека (товар и цена те же), поэтому кэшируем: экран тарифов не ходит в Telegram за каждой ссылкой. */
    private final Map<String, String> invoiceLinks = new ConcurrentHashMap<>();
    private volatile boolean registered = false;
    /** Кто сейчас пишет текст отзыва: telegramId -> id записи отзыва (в памяти, при перезапуске теряется - человек просто нажмёт кнопку заново). */
    private final Map<Long, Long> awaitingReviewText = new ConcurrentHashMap<>();
    /** Кто сейчас платит EXC: защита от двойного нажатия «Оплатить» (двойное списание). */
    private final java.util.Set<Long> excPayInProgress = ConcurrentHashMap.newKeySet();
    private final Object cryptoLock = new Object();
    private static final String HK_MAIN = "🏠 Главное меню";
    /** Кому в этом запуске уже поставлена нижняя клавиатура. */
    private final java.util.Set<Long> homeKeyboardSent = ConcurrentHashMap.newKeySet();

    @EventListener(ApplicationReadyEvent.class)
    public void registerBot() {
        if (vpn.getBotToken().isBlank() || vpn.getBotUsername().isBlank()) {
            log.warn("EGC VPN bot not registered: VPN2_BOT_TOKEN / VPN2_BOT_USERNAME not set");
            return;
        }
        try {
            ((DefaultBotOptions) getOptions()).setAllowedUpdates(List.of("message", "callback_query", "pre_checkout_query"));
            new TelegramBotsApi(DefaultBotSession.class).registerBot(this);
            registered = true;
            log.info("EGC VPN bot registered: {}", getBotUsername());
            ensureTrafficSource();
            setupCommandMenu();
        } catch (Exception e) {
            log.error("EGC VPN bot registration failed (main bot is not affected)", e);
        }
    }

    /** Меню «/»: главное меню, вопросы по оплате и условия (Telegram требует /paysupport и /terms у ботов с платежами). */
    private void setupCommandMenu() {
        try {
            execute(org.telegram.telegrambots.meta.api.methods.commands.SetMyCommands.builder()
                    .commands(List.of(
                            org.telegram.telegrambots.meta.api.objects.commands.BotCommand.builder().command("start").description("Главное меню").build(),
                            org.telegram.telegrambots.meta.api.objects.commands.BotCommand.builder().command("paysupport").description("Вопросы по оплате и возврат").build(),
                            org.telegram.telegrambots.meta.api.objects.commands.BotCommand.builder().command("terms").description("Условия сервиса").build()))
                    .scope(org.telegram.telegrambots.meta.api.objects.commands.scope.BotCommandScopeDefault.builder().build())
                    .build());
        } catch (Exception e) {
            log.warn("VPN bot command menu not set: {}", e.getMessage());
        }
        setupAdminCommandMenu();
    }

    /** Меню «/» админов: плюс /admin и /stats. Админ, ни разу не открывавший бота, получит меню после следующего запуска. */
    private void setupAdminCommandMenu() {
        for (Long adminId : adminService.allAdminIds()) {
            try {
                execute(org.telegram.telegrambots.meta.api.methods.commands.SetMyCommands.builder()
                        .commands(List.of(
                                org.telegram.telegrambots.meta.api.objects.commands.BotCommand.builder().command("start").description("Главное меню").build(),
                                org.telegram.telegrambots.meta.api.objects.commands.BotCommand.builder().command("admin").description("Админ-панель").build(),
                                org.telegram.telegrambots.meta.api.objects.commands.BotCommand.builder().command("stats").description("Сводка: пользователи, оплаты, отзывы").build(),
                                org.telegram.telegrambots.meta.api.objects.commands.BotCommand.builder().command("paysupport").description("Вопросы по оплате и возврат").build(),
                                org.telegram.telegrambots.meta.api.objects.commands.BotCommand.builder().command("terms").description("Условия сервиса").build()))
                        .scope(org.telegram.telegrambots.meta.api.objects.commands.scope.BotCommandScopeChat.builder().chatId(adminId.toString()).build())
                        .build());
            } catch (Exception e) {
                log.info("VPN bot admin command menu not set for {}: {}", adminId, e.getMessage());
            }
        }
    }

    /** Источник трафика «egc_vpn» для ссылок из VPN-бота в игровой (?start=src_egc_vpn; до 05.11 был код vpnbot, его статистика осталась в разделе трафика): клики и новые игроки видны в разделе трафика основного бота. */
    private void ensureTrafficSource() {
        try {
            if (trafficSourceService.findByCode(TRAFFIC_SOURCE_CODE).isEmpty()) {
                trafficSourceService.create("EGC VPN бот", TRAFFIC_SOURCE_CODE);
            }
        } catch (Exception e) {
            log.warn("VPN bot: failed to ensure traffic source {}", TRAFFIC_SOURCE_CODE, e);
        }
    }

    @Override
    public String getBotUsername() {
        return vpn.getBotUsername();
    }

    @Override
    public String getBotToken() {
        return vpn.getBotToken();
    }

    @Override
    public void onUpdateReceived(Update update) {
        try {
            if (update.hasPreCheckoutQuery()) {
                handlePreCheckout(update.getPreCheckoutQuery());
            } else if (update.hasCallbackQuery()) {
                handleCallback(update.getCallbackQuery());
            } else if (update.hasMessage()) {
                handleMessage(update.getMessage());
            }
        } catch (Exception e) {
            log.error("VPN bot: update handling failed", e);
        }
    }

    // ---------------------------------------------------------------- сообщения

    private void handleMessage(Message message) {
        if (message.getFrom() == null) {
            return;
        }
        if (message.getSuccessfulPayment() != null) {
            handleSuccessfulPayment(message);
            return;
        }
        if (message.getChat() == null || !"private".equals(message.getChat().getType())) {
            return;
        }
        User from = message.getFrom();
        Long uid = from.getId();
        if (message.hasPhoto() || message.hasDocument()) {
            handleProof(uid, message);
            return;
        }
        String text = message.getText() == null ? "" : message.getText().trim();
        if (text.startsWith("/paysupport")) {
            showPaySupport(uid);
            return;
        }
        if (text.startsWith("/terms")) {
            showTerms(uid, null);
            return;
        }
        if (isAdmin(uid) && text.startsWith("/vpn2refund")) {
            handleRefundCommand(uid, text);
            return;
        }
        if (isStaff(uid) && (text.startsWith("/panel") || text.startsWith("/admin"))) {
            showPanel(uid, null);
            return;
        }
        if (isAdmin(uid) && text.startsWith("/stats")) {
            sendHtml(uid, adminSummaryHtml(), null);
            return;
        }
        if (isAdmin(uid) && text.startsWith("/vpn2")) {
            handleAdminCommand(uid, text);
            return;
        }
        if (HK_MAIN.equals(text)) {
            awaitingReviewText.remove(uid); // нажатие нижней кнопки - не текст отзыва, ниже откроется главное меню
        }
        Long awaitingFeedbackId = awaitingReviewText.remove(uid);
        if (awaitingFeedbackId != null && !text.startsWith("/") && !text.isBlank()) {
            saveReviewText(uid, awaitingFeedbackId, text);
            return;
        }
        Long referrer = null;
        String source = null;
        boolean openPartners = false;
        if (text.startsWith("/start")) {
            String[] parts = text.split("\\s+");
            if (parts.length > 1 && parts[1].startsWith("ref_")) {
                try {
                    referrer = Long.parseLong(parts[1].substring(4));
                } catch (NumberFormatException ignored) {
                    // битая ссылка: просто без реферера
                }
            } else if (parts.length > 1 && ("from_egc".equals(parts[1]) || "from_egc_offer".equals(parts[1]))) {
                source = "egc"; // пришёл из игрового бота EGC
                newbieFunnel.log(uid, ru.gamebot.platform.service.NewbieFunnelService.VPN_OPEN);
                if ("from_egc_offer".equals(parts[1])) newbieFunnel.log(uid, ru.gamebot.platform.service.NewbieFunnelService.OFFER_VPN_TAP);
            } else if (parts.length > 1 && "partners".equals(parts[1])) {
                openPartners = true; // ссылка из основного бота на раздел «Партнёры»
            } else if (parts.length > 1 && parts[1].startsWith("from_bc_")) {
                source = parts[1].substring(5); // рассылка про VPN: bc_a / bc_b (волна 1, варианты текста), bc_w2 (волна 2)
            } else if (parts.length > 1 && parts[1].startsWith("pay_") && isAdmin(uid)) {
                // Ссылка из сообщения игрока менеджеру: открываем карточку его платежа с кнопками подтверждения
                openManualPaymentCard(uid, parts[1].substring(4));
                return;
            }
        }
        vpn.registerUser(uid, from.getFirstName(), from.getUserName(), referrer, source);
        if (!allowed(uid)) {
            showClosed(uid, null);
            return;
        }
        ensureHomeKeyboard(uid, text.startsWith("/start"));
        if (openPartners && subgram.enabled()) {
            showPartners(uid, null, from);
            return;
        }
        showMain(uid, null);
    }

    /** Нижняя кнопка «🏠 Главное меню» (игрокам и админам). Telegram ставит клавиатуру только вместе с сообщением, поэтому шлём значок и сразу удаляем: клавиатура остаётся.
     *  force (/start) - ставим заново; иначе один раз за запуск бота, чтобы кнопка появилась и у тех, кто пользуется только кнопками под сообщениями. */
    private void ensureHomeKeyboard(Long uid, boolean force) {
        if (!homeKeyboardSent.add(uid) && !force) {
            return;
        }
        org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.KeyboardRow row = new org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.KeyboardRow();
        row.add(new org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.KeyboardButton(HK_MAIN));
        SendMessage m = new SendMessage();
        m.setChatId(uid.toString());
        m.setText("🏠");
        m.setReplyMarkup(org.telegram.telegrambots.meta.api.objects.replykeyboard.ReplyKeyboardMarkup.builder()
                .keyboardRow(row).resizeKeyboard(true).build());
        try {
            Integer sent = execute(m).getMessageId();
            execute(new DeleteMessage(uid.toString(), sent));
        } catch (TelegramApiException e) {
            homeKeyboardSent.remove(uid); // не получилось - попробуем при следующем действии
            log.debug("VPN bot: failed to set home keyboard for {}: {}", uid, e.getMessage());
        }
    }

    /** Админы те же, что в основном боте: из настроек сервера и с ролью ADMIN в EGC. */
    private boolean isAdmin(Long uid) {
        return adminService.isAdmin(uid);
    }

    /** Бот включён и открыт для этого человека: всем (VPN2_OPEN), тестерам (VPN2_TEST_IDS), админам или тем, у кого уже есть ключ. */
    private boolean allowed(Long uid) {
        // у кого уже есть ключ (пробный или платный), доступ к боту остаётся и при закрытом наборе: ссылку подписки и оплату продления нужно уметь взять всегда
        return vpn.isEnabled() && (vpn.isOpen() || vpn.isTester(uid) || isAdmin(uid) || vpn.isTech(uid) || vpn.find(uid).isPresent());
    }

    // ---------------------------------------------------------------- кнопки

    private void handleCallback(CallbackQuery cq) {
        answerSilently(cq.getId());
        if (cq.getFrom() == null || cq.getData() == null) {
            return;
        }
        User from = cq.getFrom();
        Long uid = from.getId();
        Integer oldMsgId = cq.getMessage() == null ? null : cq.getMessage().getMessageId();
        vpn.registerUser(uid, from.getFirstName(), from.getUserName(), null, null);
        // админские кнопки (возвраты, панель, модерация) работают и в закрытом боте; права проверяют сами обработчики
        boolean staffButton = isStaff(uid) && (cq.getData().startsWith("adm:") || cq.getData().startsWith("p:") || cq.getData().startsWith("fbadm:"));
        if (!staffButton && !allowed(uid)) {
            showClosed(uid, oldMsgId);
            return;
        }
        ensureHomeKeyboard(uid, false);
        if (!cq.getData().startsWith("fb:")) {
            awaitingReviewText.remove(uid); // ушёл в другой раздел: следующее сообщение не считаем текстом отзыва
        }
        if (cq.getData().startsWith("m:") && handlePayCallback(uid, from, oldMsgId, cq.getData())) {
            return;
        }
        if (cq.getData().startsWith("p:")) {
            handlePanelCallback(uid, oldMsgId, cq.getData());
            return;
        }
        if (cq.getData().startsWith("adm:")) {
            handleAdminCallback(uid, oldMsgId, cq.getData());
            return;
        }
        if (cq.getData().startsWith("fbadm:")) {
            handleFeedbackModeration(uid, oldMsgId, cq.getData());
            return;
        }
        if (cq.getData().startsWith("fb:")) {
            handleFeedbackCallback(uid, oldMsgId, cq.getData());
            return;
        }
        switch (cq.getData()) {
            case "m:main" -> showMain(uid, oldMsgId);
            case "m:my" -> showMy(uid, oldMsgId);
            case "m:tariffs" -> showTariffs(uid, oldMsgId);
            case "m:howto" -> showHowto(uid, oldMsgId);
            case "m:ref" -> { if (vpn.isIsolated()) showMain(uid, oldMsgId); else showReferral(uid, oldMsgId); }
            case "m:terms" -> showTerms(uid, oldMsgId);
            case "m:about" -> showAbout(uid, oldMsgId);
            case "m:trial" -> startTrial(uid, oldMsgId);
            case "m:partners" -> showPartners(uid, oldMsgId, cq.getFrom());
            case "h:diag" -> showDiagnosis(uid, oldMsgId);
            case "h:qr" -> sendQr(uid);
            case "h:ok" -> showHelpOk(uid, oldMsgId);
            case "fu:off" -> disableFollowUps(uid, oldMsgId);
            default -> { }
        }
    }

    private void showClosed(Long uid, Integer oldMsgId) {
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        rows.add(List.of(keyboardFactory.url("🎮 Играть и получать EXC", egcUrl())));
        show(uid, oldMsgId, "🔐 <b>EGC VPN</b>\n\nСервис закрыт. Новые ключи мы не выдаём.\n\nEXC можно получать и тратить в основном боте клуба.", rows);
    }

    private void showMain(Long uid, Integer oldMsgId) {
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        rows.add(List.of(keyboardFactory.callback("👤 Личный кабинет", "m:my"), keyboardFactory.callback("💳 Тарифы", "m:tariffs")));
        rows.add(vpn.isIsolated() ? List.of(keyboardFactory.callback("📲 Как подключить", "m:howto"))
                : List.of(keyboardFactory.callback("📲 Как подключить", "m:howto"), keyboardFactory.callback("🎁 Пригласить друга", "m:ref")));
        if (subgram.enabled()) {
            rows.add(List.of(keyboardFactory.callback(ru.gamebot.platform.service.SubgramService.SECTION_LABEL, "m:partners")));
        }
        String reviewsUrl = reviewsChannelUrl();
        rows.add(reviewsUrl == null ? List.of(keyboardFactory.callback("📌 О сервисе", "m:about"))
                : List.of(keyboardFactory.callback("📌 О сервисе", "m:about"), keyboardFactory.url("📣 Отзывы", reviewsUrl)));
        if (isStaff(uid)) {
            rows.add(List.of(keyboardFactory.callback(isAdmin(uid) ? "🛠 Админ-панель" : "🛠 Панель", "p:menu")));
        }
        rows.add(List.of(keyboardFactory.url("🆘 Поддержка", supportLink(uid, "VPN-бот → главное меню", "общий вопрос по VPN"))));
        rows.add(List.of(keyboardFactory.url("🎮 Играть и копить EXC на скидку", egcUrl())));
        show(uid, oldMsgId, "🔐 <b>EGC VPN</b>\n\n"
                + (vpn.isIsolated() ? "Быстрый VPN для телефона и компьютера.\n" : "Быстрый VPN для телефона и компьютера от клуба EGC.\n")
                + "• До 2 устройств, подключение за минуту\n"
                + "• Личный ключ: он только твой\n"
                + "• Работает в России и за границей\n\n"
                + "<b>От 50 ₽ в неделю</b>, а первые " + daysText(vpn.getTrialDays()) + " бесплатно.", rows);
    }

    /** Раздел «Партнёры» (SubGram): список невыполненных каналов и ботов спонсоров, «Готово» перепроверяет подписки. Ничего не выдаёт в этом боте. */
    private void showPartners(Long uid, Integer oldMsgId, org.telegram.telegrambots.meta.api.objects.User from) {
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        if (!subgram.enabled() || !allowed(uid)) {
            showMain(uid, oldMsgId);
            return;
        }
        ru.gamebot.platform.service.SubgramService.Offer offer = subgram.fetch(uid, from == null ? null : from.getFirstName(),
                from == null ? null : from.getUserName(), from == null ? null : from.getLanguageCode(),
                from != null && Boolean.TRUE.equals(from.getIsPremium()));
        String title = ru.gamebot.platform.service.SubgramService.SECTION_LABEL;
        if ("error".equals(offer.status())) {
            rows.add(List.of(keyboardFactory.callback("🔄 Повторить", "m:partners")));
            rows.add(List.of(keyboardFactory.callback("⬅️ Меню", "m:main")));
            show(uid, oldMsgId, "<b>" + title + "</b>\n\nНе получилось загрузить список. Попробуй чуть позже.", rows);
            return;
        }
        int recorded = subgram.recordDone(uid, offer.sponsors());
        List<ru.gamebot.platform.service.SubgramService.Sponsor> pending = offer.sponsors().stream()
                .filter(ru.gamebot.platform.service.SubgramService.Sponsor::pending).limit(ru.gamebot.platform.service.SubgramService.MAX_SPONSORS).toList();
        subgram.recordOpen(uid, pending.size());
        if (pending.isEmpty()) {
            rows.add(List.of(keyboardFactory.callback("⬅️ Меню", "m:main")));
            show(uid, oldMsgId, "<b>" + title + "</b>\n\n" + (recorded > 0 ? "✅ Готово, спасибо!" : "Новых предложений пока нет. Загляни позже."), rows);
            return;
        }
        for (ru.gamebot.platform.service.SubgramService.Sponsor sp : pending) {
            String icon = "bot".equalsIgnoreCase(sp.type()) ? "🤖 " : "📢 ";
            String label = sp.name() != null && !sp.name().isBlank() ? sp.name() : (sp.buttonText() == null || sp.buttonText().isBlank() ? "Открыть" : sp.buttonText());
            if (label.length() > 40) label = label.substring(0, 40) + "…";
            rows.add(List.of(keyboardFactory.url(icon + label, sp.link())));
        }
        rows.add(List.of(keyboardFactory.callback("✅ Готово", "m:partners")));
        rows.add(List.of(keyboardFactory.callback("⬅️ Меню", "m:main")));
        show(uid, oldMsgId, "<b>" + title + "</b>\n\nКаналы и боты наших партнёров. Подпишись на тех, кто интересен, и нажми «Готово».", rows);
    }

    private void showMy(Long uid, Integer oldMsgId) {
        Optional<Vpn2Account> found = vpn.find(uid);
        if (found.isPresent()) {
            Vpn2Account a = found.get();
            if (vpn.isRunning(a)) {
                showKey(uid, oldMsgId, a, null);
                return;
            }
            if (Vpn2Account.STATUS_PENDING.equals(a.getStatus()) && Vpn2Account.PLAN_PAID.equals(a.getPlanType())) {
                List<List<InlineKeyboardButton>> rows = new ArrayList<>();
                rows.add(List.of(keyboardFactory.url("🆘 Поддержка", supportLink(uid, "VPN-бот → Личный кабинет (оплата получена, ключ выдаётся вручную)", "оплата получена, а ключ ещё не выдан"))));
                rows.add(List.of(keyboardFactory.callback("⬅️ Меню", "m:main")));
                show(uid, oldMsgId, "💳 <b>Оплата получена</b>\n\nКлюч VPN выдаём вручную, это займёт немного времени. Мы уже знаем и пришлём его сюда.", rows);
                return;
            }
        }
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        StringBuilder sb = new StringBuilder("🔑 <b>Личный кабинет</b>\n\n");
        if (vpn.isTrialAvailable(found)) {
            sb.append("Ключа пока нет. Возьми пробный на ").append(daysText(vpn.getTrialDays())).append(" бесплатно или оформи тариф.");
            rows.add(List.of(keyboardFactory.callback("🎁 " + daysText(vpn.getTrialDays()) + " бесплатно", "m:trial")));
        } else {
            sb.append("Срок твоего ключа истёк. Оформи тариф, и ключ снова заработает.");
        }
        rows.add(List.of(keyboardFactory.callback("💳 Тарифы", "m:tariffs")));
        rows.add(List.of(keyboardFactory.callback("⬅️ Меню", "m:main")));
        show(uid, oldMsgId, sb.toString(), rows);
    }

    /** Ключ: срок, лимиты, шаги подключения и личная ссылка подписки. headline - своя первая строка (после оплаты). */
    private void showKey(Long uid, Integer oldMsgId, Vpn2Account a, String headline) {
        boolean trial = Vpn2Account.PLAN_TRIAL.equals(a.getPlanType());
        StringBuilder sb = new StringBuilder();
        sb.append(headline != null ? headline : (trial ? "✅ <b>Пробный VPN включён</b>" : "✅ <b>EGC VPN активен</b>")).append("\n\n")
          .append("🆔 Твой ID: <code>").append(uid).append("</code>\n")
          .append("💎 Тариф: <b>").append(trial ? "пробный" : "платный").append("</b>\n")
          .append("До: <b>").append(DATE_TIME.format(a.getExpiresAt())).append("</b> · ")
          .append(trial ? "лимит " + vpn.getTrialGb() + " ГБ · 1 устройство" : "безлимит · до 2 устройств").append("\n\n")
          .append(trial && a.getLimitNotifiedAt() != null ? "⚠️ Пробный лимит трафика <b>исчерпан</b>: оформи тариф, чтобы продолжить.\n\n" : "")
          .append(connectSteps()).append("\n\n")
          .append("Твоя личная ссылка (никому не показывай):\n<code>").append(escape(vpn.subscriptionUrl(a))).append("</code>");
        if (!vpn.isIsolated()) {
            sb.append("\n\n🎮 <i>Играй в EGC, копи EXC и плати за VPN дешевле: ").append(formatExc(Vpn2Service.EXC_DISCOUNT)).append(" EXC = −50 ₽.</i>");
        }
        List<List<InlineKeyboardButton>> rows = new ArrayList<>(installRows());
        rows.add(List.of(keyboardFactory.callback("🛠 Не подключается?", "h:diag"), keyboardFactory.callback("📷 QR-код", "h:qr")));
        rows.add(List.of(keyboardFactory.callback(trial ? "💳 Оформить тариф" : "💳 Продлить", "m:tariffs"),
                keyboardFactory.url("🎮 Копить EXC", egcUrl())));
        rows.add(List.of(keyboardFactory.callback("⬅️ Меню", "m:main")));
        show(uid, oldMsgId, sb.toString(), rows);
    }

    private static String connectSteps() {
        return "<b>Как подключить (2 минуты)</b>\n"
                + "1. Установи приложение Happ (кнопки ниже)\n"
                + "2. Нажми на ссылку ниже, она скопируется\n"
                + "3. В Happ добавь подписку по этой ссылке из буфера обмена, обнови её и нажми «Подключить»";
    }

    private List<List<InlineKeyboardButton>> installRows() {
        return List.of(
                List.of(keyboardFactory.url("🍏 iPhone: Happ", APP_IOS), keyboardFactory.url("📱 Android: Happ", APP_ANDROID)),
                List.of(keyboardFactory.url("💻 Windows / Mac: Happ", APP_DESKTOP)));
    }

    private void showHowto(Long uid, Integer oldMsgId) {
        List<List<InlineKeyboardButton>> rows = new ArrayList<>(installRows());
        rows.add(List.of(keyboardFactory.callback("🛠 Не подключается?", "h:diag"), keyboardFactory.callback("📷 QR-код", "h:qr")));
        rows.add(List.of(keyboardFactory.callback("👤 Личный кабинет", "m:my")));
        rows.add(List.of(keyboardFactory.url("🆘 Поддержка", supportLink(uid, "VPN-бот → Как подключить", "не получается подключить VPN"))));
        rows.add(List.of(keyboardFactory.callback("⬅️ Меню", "m:main")));
        show(uid, oldMsgId, "📲 <b>Как подключить</b>\n\n" + connectSteps()
                + "\n\nСсылку подписки бери в разделе «Личный кабинет». Если что-то не получается, напиши в поддержку, поможем.", rows);
    }

    /** «7 дней», «1 день», «3 дня»: число с правильным склонением (срок пробного настраивается). */
    private static String daysText(int n) {
        int mod100 = n % 100;
        int mod10 = n % 10;
        String word = mod100 >= 11 && mod100 <= 14 ? "дней" : mod10 == 1 ? "день" : mod10 >= 2 && mod10 <= 4 ? "дня" : "дней";
        return n + " " + word;
    }

    private void showTariffs(Long uid, Integer oldMsgId) {
        try {
            userRepository.markTariffsViewed(uid, LocalDateTime.now());
        } catch (Exception e) {
            log.warn("VPN bot: failed to mark tariffs view for {}", uid, e);
        }
        StringBuilder sb = new StringBuilder("💳 <b>Тарифы EGC VPN</b>\n\n");
        for (Tariff t : Tariff.values()) {
            sb.append("• ").append(t.getTitle()).append(": <b>").append(t.getPriceRub()).append(" ₽</b> (").append(t.getStars()).append(" ⭐)");
            if (t != Tariff.W1) {
                // выгода считается к цене недель за тот же срок (50 ₽ в неделю), а не к месячной цене
                double full = Tariff.W1.getPriceRub() * (t.getDays() / 7.0);
                sb.append(", выгода ").append(Math.round(100.0 * (full - t.getPriceRub()) / full)).append("%");
            }
            sb.append("\n");
        }
        sb.append("\nБезлимитный трафик, до 2 устройств. Оплата звёздами Telegram ⭐.");
        long coins = excBalance(uid);
        if (!vpn.isIsolated()) sb.append("\n\n").append(excCard(coins));
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        boolean linkFailed = false;
        boolean excReady = coins >= Vpn2Service.EXC_DISCOUNT;
        for (Tariff t : Tariff.values()) {
            String label = "💳 " + t.getTitle() + ": " + t.getStars() + " ⭐";
            if (excReady && t.hasExcDiscount()) {
                // есть EXC на скидку: сначала спрашиваем, нужна ли она (недельный тариф без скидки, он сразу к оплате)
                rows.add(List.of(keyboardFactory.callback(label, "m:st:" + t.getKey())));
                continue;
            }
            String link = invoiceLink(t, false);
            if (link == null) {
                linkFailed = true;
                continue;
            }
            rows.add(List.of(keyboardFactory.url(label, link)));
        }
        if (linkFailed) {
            log.warn("VPN bot: failed to create Stars invoice link for tariffs screen, user {}", uid);
            sb.append("\n\n⚠️ Часть кнопок оплаты временно недоступна, попробуй через минуту.");
        }
        if (hasExtraPayMethods()) {
            rows.add(List.of(keyboardFactory.callback("💳 Другие способы оплаты", "m:pay")));
        }
        rows.add(List.of(keyboardFactory.callback("ℹ️ Условия", "m:terms")));
        rows.add(List.of(keyboardFactory.callback("⬅️ Меню", "m:main")));
        show(uid, oldMsgId, sb.toString(), rows);
    }

    /** Выбранный тариф от месяца, когда у игрока хватает EXC: спрашиваем, нужна ли скидка 50 ₽ за EXC. Нет - сразу окно оплаты звёздами, да - экран подтверждения. */
    private void showDiscountChoice(Long uid, Integer oldMsgId, String key) {
        Optional<Tariff> found = Tariff.byKey(key);
        if (found.isEmpty()) {
            showTariffs(uid, oldMsgId);
            return;
        }
        Tariff t = found.get();
        long coins = excBalance(uid);
        String plain = invoiceLink(t, false);
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        StringBuilder sb = new StringBuilder("💳 <b>").append(t.getTitle()).append("</b>\n\nЦена: <b>").append(t.getStars()).append(" ⭐</b>");
        if (t.hasExcDiscount() && coins >= Vpn2Service.EXC_DISCOUNT) {
            sb.append("\n\n🪙 У тебя ").append(formatExc(coins)).append(" EXC. Можно заплатить на 50 ₽ меньше: <b>")
              .append(t.getExcStars()).append(" ⭐</b>, и спишем ").append(formatExc(Vpn2Service.EXC_DISCOUNT)).append(" EXC.\n\n<b>Применить скидку?</b>");
            rows.add(List.of(keyboardFactory.callback("🪙 Да, со скидкой: " + t.getExcStars() + " ⭐", "m:sd:" + t.getKey())));
            if (plain != null) {
                rows.add(List.of(keyboardFactory.url("⭐ Нет, без скидки: " + t.getStars() + " ⭐", plain)));
            }
        } else if (plain != null) {
            rows.add(List.of(keyboardFactory.url("⭐ Оплатить " + t.getStars() + " ⭐", plain)));
        }
        if (plain == null) {
            sb.append("\n\n⚠️ Оплата временно недоступна, попробуй через минуту.");
        }
        rows.add(List.of(keyboardFactory.callback("⬅️ Тарифы", "m:tariffs")));
        show(uid, oldMsgId, sb.toString(), rows);
    }

    /** Подтверждение скидки за EXC: что будет с ценой и балансом, затем окно оплаты. EXC спишутся только после оплаты. */
    private void showDiscountConfirm(Long uid, Integer oldMsgId, String key) {
        Optional<Tariff> found = Tariff.byKey(key);
        long coins = excBalance(uid);
        if (found.isEmpty() || !found.get().hasExcDiscount() || coins < Vpn2Service.EXC_DISCOUNT) {
            showTariffs(uid, oldMsgId);
            return;
        }
        Tariff t = found.get();
        String link = invoiceLink(t, true);
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        StringBuilder sb = new StringBuilder("🪙 <b>Скидка за EXC</b>\n\n")
                .append(t.getTitle()).append("\n")
                .append("Без скидки: ").append(t.getStars()).append(" ⭐\n")
                .append("Со скидкой: <b>").append(t.getExcStars()).append(" ⭐</b>\n\n")
                .append("С баланса спишем ").append(formatExc(Vpn2Service.EXC_DISCOUNT)).append(" EXC (останется ")
                .append(formatExc(coins - Vpn2Service.EXC_DISCOUNT)).append("). EXC спишутся после оплаты.");
        if (link != null) {
            rows.add(List.of(keyboardFactory.url("✅ Подтвердить и оплатить " + t.getExcStars() + " ⭐", link)));
        } else {
            sb.append("\n\n⚠️ Оплата временно недоступна, попробуй через минуту.");
        }
        rows.add(List.of(keyboardFactory.callback("⬅️ Назад", "m:st:" + t.getKey())));
        show(uid, oldMsgId, sb.toString(), rows);
    }

    /** Карточка скидки за EXC: прогресс до 18 000 EXC у игрока EGC, «скидка доступна» или объяснение для тех, у кого профиля EGC ещё нет. */
    private static String excCard(long coins) {
        long goal = Vpn2Service.EXC_DISCOUNT;
        if (coins >= goal) {
            return "🪙 <b>Скидка за EXC</b>\nУ тебя " + formatExc(coins) + " EXC. На тарифы от месяца можно заплатить на 50 ₽ меньше: бот предложит скидку, когда выберешь тариф.";
        }
        if (coins >= 0) {
            long pct = Math.min(100, coins * 100 / goal);
            return "🪙 <b>Скидка за EXC</b>\nУ тебя " + formatExc(coins) + " из " + formatExc(goal) + " EXC\n"
                    + progressBar(coins, goal) + " " + pct + "%\n"
                    + "Когда наберёшь " + formatExc(goal) + " EXC, сможешь заплатить на 50 ₽ меньше (тарифы от месяца).";
        }
        return "🪙 <b>Скидка за EXC</b>\nEXC можно заработать в играх и заданиях EGC. За " + formatExc(goal) + " EXC скидка 50 ₽ (тарифы от месяца).";
    }

    private static String progressBar(long current, long goal) {
        int filled = (int) Math.max(0, Math.min(10, current * 10 / goal));
        return "▰".repeat(filled) + "▱".repeat(10 - filled);
    }

    /** Ссылка на канал отзывов для кнопки: только если канал задан публичным именем (@name); для закрытого id ссылки нет. */
    private String reviewsChannelUrl() {
        String ch = vpn.getReviewsChannel();
        return ch != null && ch.startsWith("@") && ch.length() > 1 ? "https://t.me/" + ch.substring(1) : null;
    }

    private void showAbout(Long uid, Integer oldMsgId) {
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        rows.add(List.of(keyboardFactory.callback("ℹ️ Условия", "m:terms"), keyboardFactory.url("🆘 Поддержка", supportLink(uid, "VPN-бот → О сервисе", "вопрос про VPN"))));
        rows.add(List.of(keyboardFactory.callback("⬅️ Назад", "m:main")));
        show(uid, oldMsgId, "📌 <b>О сервисе EGC VPN</b>\n\n"
                + "🚀 <b>Быстрые серверы</b>\nПодключение идёт через наши серверы, поэтому видео и сайты открываются без задержек.\n\n"
                + "🛡 <b>Защита данных</b>\nТрафик шифруется. Адреса посещаемых сайтов мы не сохраняем.\n\n"
                + "🔑 <b>Твой ключ - твоя безопасность</b>\nКлюч личный: не передавай его другим, иначе подключение может перестать работать."
                + (vpn.isIsolated() ? "" : "\n\n🎮 <b>Скидка за игру</b>\nИграй в EGC, копи EXC и плати за VPN дешевле."), rows);
    }

    private void showTerms(Long uid, Integer oldMsgId) {
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        rows.add(List.of(keyboardFactory.url("🆘 Поддержка", supportLink(uid, "VPN-бот → Тарифы → Условия", "вопрос по условиям VPN"))));
        rows.add(List.of(keyboardFactory.callback("⬅️ Назад", "m:tariffs"), keyboardFactory.callback("🏠 Меню", "m:main")));
        show(uid, oldMsgId, "ℹ️ <b>Условия EGC VPN</b>\n\n"
                + "Мы сохраняем технические данные подключения (время, IP и объём трафика) 90 дней для безопасности и поддержки. "
                + "Адреса посещаемых сайтов мы не сохраняем.\n\n"
                + "Один ключ на аккаунт, передавать его другим нельзя. Пробный период выдаётся один раз.\n\n"
                + "Оплата: звёзды Telegram, списываются один раз за выбранный срок. Автопродления нет, о конце срока мы напомним.\n"
                + "Возврат и вопросы по оплате: /paysupport.", rows);
    }

    /** /paysupport: Telegram требует от ботов с платежами ответ, куда писать по вопросам оплаты. */
    private void showPaySupport(Long uid) {
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        rows.add(List.of(keyboardFactory.url("🆘 Написать в поддержку", supportLink(uid, "VPN-бот → /paysupport (вопросы по оплате)", "платёж прошёл, а ключ не выдан, или нужен возврат"))));
        sendHtml(uid, "💳 <b>Вопросы по оплате</b>\n\n"
                + "Если платёж прошёл, а ключ не выдан, или нужен возврат, напиши в поддержку и укажи свой ID <code>" + uid + "</code>, дату и тариф. "
                + "Мы всё проверим и вернём звёзды, если пришло не то, что было оплачено.", rows);
    }

    private void showReferral(Long uid, Integer oldMsgId) {
        String link = "https://t.me/" + vpn.getBotUsername() + "?start=ref_" + uid;
        // URLEncoder кодирует пробел как «+», а в t.me/share/url плюс остаётся плюсом: заменяем на %20
        String share = "https://t.me/share/url?url=" + URLEncoder.encode(link, StandardCharsets.UTF_8).replace("+", "%20")
                + "&text=" + URLEncoder.encode("EGC VPN: быстрый VPN для телефона и компьютера. Первые " + daysText(vpn.getTrialDays()) + " бесплатно!",
                        StandardCharsets.UTF_8).replace("+", "%20");
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        rows.add(List.of(keyboardFactory.url("📤 Отправить другу", share)));
        rows.add(List.of(keyboardFactory.callback("⬅️ Меню", "m:main")));
        show(uid, oldMsgId, "🎁 <b>Пригласи друга</b>\n\n"
                + "Отправь другу свою ссылку. Когда он оформит VPN за звёзды, вы оба получите <b>+" + Vpn2Service.REFERRAL_BONUS_DAYS + " дней</b>.\n\n"
                + "Твоя ссылка:\n<code>" + escape(link) + "</code>", rows);
    }

    /** Пробный период: нужна подписка на канал EGC (проверяет основной бот, он админ канала); один раз на аккаунт (проверяет Vpn2Service). */
    private void startTrial(Long uid, Integer oldMsgId) {
        Boolean member = vpn.isIsolated() ? Boolean.TRUE : egcBot.checkRequiredChannelForVpnBot(uid);
        if (Boolean.FALSE.equals(member)) {
            List<List<InlineKeyboardButton>> rows = new ArrayList<>();
            String channelUrl = egcBot.requiredChannelJoinUrl();
            if (channelUrl != null && !channelUrl.isBlank()) {
                rows.add(List.of(keyboardFactory.url("📢 Подписаться", channelUrl)));
            }
            rows.add(List.of(keyboardFactory.callback("✅ Я подписался", "m:trial")));
            rows.add(List.of(keyboardFactory.callback("⬅️ Назад", "m:my")));
            show(uid, oldMsgId, "🎁 <b>Пробный VPN на " + daysText(vpn.getTrialDays()) + ", бесплатно</b>\n\nЧтобы получить ключ, подпишись на наш канал.", rows);
            return;
        }
        try {
            showKey(uid, oldMsgId, vpn.startTrial(uid), null);
        } catch (VpnException e) {
            if ("TRIAL_USED".equals(e.getCode())) {
                showMy(uid, oldMsgId);
            } else {
                List<List<InlineKeyboardButton>> rows = new ArrayList<>();
                rows.add(List.of(keyboardFactory.callback("⬅️ Меню", "m:main")));
                show(uid, oldMsgId, "⚠️ Не получилось выдать ключ. Попробуй через несколько минут, мы уже знаем о проблеме.", rows);
            }
        }
    }

    // ---------------------------------------------------------------- оплата Stars

    /** Ответ на pre_checkout в течение 10 секунд (требование Telegram): проверяем товар, цену, доступ и хватает ли EXC для скидки. */
    private void handlePreCheckout(PreCheckoutQuery query) {
        AnswerPreCheckoutQuery answer = new AnswerPreCheckoutQuery();
        answer.setPreCheckoutQueryId(query.getId());
        String reject = preCheckoutReject(query);
        if (reject != null) {
            answer.setOk(false);
            answer.setErrorMessage(reject);
        } else {
            answer.setOk(true);
        }
        try {
            execute(answer);
        } catch (TelegramApiException e) {
            log.error("VPN bot: failed to answer pre_checkout {}", query.getId(), e);
        }
    }

    private String preCheckoutReject(PreCheckoutQuery query) {
        Long uid = query.getFrom().getId();
        String payload = query.getInvoicePayload();
        Optional<Tariff> tariff = parseTariff(payload);
        if (tariff.isEmpty()) {
            return "Неизвестный товар";
        }
        boolean exc = isExcPayload(payload);
        int expected = exc ? tariff.get().getExcStars() : tariff.get().getStars();
        if (query.getTotalAmount() == null || query.getTotalAmount() != expected) {
            return "Цена изменилась, открой тарифы заново";
        }
        if (!allowed(uid)) {
            return "VPN пока недоступен";
        }
        if (exc && excBalance(uid) < Vpn2Service.EXC_DISCOUNT) {
            return "Не хватает EXC для скидки";
        }
        if (exc) {
            String profileBlock = userService.findByTelegramId(uid).map(ru.gamebot.platform.service.RewardService::spendProfileBlock).orElse(null);
            if (profileBlock != null) return profileBlock + " Или оплати без скидки за EXC.";
        }
        return null;
    }

    /** Деньги Telegram уже списал: любой сбой выдачи - честное сообщение игроку и алерт админам, а не тишина. EXC списываются только после успешной выдачи. */
    private void handleSuccessfulPayment(Message message) {
        SuccessfulPayment pay = message.getSuccessfulPayment();
        Long uid = message.getFrom().getId();
        String payload = pay.getInvoicePayload();
        String chargeId = pay.getTelegramPaymentChargeId();
        try {
            Optional<Tariff> parsed = parseTariff(payload);
            if (parsed.isEmpty()) {
                throw new IllegalStateException("неизвестный товар " + payload);
            }
            Tariff tariff = parsed.get();
            boolean exc = isExcPayload(payload);
            Vpn2Account account;
            try {
                account = vpn.activatePaid(uid, tariff, chargeId);
            } catch (VpnException e) {
                throw new IllegalStateException("VPN не выдан после оплаты (" + e.getCode() + ")");
            }
            long excSpent = 0;
            String excNote = "";
            if (exc) {
                Optional<AppUser> appUser = userService.findByTelegramId(uid);
                if (appUser.isPresent()) {
                    AppUser u = appUser.get();
                    try {
                        excTransactionService.refreshCoins(u);
                        if (u.getCoins() >= Vpn2Service.EXC_DISCOUNT) {
                            excTransactionService.creditExc(u, -Vpn2Service.EXC_DISCOUNT, ExcTransactionService.SHOP_BUY, "EGC VPN (бот): скидка за EXC");
                            excSpent = Vpn2Service.EXC_DISCOUNT;
                            excNote = ", списано " + formatExc(excSpent) + " EXC";
                        } else {
                            excNote = ", EXC НЕ списаны (не хватило на момент оплаты)";
                        }
                    } catch (Exception e) {
                        log.error("VPN bot: failed to debit EXC after Stars payment, user {}", uid, e);
                        excNote = ", EXC НЕ списаны (ошибка)";
                    }
                } else {
                    excNote = ", EXC НЕ списаны (нет профиля EGC)";
                }
            }
            try {
                vpn.recordPayment(uid, tariff, pay.getTotalAmount() == null ? 0 : pay.getTotalAmount(), excSpent, chargeId);
            } catch (Exception e) {
                log.error("VPN bot: failed to record payment {}", chargeId, e); // журнал вторичен: ключ уже выдан
            }
            String bonusNote = "";
            try {
                Long referrer = vpn.isIsolated() ? null : vpn.rewardReferral(uid);
                if (referrer != null) {
                    bonusNote = "\n🎁 За приглашение тебе начислено +" + Vpn2Service.REFERRAL_BONUS_DAYS + " дней.";
                    sendHtml(referrer, "🎁 <b>Твой друг оформил VPN</b>\n\nТебе начислено +" + Vpn2Service.REFERRAL_BONUS_DAYS + " дней к твоему ключу.", null);
                    account = vpn.find(uid).orElse(account);
                }
            } catch (Exception e) {
                log.error("VPN bot: referral reward failed for buyer {}", uid, e);
            }
            alertAdmins("🔐 <b>Покупка в VPN-боте</b>: " + escape(message.getFrom().getFirstName()) + " (<code>" + uid + "</code>), "
                    + escape(tariff.getTitle()) + ", " + (pay.getTotalAmount() == null ? 0 : pay.getTotalAmount()) + " ⭐" + escape(excNote));
            showKey(uid, null, account, "✅ <b>Оплачено!</b> VPN работает до " + DATE_TIME.format(account.getExpiresAt()) + bonusNote);
        } catch (Exception e) {
            log.error("VPN bot: payment handling failed, user {}, charge {}", uid, chargeId, e);
            alertAdmins("🚨 <b>ОПЛАТА В VPN-БОТЕ не обработана</b>\nИгрок <code>" + uid + "</code>, товар <code>" + escape(payload) + "</code>, "
                    + (pay.getTotalAmount() == null ? 0 : pay.getTotalAmount()) + " ⭐, платёж <code>" + escape(chargeId) + "</code>\n"
                    + escape(String.valueOf(e.getMessage())));
            sendHtml(uid, "💳 <b>Оплата получена</b>\n\nКлюч выдаём вручную, это займёт немного времени. Мы уже знаем и пришлём его сюда.", null);
        }
    }

    private static Optional<Tariff> parseTariff(String payload) {
        if (payload == null || !payload.startsWith("vpn2:")) {
            return Optional.empty();
        }
        String[] parts = payload.split(":");
        return parts.length >= 2 ? Tariff.byKey(parts[1]) : Optional.empty();
    }

    private static boolean isExcPayload(String payload) {
        return payload != null && payload.endsWith(":exc");
    }

    /** Ссылка на инвойс Stars (createInvoiceLink токеном ЭТОГО бота: оплата и pre_checkout придут сюда). null - не удалось. */
    private String invoiceLink(Tariff t, boolean exc) {
        String payload = "vpn2:" + t.getKey() + (exc ? ":exc" : "");
        String cached = invoiceLinks.get(payload);
        if (cached != null) {
            return cached;
        }
        try {
            int stars = exc ? t.getExcStars() : t.getStars();
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("title", "EGC VPN: " + t.getTitle());
            body.put("description", "Личный ключ EGC VPN на " + t.getTitle() + ", безлимитный трафик, до 2 устройств"
                    + (exc ? ". Со скидкой за EXC" : ""));
            body.put("payload", payload);
            body.put("provider_token", "");
            body.put("currency", "XTR");
            body.put("prices", List.of(Map.of("label", "VPN " + t.getTitle(), "amount", stars)));
            java.net.http.HttpRequest request = java.net.http.HttpRequest.newBuilder()
                    .uri(java.net.URI.create("https://api.telegram.org/bot" + vpn.getBotToken() + "/createInvoiceLink"))
                    .header("Content-Type", "application/json")
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                    .build();
            java.net.http.HttpResponse<String> response = http.send(request, java.net.http.HttpResponse.BodyHandlers.ofString());
            JsonNode root = objectMapper.readTree(response.body());
            if (response.statusCode() == 200 && root.path("ok").asBoolean(false)) {
                String link = root.path("result").asText();
                invoiceLinks.put(payload, link);
                return link;
            }
            log.error("VPN bot: createInvoiceLink failed ({}): HTTP {} {}", payload, response.statusCode(), response.body());
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception e) {
            log.error("VPN bot: createInvoiceLink failed ({})", payload, e);
            return null;
        }
    }

    /** Баланс EXC в основной базе EGC; -1 - человека нет в основном боте (EXC у него нет вовсе). */
    private long excBalance(Long uid) {
        if (vpn.isIsolated()) return -1;
        try {
            Optional<AppUser> u = userService.findByTelegramId(uid);
            return u.isPresent() ? u.get().getCoins() : -1;
        } catch (Exception e) {
            log.warn("VPN bot: EXC balance lookup failed for {}", uid, e);
            return -1;
        }
    }

    // ---------------------------------------------------------------- админ

    /** /vpn2 ID [trial|m1|m3|m12|off]: ручная выдача (в т.ч. после сбоя панели при оплате) и статус. Без действия - статус аккаунта. */
    private void handleAdminCommand(Long adminId, String text) {
        String[] parts = text.split("\\s+");
        if (parts.length < 2) {
            sendHtml(adminId, "Формат: <code>/vpn2 ID</code> (статус), <code>/vpn2 ID trial</code>, <code>/vpn2 ID m1</code>, <code>m3</code>, <code>m12</code> (выдать срок), <code>/vpn2 ID off</code>.\n"
                    + "Перенос всех ключей в текущую панель после смены настроек: <code>/vpn2 sync</code>, затем сообщение игрокам про новую ссылку: <code>/vpn2 notify</code>. Предупреждение о перебоях всем с работающим ключом: <code>/vpn2 warn</code>. Статистика: <code>/stats</code>. Состояние: " + (vpn.isEnabled() ? "включён" : "выключен (VPN2_ENABLED и настройки панели)")
                    + ", " + (vpn.isOpen() ? "открыт всем" : "закрыт (админы, тестеры и те, у кого уже есть ключ)"), null);
            return;
        }
        if ("sync".equalsIgnoreCase(parts[1])) {
            int moved = vpn.resyncAll();
            sendHtml(adminId, "🔄 Работающих ключей перенесено в панель: <b>" + moved + "</b>. Если сменилась панель или адрес подписки, игрокам нужна новая ссылка из «Личного кабинета» (сообщить: <code>/vpn2 notify</code>). Если добавлен только inbound, ссылка прежняя: достаточно обновить подписку в приложении.", null);
            return;
        }
        if ("notify".equalsIgnoreCase(parts[1])) {
            // после переноса на новую панель (/vpn2 sync): всем с работающим ключом - сообщение, что ссылка подписки новая
            java.util.List<Long> holders = vpn.runningKeyHolderIds();
            int sent = 0;
            for (Long holder : holders) {
                try {
                    List<List<InlineKeyboardButton>> notifyRows = new ArrayList<>();
                    notifyRows.add(List.of(keyboardFactory.callback("👤 Личный кабинет", "m:my")));
                    sendHtml(holder, "🔄 <b>Мы обновили серверы EGC VPN</b>\n\nСтарая ссылка подписки больше не работает. Открой «Личный кабинет», скопируй новую ссылку и добавь её в Happ (старую подписку можно удалить). Срок твоего ключа не изменился.", notifyRows);
                    sent++;
                    Thread.sleep(60);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (Exception e) {
                    log.warn("VPN bot: notify about new servers failed for {}", holder, e);
                }
            }
            sendHtml(adminId, "📨 Сообщение о новой ссылке отправлено: <b>" + sent + "</b> из " + holders.size() + " работающих ключей.", null);
            return;
        }
        if ("warn".equalsIgnoreCase(parts[1])) {
            // предупреждение о возможных перебоях (переезд серверов): всем с работающим ключом, без ссылок
            java.util.List<Long> holders = vpn.runningKeyHolderIds();
            int sent = 0;
            for (Long holder : holders) {
                try {
                    List<List<InlineKeyboardButton>> warnRows = new ArrayList<>();
                    warnRows.add(List.of(keyboardFactory.callback("👤 Личный кабинет", "m:my")));
                    sendHtml(holder, "🔧 <b>Возможны перебои в работе EGC VPN</b>\n\nМы переезжаем на новые серверы. В ближайшие часы VPN может работать медленнее или на минуту пропадать.\n\nЕсли не подключается, открой «Личный кабинет», скопируй ссылку подписки, обнови её в Happ и нажми «Подключить».\n\nСрок твоего ключа не меняется. Спасибо, что с нами!", warnRows);
                    sent++;
                    Thread.sleep(60);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (Exception e) {
                    log.warn("VPN bot: warning about interruptions failed for {}", holder, e);
                }
            }
            sendHtml(adminId, "📨 Предупреждение о перебоях отправлено: <b>" + sent + "</b> из " + holders.size() + " работающих ключей.", null);
            return;
        }
        long targetId;
        try {
            targetId = Long.parseLong(parts[1]);
        } catch (NumberFormatException e) {
            sendHtml(adminId, "⚠️ ID должен быть числом. Пример: <code>/vpn2 123456789 trial</code>", null);
            return;
        }
        String action = parts.length > 2 ? parts[2].toLowerCase() : "";
        try {
            switch (action) {
                case "trial" -> vpn.startTrial(targetId);
                case "off" -> vpn.disable(targetId);
                case "" -> { }
                default -> {
                    Optional<Tariff> tariff = Tariff.byKey(action);
                    if (tariff.isEmpty()) {
                        sendHtml(adminId, "⚠️ Действие: trial, w1, m1, m3, m12 или off.", null);
                        return;
                    }
                    vpn.activatePaid(targetId, tariff.get(), "admin:" + adminId + ":" + System.currentTimeMillis());
                }
            }
        } catch (VpnException e) {
            sendHtml(adminId, "⚠️ VPN: " + escape(e.getMessage()) + " (" + e.getCode() + ")", null);
            return;
        } catch (Exception e) {
            log.warn("VPN bot admin command failed", e);
            sendHtml(adminId, "⚠️ VPN: непредвиденная ошибка, подробности в логе.", null);
            return;
        }
        Optional<Vpn2Account> account = vpn.find(targetId);
        if (account.isEmpty()) {
            sendHtml(adminId, "У игрока " + targetId + " нет VPN-аккаунта.", null);
            return;
        }
        Vpn2Account a = account.get();
        sendHtml(adminId, "🔐 <b>VPN игрока " + targetId + "</b>\nТариф: " + a.getPlanType() + ", статус: " + a.getStatus()
                + "\nДо: " + (a.getExpiresAt() == null ? "-" : DATE_TIME.format(a.getExpiresAt()))
                + "\nПодписка: " + escape(vpn.subscriptionUrl(a)), null);
        if (!action.isEmpty() && !"off".equals(action) && a.getExpiresAt() != null && vpn.isRunning(a)) {
            sendHtml(targetId, "🔐 <b>EGC VPN</b>\n\nТвой ключ обновлён, он работает до " + DATE_TIME.format(a.getExpiresAt()) + ".", null);
        }
    }

    // ---------------------------------------------------------------- напоминания

    /** Напоминания о сроке: раз в час, за 2 дня до конца и после окончания (не позже чем через 3 дня); не чаще двух на один срок (reminderStage в аккаунте).
     *  Бэклог: до запуска аккаунтов нет, а окно «истёк не позже 3 дней назад» не даёт слать про давно закончившееся. */
    @Scheduled(initialDelay = 5 * 60_000L, fixedDelay = 60 * 60_000L)
    public void remind() {
        if (!registered || !vpn.isEnabled()) {
            return;
        }
        try {
            LocalDateTime now = LocalDateTime.now();
            for (Vpn2Account a : accountRepository.findByStatusAndReminderStageLessThanAndExpiresAtBetween(
                    Vpn2Account.STATUS_ACTIVE, 1, now, now.plusDays(REMIND_SOON_DAYS))) {
                remindOne(a, 1, "🔐 <b>EGC VPN скоро закончится!</b>\n\nДействует до <b>" + a.getExpiresAt().format(DATE_SHORT) + "</b>.\n\n"
                        + (Vpn2Account.PLAN_TRIAL.equals(a.getPlanType()) ? "Если понравилось, оформи тариф, чтобы не потерять доступ." : "Продли заранее, чтобы не остаться без VPN."),
                        "💳 Продлить");
            }
            for (Vpn2Account a : accountRepository.findByStatusAndReminderStageLessThanAndExpiresAtBetween(
                    Vpn2Account.STATUS_ACTIVE, 2, now.minusDays(REMIND_EXPIRED_WINDOW_DAYS), now)) {
                remindOne(a, 2, Vpn2Account.PLAN_TRIAL.equals(a.getPlanType())
                        ? "🔐 <b>Пробный период EGC VPN закончился</b>\nХочешь продолжить? Неделя стоит " + Tariff.W1.getStars() + " ⭐, месяц " + Tariff.M1.getStars() + " ⭐."
                        : "🔐 <b>Срок EGC VPN истёк</b>\nПродли, и ключ снова заработает.",
                        "💳 Оформить");
            }
        } catch (Exception e) {
            log.warn("VPN bot reminders failed", e);
        }
    }

    private void remindOne(Vpn2Account a, int stage, String html, String button) {
        try {
            a.setReminderStage(stage);
            accountRepository.save(a); // сначала отметка: при сбое отправки лучше пропустить напоминание, чем слать его каждый час
            long coins = excBalance(a.getTelegramId());
            String excLine = coins >= Vpn2Service.EXC_DISCOUNT
                    ? "\n\n🪙 У тебя " + formatExc(coins) + " EXC, можно продлить на 50 ₽ дешевле: спишем " + formatExc(Vpn2Service.EXC_DISCOUNT) + " EXC."
                    : coins >= 0
                            ? "\n\n🪙 Ещё " + formatExc(Vpn2Service.EXC_DISCOUNT - coins) + " EXC, и можно будет продлить на 50 ₽ дешевле."
                            : "";
            List<List<InlineKeyboardButton>> rows = new ArrayList<>();
            rows.add(List.of(keyboardFactory.callback(button, "m:tariffs")));
            if (coins >= 0 && coins < Vpn2Service.EXC_DISCOUNT) {
                rows.add(List.of(keyboardFactory.url("🎮 Заработать EXC", egcUrl())));
            }
            sendHtml(a.getTelegramId(), html + excLine, rows);
        } catch (Exception e) {
            log.warn("VPN bot reminder failed for {}", a.getTelegramId(), e);
        }
    }

    // ---------------------------------------------------------------- дожимные сообщения

    private static final java.time.ZoneId MOSCOW = java.time.ZoneId.of("Europe/Moscow");

    /** Раз в 20 минут, только с 10:00 до 21:00 по Москве. Тексты обещают оплату EXC, поэтому при выключенной оплате EXC цепочка молчит.
     *  Бэклог: у каждого шага узкое окно по времени и своя отметка (ставится до отправки), поэтому старая база залпом ничего не получит. */
    @Scheduled(initialDelay = 8 * 60_000L, fixedDelay = 20 * 60_000L)
    public void sendFollowUps() {
        boolean isolated = vpn.isIsolated();   // без связи с основным ботом: остальные шаги обещают EXC, остаётся только сервисное «последний день»
        if (!registered || !vpn.isEnabled() || (!isolated && !vpn.isExcPayEnabled()) || !daytimeInMoscow()) {
            return;
        }
        runFollowUpStep("last day", this::followUpLastDay);
        if (isolated) {
            return;
        }
        runFollowUpStep("second connect", this::followUpNotConnected);
        if (!vpnHealthy()) {
            return; // пока проверка VPN красная, продающие сообщения не шлём
        }
        runFollowUpStep("trial expired", this::followUpTrialExpired);
        runFollowUpStep("tariffs viewed", this::followUpTariffsViewed);
        if (vpn.isOpen()) {
            runFollowUpStep("no trial", this::followUpNoTrial);
        }
    }

    private void runFollowUpStep(String name, Runnable step) {
        try {
            step.run();
        } catch (Exception e) {
            log.warn("VPN bot follow-up step '{}' failed", name, e);
        }
    }

    private static boolean daytimeInMoscow() {
        int hour = java.time.ZonedDateTime.now(MOSCOW).getHour();
        return hour >= 10 && hour < 21;
    }

    private boolean vpnHealthy() {
        Vpn2HealthService.Status s = health.status();
        if (s.panelFailures() >= 2) {
            return false;
        }
        return !s.heartbeatExpected() || (s.ok() && System.currentTimeMillis() - s.lastBeatMs() <= 15 * 60_000L);
    }

    /** Не писали ли человеку дожимное за последние сутки. */
    private boolean freeForFollowUp(Long uid) {
        return userRepository.findByTelegramId(uid)
                .map(u -> u.getFollowUpAt() == null || u.getFollowUpAt().isBefore(LocalDateTime.now().minusHours(24)))
                .orElse(true);
    }

    private boolean remindersOff(Long uid) {
        return userRepository.findByTelegramId(uid).map(ru.gamebot.platform.domain.model.Vpn2User::isRemindOff).orElse(false);
    }

    private void sendFollowUp(Long uid, String html, List<List<InlineKeyboardButton>> rows) {
        try {
            userRepository.markFollowUp(uid, LocalDateTime.now());
            sendHtml(uid, html, rows);
            Thread.sleep(60);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.warn("VPN bot follow-up failed for {}", uid, e);
        }
    }

    private List<InlineKeyboardButton> remindOffRow() {
        return List.of(keyboardFactory.callback("🔕 Не напоминать", "fu:off"));
    }

    /** 1. Открыл бота и не взял пробный: через 3 часа и ещё раз через 2 дня. */
    private void followUpNoTrial() {
        LocalDateTime now = LocalDateTime.now();
        // сначала второй шаг: иначе только что получивший первое сообщение мог бы сразу попасть под него
        for (ru.gamebot.platform.domain.model.Vpn2User u : userRepository.findByTrialOfferStageAndRemindOffFalseAndCreatedAtBetween(1, now.minusDays(5), now.minusDays(2))) {
            offerTrial(u.getTelegramId(), 2, "🎁 <b>Твои " + daysText(vpn.getTrialDays()) + " всё ещё здесь</b>\n"
                    + "Включай бесплатно. Пока идёт пробный, копи EXC в играх: ими можно оплатить VPN и дальше.\n\nБольше про пробный напоминать не будем.");
        }
        for (ru.gamebot.platform.domain.model.Vpn2User u : userRepository.findByTrialOfferStageAndRemindOffFalseAndCreatedAtBetween(0, now.minusHours(24), now.minusHours(3))) {
            offerTrial(u.getTelegramId(), 1, "🎮 <b>А ты знаешь, что VPN можно получить за игры?</b>\n\n"
                    + "Выполняй игровые квесты в EGC, копи EXC и бери VPN без денег.\n\n"
                    + "А начать можно прямо сейчас: " + daysText(vpn.getTrialDays()) + " бесплатно, без карты.");
        }
    }

    private void offerTrial(Long uid, int stage, String html) {
        if (accountRepository.findByTelegramId(uid).isPresent() || !freeForFollowUp(uid)) {
            return;
        }
        userRepository.markTrialOffer(uid, stage);
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        rows.add(List.of(keyboardFactory.callback("🎁 Забрать " + daysText(vpn.getTrialDays()), "m:trial")));
        rows.add(List.of(keyboardFactory.url("🎮 Играть и копить EXC", egcUrl())));
        rows.add(remindOffRow());
        sendFollowUp(uid, html, rows);
    }

    /** 2. Ключ выдан сутки назад, а VPN так и не включали. */
    private void followUpNotConnected() {
        LocalDateTime now = LocalDateTime.now();
        List<Vpn2Account> pending = accountRepository.findByStatusAndHelpNudgedAtIsNotNullAndConnectNudge2AtIsNullAndCreatedAtBetween(
                        Vpn2Account.STATUS_ACTIVE, now.minusHours(48), now.minusHours(24)).stream()
                .filter(a -> vpn.isRunning(a) && freeForFollowUp(a.getTelegramId()))
                .toList();
        if (pending.isEmpty()) {
            return;
        }
        Map<String, VpnPanelClient.ClientStat> stats;
        try {
            stats = vpn.allClientStats();
        } catch (VpnPanelClient.PanelException e) {
            log.warn("VPN bot second connection nudge: panel unavailable", e);
            return; // отметки ещё не ставили: повторим в следующий проход
        }
        for (Vpn2Account a : pending) {
            VpnPanelClient.ClientStat st = stats.get(a.getPanelEmail());
            if (st == null) {
                continue; // панель не показала клиента: не знаем, подключался ли, проверим в следующий проход
            }
            a.setConnectNudge2At(now);
            accountRepository.save(a);
            if (st.used() > 0 || st.lastOnlineMs() > 0) {
                continue;
            }
            List<List<InlineKeyboardButton>> rows = new ArrayList<>();
            rows.add(List.of(keyboardFactory.callback("🛠 Помогите мне", "h:diag")));
            rows.add(List.of(keyboardFactory.callback("✅ Всё уже работает", "h:ok")));
            sendFollowUp(a.getTelegramId(), "🛠 <b>Почти получилось!</b>\nКлюч у тебя, а VPN ещё не включался.\n\n"
                    + "Давай добьём за 3 шага? А потом играй, копи EXC и продлевай VPN без денег.", rows);
        }
    }

    /** 3. Пробный закончился 3 дня назад, оплаты не было. reminderStage = 3 - отправлено; новый срок сбрасывает отметку. */
    private void followUpTrialExpired() {
        LocalDateTime now = LocalDateTime.now();
        for (Vpn2Account a : accountRepository.findByPlanTypeAndStatusAndExpiresAtBetween(
                Vpn2Account.PLAN_TRIAL, Vpn2Account.STATUS_ACTIVE, now.minusDays(5), now.minusDays(3))) {
            Long uid = a.getTelegramId();
            if (a.getReminderStage() >= 3 || remindersOff(uid) || !paymentRepository.findTop5ByTelegramIdOrderByCreatedAtDesc(uid).isEmpty() || !freeForFollowUp(uid)) {
                continue;
            }
            a.setReminderStage(3);
            accountRepository.save(a);
            List<List<InlineKeyboardButton>> rows = new ArrayList<>();
            rows.add(List.of(keyboardFactory.callback("🪙 Оплатить EXC", "m:exc"), keyboardFactory.url("🎮 Копить EXC", egcUrl())));
            rows.add(List.of(keyboardFactory.callback("⭐ Тарифы", "m:tariffs")));
            rows.add(remindOffRow());
            sendFollowUp(uid, "👋 <b>Вернуть VPN можно без денег</b>\nНеделя стоит " + formatExc(Tariff.W1.getExcOnlyPrice())
                    + " EXC, а зарабатываются они в игровых квестах EGC.\n\nНе хочешь ждать? Неделя за " + Tariff.W1.getStars() + " ⭐.", rows);
        }
    }

    /** 4. Сутки назад открывал тарифы и не купил (один раз за всё время). */
    private void followUpTariffsViewed() {
        LocalDateTime now = LocalDateTime.now();
        for (ru.gamebot.platform.domain.model.Vpn2User u : userRepository.findByTariffNudgedAtIsNullAndRemindOffFalseAndTariffsViewedAtBetween(now.minusHours(48), now.minusHours(24))) {
            Long uid = u.getTelegramId();
            boolean paid = !paymentRepository.findTop5ByTelegramIdOrderByCreatedAtDesc(uid).isEmpty();
            boolean paidKey = accountRepository.findByTelegramId(uid)
                    .map(a -> !Vpn2Account.PLAN_TRIAL.equals(a.getPlanType()) && vpn.isRunning(a)).orElse(false);
            if (paid || paidKey || !freeForFollowUp(uid)) {
                continue;
            }
            userRepository.markTariffNudged(uid, now);
            List<List<InlineKeyboardButton>> rows = new ArrayList<>();
            rows.add(List.of(keyboardFactory.url("🎮 Копить EXC", egcUrl()), keyboardFactory.callback("💳 Тарифы", "m:tariffs")));
            rows.add(List.of(keyboardFactory.url("💬 Написать нам", supportLink(uid, "VPN-бот → тарифы", "вопрос по оплате VPN"))));
            rows.add(remindOffRow());
            sendFollowUp(uid, "🤔 <b>Платить деньгами не обязательно</b>\nИграй в EGC и копи EXC: за " + formatExc(Tariff.W1.getExcOnlyPrice())
                    + " бери неделю VPN без денег.\n\nБерёшь от месяца за звёзды? Те же " + formatExc(Vpn2Service.EXC_DISCOUNT) + " EXC дадут скидку около 50 ₽.", rows);
        }
    }

    /** 5. Платный ключ заканчивается сегодня (или ночью до 10:00 по Москве). Это сервисное напоминание: «Не напоминать» и суточный лимит его не гасят. */
    private void followUpLastDay() {
        LocalDateTime now = LocalDateTime.now();
        java.time.ZonedDateTime msk = java.time.ZonedDateTime.now(MOSCOW);
        long minutesLeft = java.time.Duration.between(msk, msk.toLocalDate().plusDays(1).atTime(10, 0).atZone(MOSCOW)).toMinutes();
        for (Vpn2Account a : accountRepository.findByPlanTypeAndStatusAndExpiresAtBetween(
                Vpn2Account.PLAN_PAID, Vpn2Account.STATUS_ACTIVE, now, now.plusMinutes(minutesLeft))) {
            if (a.getExpiresAt().equals(a.getLastDayNotifiedFor())) {
                continue;
            }
            a.setLastDayNotifiedFor(a.getExpiresAt());
            accountRepository.save(a);
            List<List<InlineKeyboardButton>> rows = new ArrayList<>();
            if (vpn.isIsolated()) {
                rows.add(List.of(keyboardFactory.callback("💳 Продлить", "m:tariffs")));
                sendFollowUp(a.getTelegramId(), "⏳ <b>Сегодня последний день VPN</b>\nПродли, чтобы не было пауз.", rows);
            } else {
                rows.add(List.of(keyboardFactory.callback("💳 Продлить", "m:tariffs"), keyboardFactory.callback("🪙 Оплатить EXC", "m:exc")));
                sendFollowUp(a.getTelegramId(), "⏳ <b>Сегодня последний день VPN</b>\nПродли, чтобы не было пауз.\n\n"
                        + "Есть EXC из игр? Оплати ими или получи скидку.", rows);
            }
        }
    }

    private void disableFollowUps(Long uid, Integer oldMsgId) {
        userRepository.disableReminders(uid);
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        rows.add(List.of(keyboardFactory.callback("⬅️ Меню", "m:main")));
        show(uid, oldMsgId, "🔕 Хорошо, предложениями больше не беспокоим. О конце срока твоего ключа напомним, как и раньше.", rows);
    }

    // ---------------------------------------------------------------- другие способы оплаты

    /** Маршрутизация кнопок способов оплаты; true - кнопка обработана здесь. */
    private boolean handlePayCallback(Long uid, User from, Integer oldMsgId, String data) {
        if (data.equals("m:pay")) {
            showPayMethods(uid, oldMsgId);
        } else if (data.startsWith("m:st:")) {
            showDiscountChoice(uid, oldMsgId, data.substring("m:st:".length()));
        } else if (data.startsWith("m:sd:")) {
            showDiscountConfirm(uid, oldMsgId, data.substring("m:sd:".length()));
        } else if (data.startsWith("m:soon:")) {
            showMethodSoon(uid, oldMsgId, data.substring("m:soon:".length()));
        } else if (data.equals("m:exc")) {
            showExcPay(uid, oldMsgId);
        } else if (data.startsWith("m:excok:")) {
            confirmExcPay(uid, oldMsgId, data.substring("m:excok:".length()));
        } else if (data.startsWith("m:excgo:")) {
            payWithExc(uid, from, oldMsgId, data.substring("m:excgo:".length()));
        } else if (data.equals("m:card")) {
            showCardPay(uid, oldMsgId);
        } else if (data.startsWith("m:cardt:")) {
            startCardPayment(uid, oldMsgId, data.substring("m:cardt:".length()));
        } else if (data.equals("m:cardcancel")) {
            cancelCardPayment(uid, oldMsgId);
        } else if (data.equals("m:crypto")) {
            showCryptoPay(uid, oldMsgId);
        } else if (data.startsWith("m:cryt:")) {
            startCryptoPayment(uid, oldMsgId, data.substring("m:cryt:".length()));
        } else if (data.startsWith("m:cryc:")) {
            checkCryptoPayment(uid, oldMsgId, data.substring("m:cryc:".length()));
        } else {
            return false;
        }
        return true;
    }

    /** Есть ли хоть один способ оплаты кроме Stars, который реально включён (EXC, перевод по реквизитам, CryptoBot). Недоделанные способы игроку не показываем вовсе. */
    private boolean hasExtraPayMethods() {
        return vpn.isExcPayEnabled() || vpn.isCardPayEnabled() || vpn.isCryptoPayEnabled();
    }

    /** «Другие способы оплаты»: Stars всегда; EXC, карта/СБП и крипта - только те, что включены (остальные скрыты до запуска). */
    private void showPayMethods(Long uid, Integer oldMsgId) {
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        rows.add(List.of(keyboardFactory.callback("⭐ Звёзды Telegram", "m:tariffs")));
        if (vpn.isExcPayEnabled()) {
            rows.add(List.of(keyboardFactory.callback("🪙 Оплатить EXC", "m:exc")));
        }
        if (vpn.isCardPayEnabled()) {
            rows.add(List.of(keyboardFactory.callback("🏦 Карта / СБП (рубли)", "m:card")));
        }
        if (vpn.isCryptoPayEnabled()) {
            rows.add(List.of(keyboardFactory.callback("₿ Крипта (TON, USDT)", "m:crypto")));
        }
        rows.add(List.of(keyboardFactory.callback("⬅️ Тарифы", "m:tariffs"), keyboardFactory.callback("🏠 Меню", "m:main")));
        show(uid, oldMsgId, "💳 <b>Способы оплаты</b>\n\nВыбери, как удобнее заплатить. Ключ приходит сюда сразу после оплаты, а при переводе по реквизитам после проверки перевода.", rows);
    }

    private void showMethodSoon(Long uid, Integer oldMsgId, String method) {
        StringBuilder sb = new StringBuilder();
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        switch (method) {
            case "exc" -> {
                sb.append("🪙 <b>Оплата EXC</b>\n\nСкоро откроется: можно будет оплатить тариф целиком монетами EXC, без звёзд и карты.\n\nПланируемые цены:\n");
                for (Tariff t : Tariff.values()) {
                    sb.append("• ").append(t.getTitle()).append(": ").append(formatExc(t.getExcOnlyPrice())).append(" EXC\n");
                }
                sb.append("\nКопи EXC за игры и задания в EGC.");
                rows.add(List.of(keyboardFactory.url("🎮 Копить EXC", egcUrl())));
            }
            case "card" -> sb.append("🏦 <b>Карта / СБП</b>\n\nОплата рублями переводом скоро откроется.");
            case "crypto" -> sb.append("₿ <b>Крипта</b>\n\nОплата в TON и USDT через CryptoBot скоро откроется.");
            default -> sb.append("Этот способ оплаты скоро откроется.");
        }
        if (!"exc".equals(method)) {
            sb.append("\n\nПока можно оплатить звёздами Telegram.");
        }
        rows.add(List.of(keyboardFactory.callback("⬅️ Способы оплаты", "m:pay"), keyboardFactory.callback("⭐ Звёзды", "m:tariffs")));
        show(uid, oldMsgId, sb.toString(), rows);
    }

    // ---- EXC целиком

    private void showExcPay(Long uid, Integer oldMsgId) {
        if (!vpn.isExcPayEnabled()) {
            showMethodSoon(uid, oldMsgId, "exc");
            return;
        }
        long coins = excBalance(uid);
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        StringBuilder sb = new StringBuilder("🪙 <b>Оплата EXC</b>\n\n");
        if (coins < 0) {
            sb.append("Для оплаты EXC нужен профиль в игровом боте EGC: там копятся монеты за игры и задания.");
            rows.add(List.of(keyboardFactory.url("🎮 Открыть EGC", egcUrl())));
        } else {
            sb.append("Твой баланс: <b>").append(formatExc(coins)).append(" EXC</b>\nВыбери срок:");
            for (Tariff t : Tariff.values()) {
                boolean enough = coins >= t.getExcOnlyPrice();
                rows.add(List.of(keyboardFactory.callback((enough ? "🪙 " : "🔒 ") + t.getTitle() + ": " + formatExc(t.getExcOnlyPrice()) + " EXC",
                        enough ? "m:excok:" + t.getKey() : "m:noop")));
            }
            rows.add(List.of(keyboardFactory.url("🎮 Копить EXC", egcUrl())));
        }
        rows.add(List.of(keyboardFactory.callback("⬅️ Способы оплаты", "m:pay")));
        show(uid, oldMsgId, sb.toString(), rows);
    }

    private void confirmExcPay(Long uid, Integer oldMsgId, String key) {
        Optional<Tariff> tariff = Tariff.byKey(key);
        if (!vpn.isExcPayEnabled() || tariff.isEmpty()) {
            showPayMethods(uid, oldMsgId);
            return;
        }
        Tariff t = tariff.get();
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        rows.add(List.of(keyboardFactory.callback("✅ Оплатить", "m:excgo:" + t.getKey()), keyboardFactory.callback("Отмена", "m:exc")));
        show(uid, oldMsgId, "🪙 <b>Подтверди оплату</b>\n\n" + t.getTitle() + ": списать <b>" + formatExc(t.getExcOnlyPrice()) + " EXC</b>. Ключ заработает сразу.", rows);
    }

    /** Оплата тарифа целиком за EXC: сначала списываем (под блокировкой строки игрока), затем выдаём ключ; если выдача не удалась - возвращаем EXC и зовём админов. Повторный тап блокируется. */
    private void payWithExc(Long uid, User from, Integer oldMsgId, String key) {
        Optional<Tariff> tariff = Tariff.byKey(key);
        if (!vpn.isExcPayEnabled() || tariff.isEmpty()) {
            showPayMethods(uid, oldMsgId);
            return;
        }
        if (!excPayInProgress.add(uid)) {
            return;
        }
        Tariff t = tariff.get();
        long price = t.getExcOnlyPrice();
        try {
            Optional<AppUser> appUser = userService.findByTelegramId(uid);
            if (appUser.isEmpty()) {
                showExcPay(uid, oldMsgId);
                return;
            }
            AppUser u = appUser.get();
            String profileBlock = ru.gamebot.platform.service.RewardService.spendProfileBlock(u);
            if (profileBlock != null) {
                List<List<InlineKeyboardButton>> blockRows = new ArrayList<>();
                blockRows.add(List.of(keyboardFactory.url("🎮 Открыть EGC", egcUrl())));
                blockRows.add(List.of(keyboardFactory.callback("⬅️ Способы оплаты", "m:pay")));
                show(uid, oldMsgId, "🔒 " + escape(profileBlock), blockRows);
                return;
            }
            excTransactionService.refreshCoins(u);
            if (u.getCoins() < price) {
                showExcPay(uid, oldMsgId);
                return;
            }
            excTransactionService.creditExc(u, -price, ExcTransactionService.SHOP_BUY, "EGC VPN (бот): оплата EXC, " + t.getTitle());
            Vpn2Account account;
            String ref = "exc:" + uid + ":" + System.currentTimeMillis();
            try {
                account = vpn.activatePaid(uid, t, ref);
            } catch (VpnException e) {
                excTransactionService.creditExc(u, price, ExcTransactionService.SHOP_REFUND, "EGC VPN (бот): возврат EXC, ключ не выдан");
                alertAdmins("🚨 <b>VPN-бот: оплата EXC не удалась</b>\nИгрок <code>" + uid + "</code>, " + escape(t.getTitle()) + ": ключ не выдан, EXC (" + formatExc(price) + ") возвращены.");
                List<List<InlineKeyboardButton>> rows = new ArrayList<>();
                rows.add(List.of(keyboardFactory.callback("⬅️ Способы оплаты", "m:pay")));
                show(uid, oldMsgId, "⚠️ Не получилось выдать ключ. EXC возвращены на баланс, попробуй через несколько минут.", rows);
                return;
            }
            finishAltPurchase(uid, from == null ? null : from.getFirstName(), t, account, "EXC", 0, price, ref, " (" + formatExc(price) + " EXC)");
        } catch (Exception e) {
            log.error("VPN bot: EXC payment failed, user {}", uid, e);
            alertAdmins("🚨 <b>VPN-бот: сбой оплаты EXC</b>\nИгрок <code>" + uid + "</code>, " + escape(t.getTitle()) + ". Проверьте баланс EXC и ключ вручную.\n" + escape(String.valueOf(e.getMessage())));
            sendHtml(uid, "⚠️ Что-то пошло не так при оплате. Мы уже знаем и всё проверим, напиши в поддержку, если ключ не пришёл: /paysupport.", null);
        } finally {
            excPayInProgress.remove(uid);
        }
    }

    /** Общий финал для способов оплаты кроме Stars (EXC, перевод, крипта): журнал, рефералка, уведомление админам, экран ключа. Ключ уже выдан. */
    private void finishAltPurchase(Long uid, String firstName, Tariff tariff, Vpn2Account account, String method, int rubAmount, long excSpent, String ref, String amountNote) {
        try {
            vpn.recordPayment(uid, tariff, 0, excSpent, ref, method, rubAmount);
        } catch (Exception e) {
            log.error("VPN bot: failed to record {} payment {}", method, ref, e); // журнал вторичен: ключ уже выдан
        }
        String bonusNote = "";
        Vpn2Account shown = account;
        try {
            Long referrer = vpn.isIsolated() ? null : vpn.rewardReferral(uid);
            if (referrer != null) {
                bonusNote = "\n🎁 За приглашение тебе начислено +" + Vpn2Service.REFERRAL_BONUS_DAYS + " дней.";
                sendHtml(referrer, "🎁 <b>Твой друг оформил VPN</b>\n\nТебе начислено +" + Vpn2Service.REFERRAL_BONUS_DAYS + " дней к твоему ключу.", null);
                shown = vpn.find(uid).orElse(account);
            }
        } catch (Exception e) {
            log.error("VPN bot: referral reward failed for buyer {}", uid, e);
        }
        alertAdmins("🔐 <b>Покупка в VPN-боте (" + escape(method) + ")</b>: " + escape(firstName == null ? "" : firstName) + " (<code>" + uid + "</code>), "
                + escape(tariff.getTitle()) + escape(amountNote));
        showKey(uid, null, shown, "✅ <b>Оплачено!</b> VPN работает до " + DATE_TIME.format(shown.getExpiresAt()) + bonusNote);
    }

    // ---- перевод рублями (карта / СБП по реквизитам), подтверждает админ

    private void showCardPay(Long uid, Integer oldMsgId) {
        if (!vpn.isCardPayEnabled()) {
            showMethodSoon(uid, oldMsgId, "card");
            return;
        }
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        for (Tariff t : Tariff.values()) {
            rows.add(List.of(keyboardFactory.callback("🏦 " + t.getTitle() + ": " + t.getPriceRub() + " ₽", "m:cardt:" + t.getKey())));
        }
        rows.add(List.of(keyboardFactory.callback("⬅️ Способы оплаты", "m:pay")));
        if (vpn.isCardManagerMode()) {
            show(uid, oldMsgId, "🏦 <b>Оплата рублями (карта / СБП)</b>\n\nРеквизиты тебе пришлёт менеджер лично. Выбери срок:", rows);
            return;
        }
        show(uid, oldMsgId, "🏦 <b>Перевод рублями (карта / СБП)</b>\n\nВыбери срок, мы покажем реквизиты. После перевода пришли чек, и ключ придёт после проверки.", rows);
    }

    /** Ссылка «Поддержка» с готовым текстом (09.11.2026): менеджер видит, что человек пришёл из VPN-бота, с какого экрана, что ему нужно и какой у него ключ. */
    private String supportLink(Long uid, String where, String need) {
        return ru.gamebot.platform.service.ManagerMessage.link(appProperties.getSupportUsername(), vpnManagerText(uid, "Вопрос по EGC VPN", where, need, null));
    }

    /** Текст менеджеру в общем виде ManagerMessage: заголовок, откуда, что нужно, заказ и ключ (план, статус, срок), игрок (ник, ID, баланс EXC, если он есть в EGC). */
    private String vpnManagerText(Long uid, String headline, String where, String need, String facts) {
        return vpnManagerText(uid, headline, where, need, facts, null);
    }

    private String vpnManagerText(Long uid, String headline, String where, String need, String facts, String requestLink) {
        String keyFacts = vpn.find(uid)
                .map(a -> "Ключ: " + a.getPlanType() + ", " + a.getStatus() + (a.getExpiresAt() != null ? ", до " + a.getExpiresAt().format(DateTimeFormatter.ofPattern("dd.MM.yyyy")) : ""))
                .orElse(null);
        String allFacts = (facts == null || facts.isBlank()) ? keyFacts : (keyFacts == null ? facts : facts + "\n" + keyFacts);
        AppUser u = userService.findByTelegramId(uid).orElse(null);
        return u != null
                ? ru.gamebot.platform.service.ManagerMessage.build(u, headline, where, need, allFacts, requestLink)
                : ru.gamebot.platform.service.ManagerMessage.buildForId(uid, null, headline, where, need, allFacts, requestLink);
    }

    private String cardManagerUsername() {
        return vpn.getManagerUsername().isBlank() ? appProperties.getSupportUsername() : vpn.getManagerUsername();
    }

    /** Экран оплаты рублями через менеджера: четыре шага и кнопка «Написать менеджеру» с готовым текстом. */
    private void showCardManagerScreen(Long uid, Integer oldMsgId, Tariff t, Long paymentId) {
        String manager = cardManagerUsername();
        // Ссылка в сообщении ведёт менеджера в этот бот на карточку платежа (/start pay_<id>, см. openManualPaymentCard)
        String payLink = paymentId == null ? null : "https://t.me/" + vpn.getBotUsername() + "?start=pay_" + paymentId;
        String text = vpnManagerText(uid, "Хочу оплатить VPN на " + t.getTitle().toLowerCase() + " переводом", "VPN-бот → Оплата рублями (перевод)",
                "пришлите реквизиты (карта или СБП)", "Заказ: " + t.getTitle() + ", " + t.getPriceRub() + " ₽", payLink);
        String encoded = URLEncoder.encode(text, StandardCharsets.UTF_8).replace("+", "%20");
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        rows.add(List.of(keyboardFactory.url("💬 Написать менеджеру", "https://t.me/" + manager + "?text=" + encoded)));
        rows.add(List.of(keyboardFactory.callback("❌ Отмена", "m:cardcancel")));
        show(uid, oldMsgId, "🏦 <b>Оплата рублями: " + escape(t.getTitle()) + ", " + t.getPriceRub() + " ₽</b>\n\n"
                + "1️⃣ Нажми «Написать менеджеру», сообщение уже готово, останется отправить.\n"
                + "2️⃣ Менеджер пришлёт реквизиты (карта или СБП).\n"
                + "3️⃣ Переведи и отправь менеджеру чек.\n"
                + "4️⃣ Ключ придёт сюда, в этот бот, обычно в течение нескольких часов.\n\n"
                + "⚠️ Реквизиты присылает только менеджер @" + escape(manager) + ". Если пишет кто-то другой, не переводи.", rows);
    }

    /** Заявка на оплату через менеджера: одна открытая на игрока (до 24 часов), админам уходит уведомление с кнопками подтверждения. */
    private void startCardManagerPayment(Long uid, Integer oldMsgId, Tariff t) {
        Optional<Vpn2ManualPayment> open = manualPaymentRepository.findFirstByTelegramIdAndStatusOrderByCreatedAtDesc(uid, Vpn2ManualPayment.STATUS_PENDING);
        if (open.isPresent()) {
            Vpn2ManualPayment old = open.get();
            if (old.getCreatedAt() != null && old.getCreatedAt().isAfter(LocalDateTime.now().minusHours(24))) {
                showCardManagerScreen(uid, oldMsgId, Tariff.byKey(old.getTariff()).orElse(t), old.getId());
                return;
            }
            old.setStatus(Vpn2ManualPayment.STATUS_REJECTED);
            old.setDecidedAt(LocalDateTime.now());
            manualPaymentRepository.save(old);
        }
        Vpn2ManualPayment m = new Vpn2ManualPayment();
        m.setTelegramId(uid);
        m.setTariff(t.getKey());
        m.setAmountRub(t.getPriceRub());
        m.setCreatedAt(LocalDateTime.now());
        m.setStatus(Vpn2ManualPayment.STATUS_PENDING);
        m = manualPaymentRepository.save(m);
        showCardManagerScreen(uid, oldMsgId, t, m.getId());
        List<List<InlineKeyboardButton>> adminRows = new ArrayList<>();
        adminRows.add(List.of(keyboardFactory.callback("✅ Подтвердить оплату", "adm:cok:" + m.getId()), keyboardFactory.callback("❌ Отклонить", "adm:cno:" + m.getId())));
        String note = "🏦 <b>Оплата рублями #" + m.getId() + "</b>\nИгрок <a href=\"tg://user?id=" + uid + "\">" + uid + "</a>, " + escape(t.getTitle()) + ", <b>" + t.getPriceRub()
                + " ₽</b>. Ему предложено написать менеджеру @" + escape(cardManagerUsername()) + ". Пришлите реквизиты, а когда деньги придут, нажмите «Подтвердить»: ключ уйдёт игроку сам.";
        for (Long adminId : adminService.allAdminIds()) {
            try {
                sendHtml(adminId, note, adminRows);
            } catch (Exception e) {
                log.warn("VPN bot: failed to notify admin {} about manager payment", adminId, e);
            }
        }
    }

    /** Карточка перевода по ссылке /start pay_<id> (для админов): кто, тариф, сумма, статус и кнопки подтверждения. */
    private void openManualPaymentCard(Long adminId, String idText) {
        Optional<Vpn2ManualPayment> found;
        try {
            found = manualPaymentRepository.findById(Long.parseLong(idText));
        } catch (NumberFormatException e) {
            found = Optional.empty();
        }
        if (found.isEmpty()) {
            sendHtml(adminId, "Платёж не найден.", null);
            return;
        }
        Vpn2ManualPayment m = found.get();
        boolean open = Vpn2ManualPayment.STATUS_PENDING.equals(m.getStatus());
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        if (open) {
            rows.add(List.of(keyboardFactory.callback("✅ Подтвердить оплату", "adm:cok:" + m.getId()), keyboardFactory.callback("❌ Отклонить", "adm:cno:" + m.getId())));
        }
        sendHtml(adminId, "🏦 <b>Оплата рублями #" + m.getId() + "</b>\nИгрок <a href=\"tg://user?id=" + m.getTelegramId() + "\">" + m.getTelegramId() + "</a>, тариф "
                + escape(String.valueOf(m.getTariff())) + ", <b>" + m.getAmountRub() + " ₽</b>\nСтатус: <b>" + escape(String.valueOf(m.getStatus()))
                + "</b>" + (open ? "" : " (уже обработан)"), rows.isEmpty() ? null : rows);
    }

    private void startCardPayment(Long uid, Integer oldMsgId, String key) {
        Optional<Tariff> tariff = Tariff.byKey(key);
        if (!vpn.isCardPayEnabled() || tariff.isEmpty()) {
            showPayMethods(uid, oldMsgId);
            return;
        }
        if (vpn.isCardManagerMode()) {
            startCardManagerPayment(uid, oldMsgId, tariff.get());
            return;
        }
        if (manualPaymentRepository.findFirstByTelegramIdAndStatusOrderByCreatedAtDesc(uid, Vpn2ManualPayment.STATUS_PENDING).isPresent()) {
            List<List<InlineKeyboardButton>> rows = new ArrayList<>();
            rows.add(List.of(keyboardFactory.url("🆘 Поддержка", supportLink(uid, "VPN-бот → Оплата переводом (предыдущий перевод проверяется)", "мой предыдущий перевод ещё проверяется, подскажите статус"))));
            rows.add(List.of(keyboardFactory.callback("⬅️ Меню", "m:main")));
            show(uid, oldMsgId, "⏳ Твой предыдущий перевод ещё проверяется. Дождись ответа или напиши в поддержку.", rows);
            return;
        }
        manualPaymentRepository.findFirstByTelegramIdAndStatusOrderByCreatedAtDesc(uid, Vpn2ManualPayment.STATUS_AWAITING_PROOF).ifPresent(old -> {
            old.setStatus(Vpn2ManualPayment.STATUS_REJECTED);
            old.setDecidedAt(LocalDateTime.now());
            manualPaymentRepository.save(old);
        });
        Tariff t = tariff.get();
        Vpn2ManualPayment m = new Vpn2ManualPayment();
        m.setTelegramId(uid);
        m.setTariff(t.getKey());
        m.setAmountRub(t.getPriceRub());
        m.setCreatedAt(LocalDateTime.now());
        m = manualPaymentRepository.save(m);
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        rows.add(List.of(keyboardFactory.callback("❌ Отмена", "m:cardcancel")));
        show(uid, oldMsgId, "🏦 <b>Оплата " + escape(t.getTitle()) + ": " + t.getPriceRub() + " ₽</b>\n\n"
                + "Переведи <b>" + t.getPriceRub() + " ₽</b> по реквизитам:\n<code>" + escape(vpn.getCardDetails()) + "</code>\n\n"
                + "В комментарии к переводу укажи свой ID: <code>" + uid + "</code>.\n\n"
                + "После перевода пришли сюда <b>скриншот или файл чека</b> одним сообщением. Мы проверим перевод и пришлём ключ (обычно в течение нескольких часов).", rows);
    }

    private void cancelCardPayment(Long uid, Integer oldMsgId) {
        if (vpn.isCardManagerMode()) {
            manualPaymentRepository.findFirstByTelegramIdAndStatusOrderByCreatedAtDesc(uid, Vpn2ManualPayment.STATUS_PENDING).ifPresent(m -> {
                m.setStatus(Vpn2ManualPayment.STATUS_REJECTED);
                m.setDecidedAt(LocalDateTime.now());
                manualPaymentRepository.save(m);
            });
        }
        manualPaymentRepository.findFirstByTelegramIdAndStatusOrderByCreatedAtDesc(uid, Vpn2ManualPayment.STATUS_AWAITING_PROOF).ifPresent(m -> {
            m.setStatus(Vpn2ManualPayment.STATUS_REJECTED);
            m.setDecidedAt(LocalDateTime.now());
            manualPaymentRepository.save(m);
        });
        showPayMethods(uid, oldMsgId);
    }

    /** Фото или файл от игрока: если ждём чек, прикрепляем к заявке и отправляем админам с кнопками подтверждения. Вне ожидания чека молчим. */
    private void handleProof(Long uid, Message message) {
        Optional<Vpn2ManualPayment> found = manualPaymentRepository.findFirstByTelegramIdAndStatusOrderByCreatedAtDesc(uid, Vpn2ManualPayment.STATUS_AWAITING_PROOF);
        if (found.isEmpty()) {
            return;
        }
        Vpn2ManualPayment m = found.get();
        boolean isPhoto = message.hasPhoto() && !message.getPhoto().isEmpty();
        String fileId = isPhoto ? message.getPhoto().get(message.getPhoto().size() - 1).getFileId()
                : message.getDocument() != null ? message.getDocument().getFileId() : null;
        if (fileId == null) {
            return;
        }
        m.setProofFileId(fileId);
        m.setProofIsPhoto(isPhoto);
        m.setStatus(Vpn2ManualPayment.STATUS_PENDING);
        manualPaymentRepository.save(m);
        List<List<InlineKeyboardButton>> userRows = new ArrayList<>();
        userRows.add(List.of(keyboardFactory.callback("⬅️ Меню", "m:main")));
        sendHtml(uid, "✅ <b>Чек получен.</b> Проверим перевод и пришлём ключ сюда. Обычно это занимает несколько часов.", userRows);
        String caption = "🏦 <b>Оплата переводом</b> #" + m.getId() + "\nИгрок <a href=\"tg://user?id=" + uid + "\">" + uid + "</a>, тариф " + escape(m.getTariff())
                + ", сумма <b>" + m.getAmountRub() + " ₽</b>.\nПроверьте поступление и подтвердите.";
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        rows.add(List.of(keyboardFactory.callback("✅ Подтвердить", "adm:cok:" + m.getId()), keyboardFactory.callback("❌ Отклонить", "adm:cno:" + m.getId())));
        for (Long adminId : adminService.allAdminIds()) {
            try {
                if (isPhoto) {
                    SendPhoto photo = new SendPhoto();
                    photo.setChatId(adminId.toString());
                    photo.setPhoto(new InputFile(fileId));
                    photo.setCaption(caption);
                    photo.setParseMode("HTML");
                    photo.setReplyMarkup(keyboardFactory.rowsLayout(rows));
                    execute(photo);
                } else {
                    org.telegram.telegrambots.meta.api.methods.send.SendDocument doc = new org.telegram.telegrambots.meta.api.methods.send.SendDocument();
                    doc.setChatId(adminId.toString());
                    doc.setDocument(new InputFile(fileId));
                    doc.setCaption(caption);
                    doc.setParseMode("HTML");
                    doc.setReplyMarkup(keyboardFactory.rowsLayout(rows));
                    execute(doc);
                }
            } catch (TelegramApiException e) {
                log.warn("VPN bot: failed to send proof to admin {}", adminId, e);
            }
        }
        alertAdmins("🏦 <b>Новая оплата переводом</b> #" + m.getId() + " от <code>" + uid + "</code>, " + m.getAmountRub() + " ₽. Подтвердите в VPN-боте (чек отправлен туда).");
    }

    /** Подтверждение или отклонение перевода админом (кнопки под чеком). */
    private void handleCardDecision(Long adminId, Integer oldMsgId, String action, String idText) {
        Optional<Vpn2ManualPayment> found = manualPaymentRepository.findById(Long.parseLong(idText));
        if (found.isEmpty() || !Vpn2ManualPayment.STATUS_PENDING.equals(found.get().getStatus())) {
            show(adminId, oldMsgId, "Эта заявка не найдена или уже обработана.", null);
            return;
        }
        Vpn2ManualPayment m = found.get();
        Optional<Tariff> tariff = Tariff.byKey(m.getTariff());
        if ("cno".equals(action) || tariff.isEmpty()) {
            m.setStatus(Vpn2ManualPayment.STATUS_REJECTED);
            m.setDecidedAt(LocalDateTime.now());
            manualPaymentRepository.save(m);
            show(adminId, oldMsgId, "❌ Заявка #" + m.getId() + " отклонена.", null);
            sendHtml(m.getTelegramId(), "❌ <b>Перевод не подтверждён</b>\n\nНе нашли поступление. Если оплата была, напиши в поддержку: /paysupport.", null);
            return;
        }
        Vpn2Account account;
        String ref = "card:" + m.getId();
        try {
            account = vpn.activatePaid(m.getTelegramId(), tariff.get(), ref);
        } catch (VpnException e) {
            show(adminId, oldMsgId, "⚠️ Не удалось выдать ключ (" + escape(e.getCode()) + "). Заявка #" + m.getId() + " осталась на проверке, попробуйте позже.", null);
            return;
        }
        m.setStatus(Vpn2ManualPayment.STATUS_APPROVED);
        m.setDecidedAt(LocalDateTime.now());
        manualPaymentRepository.save(m);
        show(adminId, oldMsgId, "✅ Заявка #" + m.getId() + " подтверждена, ключ выдан игроку <code>" + m.getTelegramId() + "</code>.", null);
        finishAltPurchase(m.getTelegramId(), null, tariff.get(), account, "CARD", m.getAmountRub(), 0, ref, ", " + m.getAmountRub() + " ₽");
    }

    // ---- крипта (CryptoBot)

    private void showCryptoPay(Long uid, Integer oldMsgId) {
        if (!vpn.isCryptoPayEnabled()) {
            showMethodSoon(uid, oldMsgId, "crypto");
            return;
        }
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        for (Tariff t : Tariff.values()) {
            rows.add(List.of(keyboardFactory.callback("₿ " + t.getTitle() + ": " + t.getPriceRub() + " ₽", "m:cryt:" + t.getKey())));
        }
        rows.add(List.of(keyboardFactory.callback("⬅️ Способы оплаты", "m:pay")));
        show(uid, oldMsgId, "₿ <b>Оплата криптой</b>\n\nВыбери срок: мы выставим счёт в @CryptoBot, оплатить можно TON или USDT. Сумма пересчитывается из рублей по курсу.", rows);
    }

    private void startCryptoPayment(Long uid, Integer oldMsgId, String key) {
        Optional<Tariff> tariff = Tariff.byKey(key);
        if (!vpn.isCryptoPayEnabled() || tariff.isEmpty()) {
            showPayMethods(uid, oldMsgId);
            return;
        }
        Tariff t = tariff.get();
        try {
            CryptoPayClient.Invoice invoice = cryptoPay.createInvoice(t.getPriceRub(), "EGC VPN: " + t.getTitle(), "vpn2:" + uid + ":" + t.getKey(), 3600);
            if (invoice.invoiceId() == 0 || invoice.payUrl().isBlank()) {
                throw new IllegalStateException("пустой ответ Crypto Pay");
            }
            Vpn2CryptoInvoice row = new Vpn2CryptoInvoice();
            row.setTelegramId(uid);
            row.setTariff(t.getKey());
            row.setAmountRub(t.getPriceRub());
            row.setCryptoInvoiceId(invoice.invoiceId());
            row.setPayUrl(invoice.payUrl());
            row.setCreatedAt(LocalDateTime.now());
            row = cryptoInvoiceRepository.save(row);
            List<List<InlineKeyboardButton>> rows = new ArrayList<>();
            rows.add(List.of(keyboardFactory.url("₿ Оплатить в CryptoBot", invoice.payUrl())));
            rows.add(List.of(keyboardFactory.callback("🔄 Проверить оплату", "m:cryc:" + row.getId())));
            rows.add(List.of(keyboardFactory.callback("⬅️ Способы оплаты", "m:pay")));
            show(uid, oldMsgId, "₿ <b>Счёт на " + escape(t.getTitle()) + ": " + t.getPriceRub() + " ₽</b>\n\nОплати его в @CryptoBot (TON или USDT) в течение часа. "
                    + "После оплаты ключ придёт сюда сам, обычно за 1-2 минуты.", rows);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.error("VPN bot: crypto invoice failed for {}", uid, e);
            alertAdmins("🚨 <b>VPN-бот: не удалось создать крипто-счёт</b> для <code>" + uid + "</code>: " + escape(String.valueOf(e.getMessage())));
            List<List<InlineKeyboardButton>> rows = new ArrayList<>();
            rows.add(List.of(keyboardFactory.callback("⬅️ Способы оплаты", "m:pay")));
            show(uid, oldMsgId, "⚠️ Не получилось выставить счёт. Попробуй через несколько минут или выбери другой способ оплаты.", rows);
        }
    }

    private void checkCryptoPayment(Long uid, Integer oldMsgId, String idText) {
        try {
            Optional<Vpn2CryptoInvoice> found = cryptoInvoiceRepository.findById(Long.parseLong(idText));
            if (found.isEmpty() || !uid.equals(found.get().getTelegramId())) {
                return;
            }
            Vpn2CryptoInvoice inv = found.get();
            if (Vpn2CryptoInvoice.STATUS_PENDING.equals(inv.getStatus())) {
                processCryptoInvoices(List.of(inv));
                inv = cryptoInvoiceRepository.findById(inv.getId()).orElse(inv);
            }
            if (Vpn2CryptoInvoice.STATUS_PAID.equals(inv.getStatus())) {
                return; // ключ уже отправлен processCryptoInvoices
            }
            List<List<InlineKeyboardButton>> rows = new ArrayList<>();
            if (Vpn2CryptoInvoice.STATUS_PENDING.equals(inv.getStatus())) {
                rows.add(List.of(keyboardFactory.url("₿ Оплатить в CryptoBot", inv.getPayUrl())));
                rows.add(List.of(keyboardFactory.callback("🔄 Проверить ещё раз", "m:cryc:" + inv.getId())));
                show(uid, oldMsgId, "⏳ Оплата пока не найдена. После оплаты это занимает до пары минут, нажми «Проверить ещё раз».", rows);
            } else {
                rows.add(List.of(keyboardFactory.callback("₿ Выставить новый счёт", "m:crypto")));
                show(uid, oldMsgId, "⌛ Счёт истёк. Если оплата всё же была, напиши в поддержку: /paysupport. Иначе выставь новый.", rows);
            }
        } catch (NumberFormatException e) {
            log.debug("VPN bot: bad crypto check callback {}", idText);
        }
    }

    /** Раз в минуту: неоплаченные крипто-счета последних 3 часов. Оплата найдена - ключ выдаётся и отправляется сам. */
    @Scheduled(initialDelay = 2 * 60_000L, fixedDelay = 60_000L)
    public void pollCryptoInvoices() {
        if (!registered || !cryptoPay.isConfigured()) {
            return;
        }
        try {
            List<Vpn2CryptoInvoice> pending = cryptoInvoiceRepository.findByStatusAndCreatedAtAfter(Vpn2CryptoInvoice.STATUS_PENDING, LocalDateTime.now().minusHours(3));
            if (!pending.isEmpty()) {
                processCryptoInvoices(pending);
            }
        } catch (Exception e) {
            log.warn("VPN bot crypto poll failed", e);
        }
    }

    private void processCryptoInvoices(List<Vpn2CryptoInvoice> invoices) {
        synchronized (cryptoLock) {
            try {
                Map<Long, String> statuses = cryptoPay.statuses(invoices.stream().map(Vpn2CryptoInvoice::getCryptoInvoiceId).toList());
                for (Vpn2CryptoInvoice inv : invoices) {
                    Vpn2CryptoInvoice fresh = cryptoInvoiceRepository.findById(inv.getId()).orElse(inv);
                    if (!Vpn2CryptoInvoice.STATUS_PENDING.equals(fresh.getStatus())) {
                        continue;
                    }
                    String status = statuses.get(fresh.getCryptoInvoiceId());
                    if ("paid".equals(status)) {
                        completeCryptoPayment(fresh);
                    } else if ("expired".equals(status)) {
                        fresh.setStatus(Vpn2CryptoInvoice.STATUS_EXPIRED);
                        cryptoInvoiceRepository.save(fresh);
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                log.warn("VPN bot: crypto status check failed", e);
            }
        }
    }

    /** Счёт оплачен: сначала отметка PAID (чтобы не выдать дважды), затем ключ. Сбой выдачи - алерт админам и честное сообщение игроку (деньги не теряются). */
    private void completeCryptoPayment(Vpn2CryptoInvoice inv) {
        inv.setStatus(Vpn2CryptoInvoice.STATUS_PAID);
        inv.setPaidAt(LocalDateTime.now());
        cryptoInvoiceRepository.save(inv);
        Long uid = inv.getTelegramId();
        Optional<Tariff> tariff = Tariff.byKey(inv.getTariff());
        String ref = "crypto:" + inv.getCryptoInvoiceId();
        try {
            if (tariff.isEmpty()) {
                throw new IllegalStateException("неизвестный тариф " + inv.getTariff());
            }
            Vpn2Account account = vpn.activatePaid(uid, tariff.get(), ref);
            finishAltPurchase(uid, null, tariff.get(), account, "CRYPTO", inv.getAmountRub(), 0, ref, ", " + inv.getAmountRub() + " ₽");
        } catch (Exception e) {
            log.error("VPN bot: crypto payment grant failed, user {}, invoice {}", uid, inv.getCryptoInvoiceId(), e);
            alertAdmins("🚨 <b>ОПЛАТА КРИПТОЙ в VPN-боте не обработана</b>\nИгрок <code>" + uid + "</code>, тариф <code>" + escape(inv.getTariff()) + "</code>, счёт <code>"
                    + inv.getCryptoInvoiceId() + "</code>. Выдать: <code>/vpn2 " + uid + " " + escape(inv.getTariff().toLowerCase()) + "</code>");
            sendHtml(uid, "💳 <b>Оплата получена</b>\n\nКлюч выдаём вручную, это займёт немного времени. Мы уже знаем и пришлём его сюда.", null);
        }
    }

    // ---------------------------------------------------------------- панель техника и админа

    /** Роль «сотрудник»: админ (видит всё) или техник Влад (только просмотр, без денег, ID замаскированы). */
    private boolean isStaff(Long uid) {
        return isAdmin(uid) || vpn.isTech(uid);
    }

    /** Метка клиента без личных данных: техник видит «vpn_…4567», админ - полную. */
    private String maskLabel(String email, boolean admin) {
        if (admin) {
            return email;
        }
        int us = email.indexOf('_');
        String digits = us >= 0 ? email.substring(us + 1) : email;
        return (us >= 0 ? email.substring(0, us + 1) : "") + "…" + (digits.length() > 4 ? digits.substring(digits.length() - 4) : digits);
    }

    private static String gbText(long bytes) {
        double gb = bytes / (1024.0 * 1024 * 1024);
        return gb >= 100 ? String.format(java.util.Locale.ROOT, "%,.0f", gb).replace(',', ' ') + " ГБ" : String.format(java.util.Locale.ROOT, "%.1f", gb) + " ГБ";
    }

    private void handlePanelCallback(Long uid, Integer oldMsgId, String data) {
        if (!isStaff(uid)) {
            return;
        }
        if (data.startsWith("p:an:") || data.startsWith("p:csv:") || "p:sum".equals(data) || "p:cmds".equals(data)) {
            if (!isAdmin(uid)) {
                return; // аналитика и деньги - только админам, техник видит связку, нагрузку и ключи
            }
            if (data.startsWith("p:an:")) {
                showAnalytics(uid, oldMsgId, data.substring(5));
            } else if (data.startsWith("p:csv:")) {
                sendAnalyticsCsv(uid, data.substring(6));
            } else if ("p:sum".equals(data)) {
                show(uid, oldMsgId, adminSummaryHtml(), panelBackRows("p:sum"));
            } else {
                showAdminCommands(uid, oldMsgId);
            }
            return;
        }
        switch (data) {
            case "p:node" -> showPanelNode(uid, oldMsgId);
            case "p:load" -> showPanelLoad(uid, oldMsgId);
            case "p:keys" -> showPanelKeys(uid, oldMsgId);
            default -> showPanel(uid, oldMsgId);
        }
    }

    private void showPanel(Long uid, Integer oldMsgId) {
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        if (isAdmin(uid)) {
            rows.add(List.of(keyboardFactory.callback("📊 Аналитика", "p:an:7")));
            rows.add(List.of(keyboardFactory.callback("🧾 Сводка и отзывы", "p:sum"), keyboardFactory.callback("⌨️ Команды", "p:cmds")));
        }
        rows.add(List.of(keyboardFactory.callback("📡 Состояние связки", "p:node")));
        rows.add(List.of(keyboardFactory.callback("👥 Нагрузка", "p:load"), keyboardFactory.callback("🔑 Ключи", "p:keys")));
        rows.add(List.of(keyboardFactory.callback("⬅️ Меню", "m:main")));
        show(uid, oldMsgId, "🛠 <b>" + (isAdmin(uid) ? "Админ-панель" : "Панель") + " EGC VPN</b>\n\n" + (isAdmin(uid) ? "Режим администратора: полные ID." : "Режим просмотра: ID замаскированы, оплат нет.")
                + "\nТревоги о связке приходят сюда сами.", rows);
    }

    /** Сводка (то же, что /stats): пользователи, ключи, оплаты по способам, переводы на проверке, отзывы. */
    private String adminSummaryHtml() {
        return vpn.statsHtml() + "\n\n" + vpn.paymentMethodsHtml() + "\nПереводы ждут подтверждения: <b>"
                + manualPaymentRepository.countByStatus(Vpn2ManualPayment.STATUS_PENDING) + "</b>\n\n" + feedbackStatsHtml();
    }

    private static AnalyticsService.Period analyticsPeriod(String key) {
        return switch (key) {
            case "today" -> AnalyticsService.Period.today();
            case "30" -> AnalyticsService.Period.lastDays(30);
            default -> AnalyticsService.Period.lastDays(7);
        };
    }

    /** Аналитика VPN: тот же расчёт, что вкладка «EGC VPN» в игровом боте, со сравнением с предыдущим периодом. */
    private void showAnalytics(Long uid, Integer oldMsgId, String periodKey) {
        String cur = "today".equals(periodKey) || "30".equals(periodKey) ? periodKey : "7";
        List<String> parts = analytics.formatParts(analytics.compute(AnalyticsService.Tab.VPN, analyticsPeriod(cur)), true);
        for (int i = 0; i < parts.size() - 1; i++) {
            sendHtml(uid, parts.get(i), null);
        }
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        rows.add(List.of(
                keyboardFactory.callback(("today".equals(cur) ? "✅ " : "") + "Сегодня", "p:an:today"),
                keyboardFactory.callback(("7".equals(cur) ? "✅ " : "") + "7 дн.", "p:an:7"),
                keyboardFactory.callback(("30".equals(cur) ? "✅ " : "") + "30 дн.", "p:an:30")));
        rows.add(List.of(keyboardFactory.callback("📤 Экспорт CSV", "p:csv:" + cur)));
        rows.add(List.of(keyboardFactory.callback("⬅️ Панель", "p:menu")));
        show(uid, oldMsgId, parts.get(parts.size() - 1), rows);
    }

    private void sendAnalyticsCsv(Long uid, String periodKey) {
        try {
            String csv = analytics.summaryCsv(analytics.compute(AnalyticsService.Tab.VPN, analyticsPeriod(periodKey)));
            org.telegram.telegrambots.meta.api.methods.send.SendDocument doc = new org.telegram.telegrambots.meta.api.methods.send.SendDocument();
            doc.setChatId(uid.toString());
            doc.setDocument(new org.telegram.telegrambots.meta.api.objects.InputFile(
                    new java.io.ByteArrayInputStream(csv.getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                    "egc_vpn_" + periodKey + "_" + java.time.LocalDate.now() + ".csv"));
            doc.setCaption("📤 Аналитика EGC VPN");
            execute(doc);
        } catch (Exception e) {
            log.warn("VPN bot: analytics CSV failed", e);
            sendHtml(uid, "⚠️ Не удалось отправить файл, подробности в логе.", null);
        }
    }

    private void showAdminCommands(Long uid, Integer oldMsgId) {
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        rows.add(List.of(keyboardFactory.callback("⬅️ Панель", "p:menu")));
        show(uid, oldMsgId, "⌨️ <b>Команды админа</b>\n\n"
                + "/admin - эта панель\n"
                + "/stats - сводка и отзывы\n"
                + "<code>/vpn2 ID</code> - статус игрока\n"
                + "<code>/vpn2 ID trial</code> · <code>w1</code> · <code>m1</code> · <code>m3</code> · <code>m12</code> - выдать срок\n"
                + "<code>/vpn2 ID off</code> - отключить ключ\n"
                + "<code>/vpn2 sync</code> - перенести ключи в текущую панель\n"
                + "<code>/vpn2 notify</code> - сообщить о новой ссылке\n"
                + "<code>/vpn2 warn</code> - предупредить о перебоях\n"
                + "<code>/vpn2refund ID</code> - возврат Stars\n"
                + "<code>/vpn2refund ID ЗВЁЗДЫ НОМЕР</code> - возврат незаписанной оплаты", rows);
    }

    private List<List<InlineKeyboardButton>> panelBackRows(String refresh) {
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        rows.add(List.of(keyboardFactory.callback("🔄 Обновить", refresh), keyboardFactory.callback("⬅️ Панель", "p:menu")));
        return rows;
    }

    /** «Состояние связки»: последняя проба из России (выход, задержка, скорость), сертификат узла и ответ панели. */
    private void showPanelNode(Long uid, Integer oldMsgId) {
        Vpn2HealthService.Status st = health.status();
        long now = System.currentTimeMillis();
        StringBuilder sb = new StringBuilder("📡 <b>Состояние связки</b>\n\n");
        if (!st.heartbeatExpected()) {
            sb.append("Проба из России сейчас не ждётся (VPN2_HEALTH_EXPECT_HEARTBEAT).\n");
        } else if (now - st.lastBeatMs() > 15 * 60_000L) {
            sb.append("⚠️ Сигнала от пробы нет уже ").append(ago(now - st.lastBeatMs())).append(".\n");
        } else {
            sb.append(st.ok() ? "✅ Проба из России: работает" : "❌ Проба из России: сбой").append(" (").append(ago(now - st.lastBeatMs())).append(" назад)\n");
            if (!st.ok() && !st.details().isBlank()) {
                sb.append(escape(st.details())).append("\n");
            }
            if (!st.exitIp().isBlank()) {
                sb.append("Адрес выхода: <code>").append(escape(st.exitIp())).append("</code>");
                if (st.latencyMs() != null) {
                    sb.append(" · задержка ").append(st.latencyMs()).append(" мс");
                }
                sb.append("\n");
            }
            if (st.speedMbps() != null) {
                sb.append("Скорость (раз в час): ").append(String.format(java.util.Locale.ROOT, "%.0f", st.speedMbps())).append(" Мбит/с, замер ")
                  .append(ago(now - st.speedAtMs())).append(" назад\n");
            } else {
                sb.append("Скорость: замера пока нет (проба меряет раз в час)\n");
            }
            if (st.certHoursLeft() != null) {
                sb.append("Сертификат узла входа: ").append(st.certHoursLeft()).append(" ч до конца").append(st.certHoursLeft() < 30 ? " ⚠️" : "").append("\n");
            }
        }
        sb.append(st.panelFailures() == 0 ? "Панель отвечает с сервера бота: ✅" : "Панель не отвечает с сервера бота: ❌ (сбоев подряд: " + st.panelFailures() + ")");
        show(uid, oldMsgId, sb.toString(), panelBackRows("p:node"));
    }

    /** «Нагрузка»: клиенты на inbound, онлайн сейчас, накопленный трафик и за сутки, топ-5 наших по расходу. Маскирование ID для техника. */
    private void showPanelLoad(Long uid, Integer oldMsgId) {
        StringBuilder sb = new StringBuilder("👥 <b>Нагрузка</b>\n\n");
        try {
            VpnPanelClient.NodeLoad load = vpn.nodeLoad();
            sb.append("Клиентов на inbound: <b>").append(load.clients()).append("</b>, из них наших: <b>").append(load.ours()).append("</b>\n");
            sb.append("Онлайн сейчас: <b>").append(load.online()).append("</b>\n");
            sb.append("Трафик за всё время: ↓ ").append(gbText(load.downBytes())).append(" · ↑ ").append(gbText(load.upBytes())).append("\n");
            Optional<long[]> delta = health.trafficDelta(load.downBytes(), load.upBytes());
            if (delta.isPresent()) {
                sb.append("За ~").append(delta.get()[2]).append(" ч: ↓ ").append(gbText(delta.get()[0])).append(" · ↑ ").append(gbText(delta.get()[1])).append("\n");
            } else {
                sb.append("За сутки: история копится (снимок раз в час, нужны сутки)\n");
            }
            if (!load.top().isEmpty()) {
                sb.append("\n<b>Топ-5 наших по расходу</b> (за всё время жизни ключа):\n");
                boolean admin = isAdmin(uid);
                for (VpnPanelClient.TopClient t : load.top()) {
                    sb.append("• <code>").append(escape(maskLabel(t.email(), admin))).append("</code> — ").append(gbText(t.used())).append("\n");
                }
            }
        } catch (Exception e) {
            log.warn("VPN bot: panel load failed", e);
            sb.append("Не удалось получить данные из панели. Попробуй через минуту.");
        }
        show(uid, oldMsgId, sb.toString().stripTrailing(), panelBackRows("p:load"));
    }

    /** «Ключи»: сводка по нашим ключам (без денег): работают, не подключались, кончаются, лимит. */
    private void showPanelKeys(Long uid, Integer oldMsgId) {
        Vpn2Service.KeysOverview k = vpn.keysOverview();
        StringBuilder sb = new StringBuilder("🔑 <b>Ключи EGC VPN</b>\n\n");
        sb.append("Работают сейчас: пробные <b>").append(k.trialRunning()).append("</b>, платные <b>").append(k.paidRunning()).append("</b>\n");
        if (k.panelOk()) {
            sb.append("Ни разу не подключались: <b>").append(k.neverConnected()).append("</b> (по данным панели)\n");
        } else {
            sb.append("Данные панели сейчас недоступны, часть сводки пропущена.\n");
        }
        sb.append("Срок кончается за 3 дня: <b>").append(k.expiring3d()).append("</b>\n");
        sb.append("Пробный лимит трафика исчерпан: <b>").append(k.limitReached()).append("</b>");
        show(uid, oldMsgId, sb.toString(), panelBackRows("p:keys"));
    }

    /** Тревоги о связке для техника (Влад): те же сообщения, что получают админы, но прямо в VPN-боте. */
    @EventListener
    public void onTechAlert(Vpn2TechAlertEvent event) {
        if (!registered) {
            return;
        }
        for (Long techId : vpn.getTechIds()) {
            sendHtml(techId, event.getTextHtml(), null);
        }
    }

    // ---------------------------------------------------------------- возврат Stars

    /** /vpn2refund ID: последние оплаты игрока с кнопками «↩️ Вернуть». Возврат - только по кнопке и после подтверждения. */
    private void handleRefundCommand(Long adminId, String text) {
        String[] parts = text.split("\\s+");
        long target;
        try {
            target = Long.parseLong(parts.length > 1 ? parts[1] : "");
        } catch (NumberFormatException e) {
            sendHtml(adminId, "Формат: <code>/vpn2refund ID</code> (Telegram ID игрока). Покажу его последние оплаты с кнопками возврата.\n\n"
                    + "Если оплата не записалась (алерт «ОПЛАТА не обработана»): <code>/vpn2refund ID ЗВЁЗДЫ НОМЕР_ПЛАТЕЖА</code>.", null);
            return;
        }
        // оплата прошла, но ключ не выдан - в журнале её нет: добавляем по номеру платежа из алерта, дальше обычная кнопка возврата
        if (parts.length > 3) {
            try {
                int stars = Integer.parseInt(parts[2]);
                if (stars <= 0) {
                    throw new NumberFormatException(parts[2]);
                }
                vpn.addMissedPayment(target, stars, parts[3]);
            } catch (NumberFormatException e) {
                sendHtml(adminId, "⚠️ Количество звёзд должно быть числом: <code>/vpn2refund ID ЗВЁЗДЫ НОМЕР_ПЛАТЕЖА</code>.", null);
                return;
            } catch (Exception e) {
                log.error("VPN bot: failed to add missed payment {} of user {}", parts[3], target, e);
                sendHtml(adminId, "⚠️ Не получилось записать оплату, подробности в логе.", null);
                return;
            }
        }
        List<Vpn2Payment> list = vpn.recentPayments(target);
        if (list.isEmpty()) {
            sendHtml(adminId, "У игрока " + target + " нет оплат в VPN-боте.", null);
            return;
        }
        StringBuilder sb = new StringBuilder("↩️ <b>Оплаты игрока " + target + "</b>\n\n");
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        for (Vpn2Payment p : list) {
            sb.append("#").append(p.getId()).append(" · ").append(p.getCreatedAt().format(DATE_TIME)).append(" · ").append(escape(p.getTariff()))
              .append(" · ").append(p.getStarsAmount()).append(" ⭐").append(p.getRefundedAt() != null ? " · ↩️ возвращено" : "").append("\n");
            if (p.getRefundedAt() == null) {
                rows.add(List.of(keyboardFactory.callback("↩️ Вернуть #" + p.getId() + " (" + p.getStarsAmount() + " ⭐)", "adm:rf:" + p.getId())));
            }
        }
        sendHtml(adminId, sb.toString(), rows.isEmpty() ? null : rows);
    }

    /** Кнопки админа: adm:rf:ID - подтверждение возврата, adm:rfy:ID - вернуть, adm:off:TELEGRAM_ID - отключить ключ, adm:no - отмена. */
    private void handleAdminCallback(Long adminId, Integer oldMsgId, String data) {
        if (!isAdmin(adminId)) {
            return;
        }
        String[] p = data.split(":");
        if (p.length < 2) {
            return;
        }
        try {
            switch (p[1]) {
                case "rf" -> {
                    Optional<Vpn2Payment> payment = vpn.findPayment(Long.parseLong(p[2]));
                    if (payment.isEmpty() || payment.get().getRefundedAt() != null) {
                        show(adminId, oldMsgId, "Эта оплата не найдена или уже возвращена.", null);
                        return;
                    }
                    Vpn2Payment pay = payment.get();
                    List<List<InlineKeyboardButton>> rows = new ArrayList<>();
                    rows.add(List.of(keyboardFactory.callback("✅ Да, вернуть", "adm:rfy:" + pay.getId()), keyboardFactory.callback("Отмена", "adm:no")));
                    show(adminId, oldMsgId, "↩️ <b>Вернуть " + pay.getStarsAmount() + " ⭐</b> игроку <code>" + pay.getTelegramId() + "</code> за тариф "
                            + escape(pay.getTariff()) + "?\n\nКлюч автоматически не отключится: после возврата появится кнопка «Отключить ключ».", rows);
                }
                case "rfy" -> {
                    Optional<Vpn2Payment> payment = vpn.findPayment(Long.parseLong(p[2]));
                    if (payment.isEmpty() || payment.get().getRefundedAt() != null) {
                        show(adminId, oldMsgId, "Эта оплата не найдена или уже возвращена.", null);
                        return;
                    }
                    Vpn2Payment pay = payment.get();
                    if (pay.getTelegramPaymentChargeId() == null || pay.getTelegramPaymentChargeId().isBlank()
                            || !refundStars(pay.getTelegramId(), pay.getTelegramPaymentChargeId())) {
                        show(adminId, oldMsgId, "⚠️ Telegram не принял возврат (возможно, он уже сделан или платёж слишком старый). Подробности в логе.", null);
                        return;
                    }
                    vpn.markRefunded(pay);
                    List<List<InlineKeyboardButton>> rows = new ArrayList<>();
                    rows.add(List.of(keyboardFactory.callback("🔒 Отключить ключ", "adm:off:" + pay.getTelegramId())));
                    show(adminId, oldMsgId, "✅ Возвращено " + pay.getStarsAmount() + " ⭐ игроку <code>" + pay.getTelegramId() + "</code>.", rows);
                    sendHtml(pay.getTelegramId(), "💳 <b>Мы вернули тебе " + pay.getStarsAmount() + " ⭐ за EGC VPN</b>\n\nЕсли остались вопросы, напиши в поддержку: /paysupport.", null);
                }
                case "off" -> {
                    long target = Long.parseLong(p[2]);
                    try {
                        vpn.disable(target);
                        show(adminId, oldMsgId, "🔒 Ключ игрока <code>" + target + "</code> отключён.", null);
                    } catch (VpnException e) {
                        show(adminId, oldMsgId, "⚠️ Не получилось отключить ключ: " + escape(e.getMessage()) + " (" + e.getCode() + ")", null);
                    }
                }
                case "cok", "cno" -> handleCardDecision(adminId, oldMsgId, p[1], p[2]);
                case "no" -> show(adminId, oldMsgId, "Отменено.", null);
                default -> { }
            }
        } catch (NumberFormatException | ArrayIndexOutOfBoundsException e) {
            log.debug("VPN bot: bad admin callback {}", data);
        }
    }

    /** refundStarPayment токеном ЭТОГО бота (платёж прошёл через него). true - Telegram принял возврат. */
    private boolean refundStars(Long uid, String chargeId) {
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("user_id", uid);
            body.put("telegram_payment_charge_id", chargeId);
            java.net.http.HttpRequest request = java.net.http.HttpRequest.newBuilder()
                    .uri(java.net.URI.create("https://api.telegram.org/bot" + vpn.getBotToken() + "/refundStarPayment"))
                    .header("Content-Type", "application/json")
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                    .build();
            java.net.http.HttpResponse<String> response = http.send(request, java.net.http.HttpResponse.BodyHandlers.ofString());
            JsonNode root = objectMapper.readTree(response.body());
            if (response.statusCode() == 200 && root.path("ok").asBoolean(false)) {
                return true;
            }
            log.error("VPN bot: refundStarPayment failed for {}: HTTP {} {}", uid, response.statusCode(), response.body());
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception e) {
            log.error("VPN bot: refundStarPayment failed for {}", uid, e);
            return false;
        }
    }

    // ---------------------------------------------------------------- помощь с подключением

    /** «🛠 Не подключается?»: по данным панели (загружало ли приложение подписку, были ли подключения и трафик) говорит, на каком шаге человек застрял. */
    private void showDiagnosis(Long uid, Integer oldMsgId) {
        Optional<Vpn2Account> found = vpn.find(uid);
        if (found.isEmpty() || !vpn.isRunning(found.get())) {
            showMy(uid, oldMsgId);
            return;
        }
        Vpn2Account a = found.get();
        Optional<VpnPanelClient.ClientStat> stat = vpn.clientStat(a);
        StringBuilder sb = new StringBuilder("🛠 <b>Проверка подключения</b>\n\n");
        if (stat.isEmpty()) {
            sb.append("Не удалось проверить сервер прямо сейчас. Попробуй через пару минут или напиши в поддержку.");
        } else {
            VpnPanelClient.ClientStat st = stat.get();
            long now = System.currentTimeMillis();
            if (!st.enable()) {
                sb.append(Vpn2Account.PLAN_TRIAL.equals(a.getPlanType())
                        ? "Пробный лимит трафика исчерпан, поэтому ключ приостановлен. Оформи тариф, и всё заработает сразу."
                        : "Ключ сейчас отключён. Напиши в поддержку, разберёмся.");
            } else if (st.lastSubFetchMs() <= 0 && st.lastOnlineMs() <= 0) {
                sb.append("Приложение пока ни разу не загружало твою ссылку. Проверь:\n")
                  .append("1. Установлено ли приложение Happ (кнопки ниже).\n")
                  .append("2. Скопирована ли ссылка полностью: открой «Личный кабинет» и нажми на ссылку.\n")
                  .append("3. В Happ добавь подписку из буфера обмена и нажми «Обновить».\n\n")
                  .append("Не получается вставить? Нажми «📷 QR-код» и отсканируй его с другого устройства.");
            } else if (st.lastOnlineMs() <= 0) {
                sb.append("Ссылка в приложении есть, но подключений к серверу ещё не было. Проверь:\n")
                  .append("1. В Happ выбран твой профиль, нажми «Подключить».\n")
                  .append("2. iPhone при первом подключении спросит разрешение добавить VPN-конфигурацию: нажми «Разрешить».\n")
                  .append("3. Обнови подписку в приложении и попробуй снова.\n\n")
                  .append("Если ошибка осталась, напиши в поддержку и приложи скриншот.");
            } else {
                sb.append("✅ Ключ работает: последнее подключение ").append(ago(now - st.lastOnlineMs())).append(" назад, использовано ")
                  .append(String.format(java.util.Locale.ROOT, "%.2f", st.used() / (1024.0 * 1024 * 1024))).append(" ГБ.\n\n")
                  .append("Если сайты не открываются: выключи и снова включи VPN, обнови подписку в приложении, попробуй другую сеть (Wi-Fi или мобильный интернет).");
            }
        }
        List<List<InlineKeyboardButton>> rows = new ArrayList<>(installRows());
        rows.add(List.of(keyboardFactory.callback("📷 QR-код", "h:qr"), keyboardFactory.callback("👤 Личный кабинет", "m:my")));
        rows.add(List.of(keyboardFactory.url("🆘 Поддержка", supportLink(uid, "VPN-бот → Не подключается?", "VPN не подключается или сайты не открываются"))));
        rows.add(List.of(keyboardFactory.callback("⬅️ Меню", "m:main")));
        show(uid, oldMsgId, sb.toString(), rows);
    }

    private static String ago(long millis) {
        long minutes = Math.max(0, millis / 60_000);
        if (minutes < 60) {
            return Math.max(1, minutes) + " мин";
        }
        long hours = minutes / 60;
        return hours < 48 ? hours + " ч" : (hours / 24) + " дн.";
    }

    private void showHelpOk(Long uid, Integer oldMsgId) {
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        rows.add(List.of(keyboardFactory.callback("⬅️ Меню", "m:main")));
        show(uid, oldMsgId, "🙌 Отлично! Приятного пользования.", rows);
    }

    /** «📷 QR-код»: картинка со ссылкой подписки, чтобы добавить её в приложение другим устройством (ПК → телефон). Ссылка личная: в подписи просим не показывать. */
    private void sendQr(Long uid) {
        Optional<Vpn2Account> found = vpn.find(uid);
        if (found.isEmpty() || !vpn.isRunning(found.get())) {
            showMy(uid, null);
            return;
        }
        try {
            com.google.zxing.common.BitMatrix matrix = new com.google.zxing.qrcode.QRCodeWriter()
                    .encode(vpn.subscriptionUrl(found.get()), com.google.zxing.BarcodeFormat.QR_CODE, 480, 480);
            java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(matrix.getWidth(), matrix.getHeight(), java.awt.image.BufferedImage.TYPE_INT_RGB);
            for (int x = 0; x < matrix.getWidth(); x++) {
                for (int y = 0; y < matrix.getHeight(); y++) {
                    image.setRGB(x, y, matrix.get(x, y) ? 0x000000 : 0xFFFFFF);
                }
            }
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            javax.imageio.ImageIO.write(image, "png", out);
            SendPhoto photo = new SendPhoto();
            photo.setChatId(uid.toString());
            photo.setPhoto(new InputFile(new java.io.ByteArrayInputStream(out.toByteArray()), "egc-vpn-qr.png"));
            photo.setCaption("📷 QR-код твоей ссылки. Отсканируй его камерой другого устройства или в приложении Happ. Это личная ссылка, никому её не показывай.");
            execute(photo);
        } catch (Exception e) {
            log.warn("VPN bot: QR generation failed for {}", uid, e);
            sendHtml(uid, "⚠️ Не получилось сделать QR-код. Скопируй ссылку из «Личный кабинет» или напиши в поддержку.", null);
        }
    }

    /** Через час после выдачи ключа смотрим панель: если приложение так и не подключилось, предлагаем помощь (один раз на аккаунт). Окно «выдан от 1 до 24 часов назад»
     *  не даёт писать про старые ключи; отметка helpNudgedAt ставится до отправки. */
    @Scheduled(initialDelay = 4 * 60_000L, fixedDelay = 10 * 60_000L)
    public void nudgeNotConnected() {
        if (!registered || !vpn.isEnabled()) {
            return;
        }
        try {
            LocalDateTime now = LocalDateTime.now();
            List<Vpn2Account> pending = new ArrayList<>();
            for (Vpn2Account a : accountRepository.findByStatusAndHelpNudgedAtIsNullAndCreatedAtBetween(
                    Vpn2Account.STATUS_ACTIVE, now.minusHours(24), now.minusHours(1))) {
                if (vpn.isRunning(a)) {
                    pending.add(a);
                }
            }
            if (pending.isEmpty()) {
                return;
            }
            Map<String, VpnPanelClient.ClientStat> stats = vpn.allClientStats();
            for (Vpn2Account a : pending) {
                a.setHelpNudgedAt(now);
                accountRepository.save(a);
                VpnPanelClient.ClientStat st = stats.get(a.getPanelEmail());
                if (st != null && st.used() == 0 && st.lastOnlineMs() <= 0) {
                    List<List<InlineKeyboardButton>> rows = new ArrayList<>();
                    rows.add(List.of(keyboardFactory.callback("✅ Да, работает", "h:ok"), keyboardFactory.callback("🛠 Нет, помогите", "h:diag")));
                    sendHtml(a.getTelegramId(), "🔐 <b>Получилось подключиться?</b>\n\nВидим, что VPN пока не заработал. Давай поможем.", rows);
                }
            }
        } catch (Exception e) {
            log.warn("VPN bot connection nudge failed", e);
        }
    }

    // ---------------------------------------------------------------- лимит пробного

    /** Раз в 15 минут: у пробных, которые работают сейчас, смотрим расход в панели; когда лимит исчерпан (панель отключает ключ), один раз пишем игроку
     *  с предложением оформить тариф - самый тёплый момент для продажи. Бэклог: аккаунтов мало, повторов нет (отметка limitNotifiedAt ставится до отправки). */
    @Scheduled(initialDelay = 3 * 60_000L, fixedDelay = 15 * 60_000L)
    public void notifyTrialLimitReached() {
        if (!registered || !vpn.isEnabled()) {
            return;
        }
        try {
            List<Vpn2Account> candidates = accountRepository.findByPlanTypeAndStatusAndLimitNotifiedAtIsNullAndExpiresAtAfter(
                    Vpn2Account.PLAN_TRIAL, Vpn2Account.STATUS_ACTIVE, LocalDateTime.now());
            if (candidates.isEmpty()) {
                return;
            }
            Map<String, VpnPanelClient.ClientStat> usage = vpn.allClientStats();
            for (Vpn2Account a : candidates) {
                VpnPanelClient.ClientStat u = usage.get(a.getPanelEmail());
                if (u != null && u.total() > 0 && u.used() >= u.total() * 0.99) {
                    notifyLimitReached(a);
                }
            }
        } catch (Exception e) {
            log.warn("VPN bot trial limit check failed", e);
        }
    }

    private void notifyLimitReached(Vpn2Account a) {
        try {
            a.setLimitNotifiedAt(LocalDateTime.now());
            accountRepository.save(a); // сначала отметка: при сбое отправки лучше промолчать, чем слать каждые 15 минут
            List<List<InlineKeyboardButton>> rows = new ArrayList<>();
            rows.add(List.of(keyboardFactory.callback("💳 Тарифы", "m:tariffs"), keyboardFactory.url("🎮 Копить EXC", egcUrl())));
            sendHtml(a.getTelegramId(), "🔐 <b>Пробный лимит исчерпан</b>\n\nИспользованы все " + vpn.getTrialGb()
                    + " ГБ. Оформи тариф, чтобы продолжить: безлимитный трафик, до 2 устройств.", rows);
        } catch (Exception e) {
            log.warn("VPN bot limit notice failed for {}", a.getTelegramId(), e);
        }
    }

    // ---------------------------------------------------------------- отзывы

    private static final Map<String, String> LOW_REASONS = new LinkedHashMap<>();
    private static final Map<String, String> CHURN_REASONS = new LinkedHashMap<>();

    static {
        LOW_REASONS.put("speed", "Скорость");
        LOW_REASONS.put("conn", "Не подключается");
        LOW_REASONS.put("app", "Неудобное приложение");
        LOW_REASONS.put("price", "Цена");
        LOW_REASONS.put("other", "Другое");
        CHURN_REASONS.put("price", "Дорого");
        CHURN_REASONS.put("slow", "Медленно");
        CHURN_REASONS.put("broken", "Не работает");
        CHURN_REASONS.put("notneeded", "Больше не нужен");
        CHURN_REASONS.put("other", "Другое");
    }

    /** Опросы раз в час: оценка за сутки до конца пробного, оценка через 7 дней у платного, «почему не продлили» через 2 дня после конца срока.
     *  У каждого аккаунта свой этап (feedbackStage), поэтому повторов нет; окна по времени ограничены, чтобы не писать про давно прошедшее. */
    @Scheduled(initialDelay = 10 * 60_000L, fixedDelay = 60 * 60_000L)
    public void askFeedback() {
        if (!registered || !vpn.isEnabled()) {
            return;
        }
        try {
            LocalDateTime now = LocalDateTime.now();
            for (Vpn2Account a : accountRepository.findByPlanTypeAndStatusAndFeedbackStageLessThanAndExpiresAtBetween(
                    Vpn2Account.PLAN_TRIAL, Vpn2Account.STATUS_ACTIVE, 1, now, now.plusDays(1))) {
                askRating(a, 1, Vpn2Feedback.KIND_TRIAL, "🔐 <b>Как тебе EGC VPN?</b>\nОцени, это займёт 5 секунд.");
            }
            for (Vpn2Account a : accountRepository.findByPlanTypeAndStatusAndFeedbackStageLessThanAndCreatedAtBefore(
                    Vpn2Account.PLAN_PAID, Vpn2Account.STATUS_ACTIVE, 2, now.minusDays(7))) {
                if (vpn.isRunning(a)) {
                    askRating(a, 2, Vpn2Feedback.KIND_WEEK, "🔐 <b>Уже неделя с EGC VPN. Как тебе?</b>\nОцени, это займёт 5 секунд.");
                }
            }
            for (Vpn2Account a : accountRepository.findByStatusAndFeedbackStageLessThanAndExpiresAtBetween(
                    Vpn2Account.STATUS_ACTIVE, 3, now.minusDays(4), now.minusDays(2))) {
                askChurn(a);
            }
        } catch (Exception e) {
            log.warn("VPN bot feedback surveys failed", e);
        }
    }

    private void askRating(Vpn2Account a, int stage, String kind, String html) {
        try {
            a.setFeedbackStage(stage);
            accountRepository.save(a); // сначала отметка: при сбое отправки лучше пропустить опрос, чем слать его каждый час
            List<List<InlineKeyboardButton>> rows = new ArrayList<>();
            rows.add(List.of(keyboardFactory.callback("😍 Отлично", "fb:r:" + kind + ":5"), keyboardFactory.callback("🙂 Нормально", "fb:r:" + kind + ":4")));
            rows.add(List.of(keyboardFactory.callback("😐 Так себе", "fb:r:" + kind + ":3"), keyboardFactory.callback("😕 Плохо", "fb:r:" + kind + ":2")));
            sendHtml(a.getTelegramId(), html, rows);
        } catch (Exception e) {
            log.warn("VPN bot rating survey failed for {}", a.getTelegramId(), e);
        }
    }

    private void askChurn(Vpn2Account a) {
        try {
            a.setFeedbackStage(3);
            accountRepository.save(a);
            List<List<InlineKeyboardButton>> rows = new ArrayList<>();
            rows.add(List.of(keyboardFactory.callback("Дорого", "fb:ch:price"), keyboardFactory.callback("Медленно", "fb:ch:slow")));
            rows.add(List.of(keyboardFactory.callback("Не работает", "fb:ch:broken"), keyboardFactory.callback("Больше не нужен", "fb:ch:notneeded")));
            rows.add(List.of(keyboardFactory.callback("Другое", "fb:ch:other")));
            sendHtml(a.getTelegramId(), "🔐 <b>Почему не продлили EGC VPN?</b>\nНам важно знать.", rows);
        } catch (Exception e) {
            log.warn("VPN bot churn survey failed for {}", a.getTelegramId(), e);
        }
    }

    private void handleFeedbackCallback(Long uid, Integer oldMsgId, String data) {
        String[] p = data.split(":");
        if (p.length < 2) {
            return;
        }
        try {
            switch (p[1]) {
                case "r" -> {
                    if (p.length < 4 || !(Vpn2Feedback.KIND_TRIAL.equals(p[2]) || Vpn2Feedback.KIND_WEEK.equals(p[2]))) {
                        return;
                    }
                    int rating = Integer.parseInt(p[3]);
                    if (rating < 2 || rating > 5) {
                        return;
                    }
                    Vpn2Feedback f = new Vpn2Feedback();
                    f.setTelegramId(uid);
                    f.setKind(p[2]);
                    f.setRating(rating);
                    f.setCreatedAt(LocalDateTime.now());
                    f = feedbackRepository.save(f);
                    List<List<InlineKeyboardButton>> rows = new ArrayList<>();
                    if (rating >= 4) {
                        rows.add(List.of(keyboardFactory.callback("✍️ Написать отзыв", "fb:w:" + f.getId()), keyboardFactory.callback("Пропустить", "fb:s")));
                        show(uid, oldMsgId, "🙏 <b>Спасибо!</b>\nНапишешь пару слов? Это поможет другим.", rows);
                    } else {
                        List<InlineKeyboardButton> row = new ArrayList<>();
                        for (Map.Entry<String, String> e : LOW_REASONS.entrySet()) {
                            row.add(keyboardFactory.callback(e.getValue(), "fb:c:" + f.getId() + ":" + e.getKey()));
                            if (row.size() == 2) {
                                rows.add(row);
                                row = new ArrayList<>();
                            }
                        }
                        if (!row.isEmpty()) {
                            rows.add(row);
                        }
                        show(uid, oldMsgId, "😕 <b>Жаль.</b> Что не так?", rows);
                    }
                }
                case "c" -> {
                    Vpn2Feedback f = ownedFeedback(uid, p.length > 2 ? p[2] : null);
                    if (f == null || p.length < 4 || !LOW_REASONS.containsKey(p[3])) {
                        return;
                    }
                    f.setReason(p[3]);
                    feedbackRepository.save(f);
                    alertAdmins("😕 <b>Плохая оценка EGC VPN</b>: " + f.getRating() + "/5, причина: " + escape(LOW_REASONS.get(p[3]))
                            + ". Игрок <a href=\"tg://user?id=" + uid + "\">написать</a> (<code>" + uid + "</code>)");
                    List<List<InlineKeyboardButton>> rows = new ArrayList<>();
                    rows.add(List.of(keyboardFactory.url("🆘 Поддержка", supportLink(uid, "VPN-бот → оценка VPN", "поставил низкую оценку VPN, нужна помощь с подключением"))));
                    rows.add(List.of(keyboardFactory.callback("⬅️ Меню", "m:main")));
                    show(uid, oldMsgId, "🙏 <b>Спасибо, учтём.</b> Если нужна помощь с подключением, напиши в поддержку, поможем.", rows);
                }
                case "ch" -> {
                    if (p.length < 3 || !CHURN_REASONS.containsKey(p[2])) {
                        return;
                    }
                    Vpn2Feedback f = new Vpn2Feedback();
                    f.setTelegramId(uid);
                    f.setKind(Vpn2Feedback.KIND_CHURN);
                    f.setReason(p[2]);
                    f.setCreatedAt(LocalDateTime.now());
                    feedbackRepository.save(f);
                    List<List<InlineKeyboardButton>> rows = new ArrayList<>();
                    String reply = "🙏 <b>Спасибо!</b> Это помогает нам стать лучше.";
                    if ("slow".equals(p[2]) || "broken".equals(p[2])) {
                        alertAdmins("😔 <b>EGC VPN не продлили</b>, причина: " + escape(CHURN_REASONS.get(p[2]))
                                + ". Игрок <a href=\"tg://user?id=" + uid + "\">написать</a> (<code>" + uid + "</code>)");
                        rows.add(List.of(keyboardFactory.url("💬 Написать нам", supportLink(uid, "VPN-бот → почему не продлили", "VPN работал плохо, нужна проверка ключа"))));
                        reply = "😔 <b>Так быть не должно</b>\nРасскажи, что случилось: напиши в поддержку, и мы проверим твой ключ.";
                    } else if ("price".equals(p[2])) {
                        if (vpn.isIsolated()) {
                            rows.add(List.of(keyboardFactory.callback("💳 Тарифы", "m:tariffs")));
                        } else if (vpn.isExcPayEnabled()) {
                            rows.add(List.of(keyboardFactory.url("🎮 Копить EXC", egcUrl()), keyboardFactory.callback("🪙 Оплатить EXC", "m:exc")));
                            reply = "💡 <b>Тогда пусть VPN оплатят игры</b>\nВыполняй квесты в EGC и копи EXC: "
                                    + formatExc(Tariff.W1.getExcOnlyPrice()) + " — это неделя VPN без денег.";
                        } else {
                            rows.add(List.of(keyboardFactory.callback("💳 Тарифы", "m:tariffs"), keyboardFactory.url("🎮 Копить EXC", egcUrl())));
                            reply += "\nЗа EXC можно платить на 50 ₽ меньше.";
                        }
                    }
                    rows.add(List.of(keyboardFactory.callback("⬅️ Меню", "m:main")));
                    show(uid, oldMsgId, reply, rows);
                }
                case "w" -> {
                    Vpn2Feedback f = ownedFeedback(uid, p.length > 2 ? p[2] : null);
                    if (f == null) {
                        return;
                    }
                    awaitingReviewText.put(uid, f.getId());
                    List<List<InlineKeyboardButton>> rows = new ArrayList<>();
                    rows.add(List.of(keyboardFactory.callback("Отмена", "fb:s")));
                    show(uid, oldMsgId, "✍️ <b>Напиши отзыв</b> одним сообщением (до 500 символов).", rows);
                }
                case "s" -> {
                    awaitingReviewText.remove(uid);
                    List<List<InlineKeyboardButton>> rows = new ArrayList<>();
                    rows.add(List.of(keyboardFactory.callback("⬅️ Меню", "m:main")));
                    show(uid, oldMsgId, "🙌 Спасибо за оценку!", rows);
                }
                case "p" -> {
                    Vpn2Feedback f = ownedFeedback(uid, p.length > 2 ? p[2] : null);
                    if (f == null || p.length < 4 || f.getReviewText() == null) {
                        return;
                    }
                    boolean yes = "1".equals(p[3]);
                    f.setPublishConsent(yes);
                    if (yes) {
                        f.setStatus(Vpn2Feedback.STATUS_PENDING);
                    }
                    feedbackRepository.save(f);
                    List<List<InlineKeyboardButton>> rows = new ArrayList<>();
                    rows.add(List.of(keyboardFactory.callback("⬅️ Меню", "m:main")));
                    show(uid, oldMsgId, yes ? "🙌 <b>Спасибо!</b> Отзыв уйдёт на проверку и появится в канале анонимно." : "🙌 Спасибо за отзыв!", rows);
                    if (yes) {
                        sendModerationRequest(f);
                    }
                }
                default -> { }
            }
        } catch (NumberFormatException e) {
            log.debug("VPN bot: bad feedback callback {}", data);
        }
    }

    /** Отзыв принадлежит этому человеку; null - нет такого или чужой. */
    private Vpn2Feedback ownedFeedback(Long uid, String idText) {
        if (idText == null) {
            return null;
        }
        try {
            Vpn2Feedback f = feedbackRepository.findById(Long.parseLong(idText)).orElse(null);
            return f != null && uid.equals(f.getTelegramId()) ? f : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Текст отзыва после «✍️ Написать отзыв»: сохраняем, при оценке 4-5 и тексте от 20 символов спрашиваем согласие на публикацию. */
    private void saveReviewText(Long uid, Long feedbackId, String text) {
        Vpn2Feedback f = ownedFeedback(uid, String.valueOf(feedbackId));
        if (f == null) {
            showMain(uid, null);
            return;
        }
        String clean = text.trim();
        if (clean.length() > 500) {
            clean = clean.substring(0, 500);
        }
        f.setReviewText(clean);
        feedbackRepository.save(f);
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        if (f.getRating() != null && f.getRating() >= 4 && clean.length() >= 20) {
            rows.add(List.of(keyboardFactory.callback("✅ Да, анонимно", "fb:p:" + f.getId() + ":1"), keyboardFactory.callback("Нет, спасибо", "fb:p:" + f.getId() + ":0")));
            sendHtml(uid, "🙏 <b>Спасибо за отзыв!</b>\nМожно опубликовать его в канале анонимно?", rows);
        } else {
            rows.add(List.of(keyboardFactory.callback("⬅️ Меню", "m:main")));
            sendHtml(uid, "🙏 <b>Спасибо за отзыв!</b> Он нам очень помогает.", rows);
        }
    }

    private void sendModerationRequest(Vpn2Feedback f) {
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        rows.add(List.of(keyboardFactory.callback("✅ Опубликовать", "fbadm:pub:" + f.getId()), keyboardFactory.callback("❌ Отклонить", "fbadm:no:" + f.getId())));
        String html = "📝 <b>Отзыв на модерацию</b>\n" + stars(f.getRating()) + "\n«" + escape(f.getReviewText()) + "»\nИгрок <code>" + f.getTelegramId() + "</code>"
                + (vpn.getReviewsChannel().isBlank() ? "\n\n⚠️ Канал отзывов не задан (VPN2_REVIEWS_CHANNEL), опубликовать пока нельзя." : "");
        for (Long adminId : adminService.allAdminIds()) {
            sendHtml(adminId, html, rows);
        }
    }

    /** Кнопки модерации «✅ Опубликовать» / «❌ Отклонить» у админа. */
    private void handleFeedbackModeration(Long adminId, Integer oldMsgId, String data) {
        if (!isAdmin(adminId)) {
            return;
        }
        String[] p = data.split(":");
        if (p.length < 3) {
            return;
        }
        Vpn2Feedback f;
        try {
            f = feedbackRepository.findById(Long.parseLong(p[2])).orElse(null);
        } catch (NumberFormatException e) {
            return;
        }
        if (f == null || !Vpn2Feedback.STATUS_PENDING.equals(f.getStatus())) {
            show(adminId, oldMsgId, "Этот отзыв уже обработан.", null);
            return;
        }
        if ("no".equals(p[1])) {
            f.setStatus(Vpn2Feedback.STATUS_REJECTED);
            feedbackRepository.save(f);
            show(adminId, oldMsgId, "❌ Отзыв отклонён.", null);
            return;
        }
        if (vpn.getReviewsChannel().isBlank()) {
            show(adminId, oldMsgId, "⚠️ Канал отзывов не задан (VPN2_REVIEWS_CHANNEL в .env), опубликовать нельзя.", null);
            return;
        }
        try {
            publishCard(f);
            f.setStatus(Vpn2Feedback.STATUS_PUBLISHED);
            f.setPublishedAt(LocalDateTime.now());
            feedbackRepository.save(f);
            show(adminId, oldMsgId, "✅ Опубликовано в канале.", null);
        } catch (TelegramApiException e) {
            log.warn("VPN bot: failed to publish review {}", f.getId(), e);
            show(adminId, oldMsgId, "⚠️ Не получилось опубликовать: проверьте, что бот добавлен в канал админом с правом публикации.", null);
        }
    }

    /** Карточка отзыва в канале: звёзды, цитата, срок пользования, кнопка «Попробовать» (ведёт в VPN-бот). Без имени и ника. */
    private void publishCard(Vpn2Feedback f) throws TelegramApiException {
        String usage = "Только подключился";
        Optional<Vpn2Account> account = vpn.find(f.getTelegramId());
        if (account.isPresent() && account.get().getCreatedAt() != null) {
            long days = java.time.temporal.ChronoUnit.DAYS.between(account.get().getCreatedAt(), LocalDateTime.now());
            if (days >= 1) {
                usage = "Пользуется " + days + " дн.";
            }
        }
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        rows.add(List.of(keyboardFactory.url("🔐 Попробовать " + daysText(vpn.getTrialDays()) + " бесплатно", "https://t.me/" + vpn.getBotUsername())));
        SendMessage m = new SendMessage();
        m.setChatId(vpn.getReviewsChannel());
        m.setText(stars(f.getRating()) + "\n\n«" + escape(f.getReviewText()) + "»\n\n" + usage);
        m.setParseMode("HTML");
        m.setDisableWebPagePreview(true);
        m.setReplyMarkup(keyboardFactory.rowsLayout(rows));
        execute(m);
    }

    private static String stars(Integer rating) {
        int n = rating == null ? 0 : Math.max(0, Math.min(5, rating));
        return "⭐".repeat(n);
    }

    /** Сводка по отзывам для /stats: средняя оценка, распределение, причины отказов, очередь модерации. */
    private String feedbackStatsHtml() {
        StringBuilder sb = new StringBuilder("📝 <b>Отзывы</b>\n");
        Double avg = feedbackRepository.averageRating();
        if (avg == null) {
            sb.append("Оценок пока нет.");
        } else {
            sb.append("Средняя оценка: <b>").append(String.format(java.util.Locale.ROOT, "%.1f", avg)).append("</b>\nОценки:");
            for (Object[] row : feedbackRepository.ratingDistribution()) {
                sb.append(" ").append(row[0]).append("⭐ ").append(row[1]).append(" ·");
            }
            sb.setLength(sb.length() - 2);
        }
        List<Object[]> reasons = feedbackRepository.reasonCounts();
        if (!reasons.isEmpty()) {
            sb.append("\nПричины:");
            for (Object[] row : reasons) {
                String key = String.valueOf(row[0]);
                sb.append(" ").append(escape(LOW_REASONS.getOrDefault(key, CHURN_REASONS.getOrDefault(key, key)))).append(" ").append(row[1]).append(" ·");
            }
            sb.setLength(sb.length() - 2);
        }
        sb.append("\nНа модерации: <b>").append(feedbackRepository.countByStatus(Vpn2Feedback.STATUS_PENDING))
          .append("</b>, опубликовано: <b>").append(feedbackRepository.countByStatus(Vpn2Feedback.STATUS_PUBLISHED)).append("</b>");
        return sb.toString();
    }

    // ---------------------------------------------------------------- отправка

    /** Новый экран, затем удаление старого сообщения (лента не растёт). Сбой удаления (старше 48 ч и т.п.) не мешает. */
    private void show(Long chatId, Integer oldMsgId, String html, List<List<InlineKeyboardButton>> rows) {
        Integer sent = sendHtml(chatId, html, rows);
        if (sent != null && oldMsgId != null) {
            try {
                execute(new DeleteMessage(chatId.toString(), oldMsgId));
            } catch (TelegramApiException e) {
                log.debug("VPN bot: failed to delete old message {} in {}", oldMsgId, chatId);
            }
        }
    }

    /** Отправка HTML-сообщения; id отправленного или null (человек заблокировал бота и т.п.). */
    private Integer sendHtml(Long chatId, String html, List<List<InlineKeyboardButton>> rows) {
        SendMessage m = new SendMessage();
        m.setChatId(chatId.toString());
        m.setText(html);
        m.setParseMode("HTML");
        m.setDisableWebPagePreview(true);
        List<List<InlineKeyboardButton>> shown = withoutEgcLinks(rows);
        if (shown != null && !shown.isEmpty()) {
            m.setReplyMarkup(keyboardFactory.rowsLayout(shown));
        }
        try {
            return execute(m).getMessageId();
        } catch (TelegramApiException e) {
            log.warn("VPN bot: failed to send message to {}: {}", chatId, e.getMessage());
            return null;
        }
    }

    /** В режиме VPN2_ISOLATED убираем кнопки-ссылки в основной бот (egcUrl): остальные кнопки ряда остаются, пустые ряды выбрасываем. */
    private List<List<InlineKeyboardButton>> withoutEgcLinks(List<List<InlineKeyboardButton>> rows) {
        if (rows == null || !vpn.isIsolated()) return rows;
        String egc = egcUrl();
        List<List<InlineKeyboardButton>> out = new ArrayList<>();
        for (List<InlineKeyboardButton> row : rows) {
            List<InlineKeyboardButton> kept = new ArrayList<>();
            for (InlineKeyboardButton b : row) {
                if (b.getUrl() != null && b.getUrl().equals(egc)) continue;
                kept.add(b);
            }
            if (!kept.isEmpty()) out.add(kept);
        }
        return out;
    }

    private void answerSilently(String callbackId) {
        AnswerCallbackQuery answer = new AnswerCallbackQuery();
        answer.setCallbackQueryId(callbackId);
        try {
            execute(answer);
        } catch (TelegramApiException e) {
            log.debug("VPN bot: failed to answer callback {}", callbackId);
        }
    }

    /** Алерт админам через основной бот (админы могли ни разу не открывать бот VPN). */
    private void alertAdmins(String html) {
        try {
            eventPublisher.publishEvent(new AnalyticsAlertEvent(this, html));
        } catch (Exception e) {
            log.warn("VPN bot: failed to publish admin alert", e);
        }
    }

    /** Ссылка в игровой бот с меткой источника: новые игроки оттуда попадают в трафик «vpnbot». */
    private String egcUrl() {
        return "https://t.me/" + appProperties.getBotUsername() + "?start=src_" + TRAFFIC_SOURCE_CODE;
    }

    private static String formatExc(long amount) {
        return String.format("%,d", amount).replace(',', ' ');
    }

    private static String escape(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
