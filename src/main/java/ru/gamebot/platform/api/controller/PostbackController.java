package ru.gamebot.platform.api.controller;

import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.gamebot.platform.domain.enums.SubmissionStatus;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.model.Quest;
import ru.gamebot.platform.domain.model.QuestSubmission;
import ru.gamebot.platform.domain.repository.AppUserRepository;
import ru.gamebot.platform.domain.repository.QuestRepository;
import ru.gamebot.platform.event.ExternalQuestApprovedEvent;
import ru.gamebot.platform.service.QuestService;
import ru.gamebot.platform.service.UserService;

/**
 * Приём постбеков от партнёрских CPA-сетей для внешних квестов с {@link Quest#isExternalAutoApprove()}.
 * Одобрение идёт через {@link QuestService#approveExternalConversion} — тот же путь начисления награды,
 * что и у обычной модерации, только без ручной проверки скриншота.
 *
 * Каждая сеть — отдельный эндпоинт (свои имена параметров/макросов), но вся общая логика
 * (поиск игрока, поиск квеста по сети+ID оффера, идемпотентность, проверка минимальной суммы
 * покупки для PURCHASE-квестов) — в одном месте, {@link #processConversion}. Добавление новой
 * сети — это новый метод-обёртка с маппингом её параметров, без дублирования логики одобрения.
 */
@Slf4j
@RestController
@RequestMapping("/api/postback")
@RequiredArgsConstructor
public class PostbackController {

    private final AppUserRepository appUserRepository;
    private final QuestRepository questRepository;
    private final QuestService questService;
    private final UserService userService;
    private final ApplicationEventPublisher eventPublisher;

    @Value("${app.actionpay-postback-token:}")
    private String actionpayToken;

    @Value("${app.admitad-postback-token:}")
    private String admitadToken;

    @Value("${app.mobidea-postback-token:}")
    private String mobideaToken;

    @Value("${app.leadgid-postback-token:}")
    private String leadgidToken;

    /** Токен лендинга «Афиша игр» (24.11.2026): лендинг принимает постбеки сетей сам и пересылает подтверждённые игровые конверсии сюда. Сети про бота ничего не знают. */
    @Value("${app.landing-postback-token:}")
    private String landingToken;

    private final ru.gamebot.platform.service.GameStageRewardService gameStageRewardService;
    private final ru.gamebot.platform.service.PartnerHoldService partnerHoldService;
    private final ru.gamebot.platform.service.GamePathService gamePathService;

    private final ru.gamebot.platform.domain.repository.LeadgidConversionRepository leadgidConversionRepository;
    private final ru.gamebot.platform.domain.repository.QuestSubmissionRepository questSubmissionRepository;
    private final ru.gamebot.platform.service.NewbieFunnelService newbieFunnelService;

    @Value("${app.adsgram-reward-token:}")
    private String adsgramRewardToken;

    @Value("${app.telega-reward-token:}")
    private String telegaRewardToken;

    private final ru.gamebot.platform.service.FlyerService flyerService;
    private final ru.gamebot.platform.bot.GamePlatformBot gamePlatformBot;

    /** Адрес, с которого Flyer шлёт вебхуки (из документации Flyer); можно переопределить app.flyer-webhook-ips (через запятую). */
    @Value("${app.flyer-webhook-ips:192.146.138.60}")
    private String flyerWebhookIps;

    /**
     * Вебхук Flyer (18.12.2026): событие new_status по заданию (подписка «с проверкой»): complete / incomplete / abort. Payload сам по себе ничего не начисляет:
     * по complete бот заново спрашивает у Flyer список оплаченных заданий игрока (дубли отсекает signature); запомненное ожидающее задание начисляется
     * по записанной цене только если запрос пришёл с адреса Flyer. abort / incomplete - убираем запомненное ожидающее задание.
     */
    @PostMapping("/flyer")
    public ResponseEntity<Map<String, Boolean>> flyerWebhook(@RequestBody(required = false) Map<String, Object> body,
                                                              jakarta.servlet.http.HttpServletRequest request) {
        try {
            String type = body == null ? null : String.valueOf(body.get("type"));
            if (!"new_status".equals(type)) return ResponseEntity.ok(Map.of("status", true));
            Object dataObj = body.get("data");
            if (!(dataObj instanceof Map<?, ?> data)) return ResponseEntity.ok(Map.of("status", true));
            String status = String.valueOf(data.get("status"));
            String signature = data.get("signature") == null ? null : String.valueOf(data.get("signature"));
            Long userId = data.get("user_id") instanceof Number n ? n.longValue() : null;
            String fwd = request.getHeader("X-Forwarded-For");
            String ip = fwd != null && !fwd.isBlank() ? fwd.split(",")[0].trim() : request.getRemoteAddr();
            boolean fromFlyer = java.util.Arrays.stream(flyerWebhookIps.split(",")).map(String::trim).anyMatch(ip::equals);
            log.info("[Flyer] webhook new_status={} user={} signature={} ip={} trusted={}", status, userId, signature, ip, fromFlyer);
            if ("complete".equalsIgnoreCase(status)) {
                gamePlatformBot.flyerWebhookComplete(userId, signature, fromFlyer);
            } else if (("abort".equalsIgnoreCase(status) || "incomplete".equalsIgnoreCase(status)) && signature != null && fromFlyer) {
                flyerService.dropPending(signature);
            }
        } catch (Exception e) {
            log.error("[Flyer] webhook processing failed", e);
        }
        return ResponseEntity.ok(Map.of("status", true));
    }

    @GetMapping("/actionpay")
    public ResponseEntity<String> actionPay(
            @RequestParam(required = false) String token,
            @RequestParam(required = false) String subaccount,
            @RequestParam(required = false) String event,
            @RequestParam(required = false) String uniqueid,
            @RequestParam(required = false) String offer,
            @RequestParam(required = false) String payment) {

        if (!isValidToken(token, actionpayToken)) {
            log.warn("[ActionPay] Postback rejected: bad token");
            return ResponseEntity.status(403).body("forbidden");
        }
        if (!"accepted".equalsIgnoreCase(event)) {
            log.info("[ActionPay] Postback ignored, event={}, subaccount={}", event, subaccount);
            return ResponseEntity.ok("ignored");
        }

        return processConversion("actionpay", subaccount, offer, uniqueid, payment);
    }

    /**
     * Параметры сверены с личным кабинетом Admitad («Инструменты» → «Код оптимизации», макросы
     * в квадратных скобках [[...]]): subid — наш идентификатор, offer_id — ID программы, order_id —
     * номер заказа (уникальный ID конверсии, для логов), order_sum — сумма заказа покупателя
     * (используется для порога PURCHASE-квестов, НЕ путать с payment_sum — это наша комиссия),
     * payment_status — new/approved/declined/pending.
     */
    @GetMapping("/admitad")
    public ResponseEntity<String> admitad(
            @RequestParam(required = false) String token,
            @RequestParam(required = false) String subid,
            @RequestParam(value = "payment_status", required = false) String paymentStatus,
            @RequestParam(value = "order_id", required = false) String orderId,
            @RequestParam(value = "offer_id", required = false) String offerId,
            @RequestParam(value = "order_sum", required = false) String orderSum) {

        if (!isValidToken(token, admitadToken)) {
            log.warn("[Admitad] Postback rejected: bad token");
            return ResponseEntity.status(403).body("forbidden");
        }
        if (!"approved".equalsIgnoreCase(paymentStatus)) {
            log.info("[Admitad] Postback ignored, payment_status={}, subid={}", paymentStatus, subid);
            return ResponseEntity.ok("ignored");
        }

        return processConversion("admitad", subid, offerId, orderId, orderSum);
    }

    /**
     * Постбек Mobidea (CPI-офферы): сервер-сервер GET. Имена параметров в кабинете Mobidea могут отличаться, поэтому читаем несколько вероятных
     * вариантов каждого: наш идентификатор (pub_click_id, он же Telegram ID игрока - подставляется в ссылку вместо {TG_ID}), ID оффера, сумму выплаты,
     * статус. Конверсии со статусом rejected/declined/reversed/cancelled игнорируются. Перед боевым запуском сверить макросы с кабинетом
     * (Postback URL) и сделать тестовую конверсию.
     */
    @GetMapping("/mobidea")
    public ResponseEntity<String> mobidea(@RequestParam Map<String, String> params) {
        if (!isValidToken(params.get("token"), mobideaToken)) {
            log.warn("[Mobidea] Postback rejected: bad token");
            return ResponseEntity.status(403).body("forbidden");
        }
        log.info("[Mobidea] incoming params: {}", params);
        String status = firstNonBlank(params, "status", "conversion_status", "state");
        if (status != null && java.util.Set.of("rejected", "declined", "reversed", "cancelled", "canceled", "fraud", "pending")
                .contains(status.trim().toLowerCase())) {
            log.info("[Mobidea] Postback ignored, status={}, params={}", status, params);
            return ResponseEntity.ok("ignored");
        }
        return processConversion("mobidea",
                firstNonBlank(params, "pub_click_id", "click_id", "clickid", "subid", "sub_id"),
                firstNonBlank(params, "offer_id", "offerid", "offer"),
                firstNonBlank(params, "transaction_id", "conversion_id", "txid", "order_id"),
                firstNonBlank(params, "payout", "revenue", "commission", "amount"));
    }

    /**
     * Постбек LeadGid (20.11.2026): конверсия по офферам банков (ОТП, ВТБ, Альфа, Фора, ПСБ, УБРиР, Совкомбанк). Метка заявки приходит в SubID 4 (ссылка бота ведёт на витрину с ?sid=номер заявки,
     * витрина кладёт его в aff_sub4). Имена макросов LeadGid неизвестны наверняка, поэтому читаем несколько вероятных вариантов каждого параметра и сохраняем ВСЕ параметры запроса
     * (поле raw), чтобы свериться с кабинетом по первой реальной конверсии. Ничего не начисляется автоматически: модераторам и админам уходит сообщение (кнопка «Начислить» - существующий mod:pbonus).
     * Повтор того же статуса той же конверсии игнорируется. Эндпоинт без токена (LEADGID_POSTBACK_TOKEN) отвечает 403.
     */
    @GetMapping("/leadgid")
    public ResponseEntity<String> leadgid(@RequestParam Map<String, String> params) {
        if (!isValidToken(params.get("token"), leadgidToken)) {
            log.warn("[LeadGid] Postback rejected: bad token");
            return ResponseEntity.status(403).body("forbidden");
        }
        try {
            log.info("[LeadGid] incoming params: {}", params);
            String statusRaw = firstNonBlank(params, "status", "conversion_status", "state", "goal_status");
            String norm = normalizeLeadgidStatus(statusRaw);
            String sub = firstNonBlank(params, "aff_sub4", "sub4", "subid4", "sub_id4", "sub_id_4", "aff_sub_4", "subid_4", "s4");
            String externalId = firstNonBlank(params, "lead_id", "conversion_id", "conversion", "transaction_id", "order_id", "id", "tid");
            if (externalId != null && leadgidConversionRepository.existsByExternalIdAndStatusNorm(externalId, norm)) {
                return ResponseEntity.ok("duplicate");
            }
            ru.gamebot.platform.domain.model.LeadgidConversion c = new ru.gamebot.platform.domain.model.LeadgidConversion();
            c.setStatus(cutTo(statusRaw, 40));
            c.setStatusNorm(norm);
            c.setOfferId(cutTo(firstNonBlank(params, "offer_id", "offerid", "offer"), 32));
            c.setPayout(cutTo(firstNonBlank(params, "payout", "amount", "revenue", "sum", "commission"), 32));
            c.setExternalId(cutTo(externalId, 64));
            c.setSubmissionId(digitsToLong(sub));
            StringBuilder raw = new StringBuilder();
            for (Map.Entry<String, String> e : params.entrySet()) {
                if ("token".equals(e.getKey())) continue;
                if (raw.length() > 0) raw.append('&');
                raw.append(e.getKey()).append('=').append(e.getValue());
            }
            c.setRaw(cutTo(raw.toString(), 2000));
            leadgidConversionRepository.save(c);
            try {
                questService.syncLeadgidHold(c.getSubmissionId(), norm);
            } catch (Exception e) {
                log.warn("[LeadGid] hold sync failed for submission {}", c.getSubmissionId(), e);
            }
            eventPublisher.publishEvent(new ru.gamebot.platform.event.LeadgidConversionEvent(this, c.getId()));
            return ResponseEntity.ok("ok");
        } catch (Exception e) {
            log.error("[LeadGid] Postback processing failed, params={}", params, e);
            return ResponseEntity.ok("error");
        }
    }

    /**
     * Сигналы витрины банков (23.11.2026): страница karty-bonus.pages.dev по ссылке из бота (?sid=номер заявки) сообщает, что человек открыл страницу (e=view), раскрыл карточку (e=card)
     * или нажал на оффер (e=click). Витрина пересылает это сюда через свою функцию (токен лежит у неё в настройках, у посетителя его нет). В воронку новичка пишется один шаг на игрока;
     * ничего не начисляется и игроку не отправляется. Неизвестные заявки и значения игнорируются.
     */
    /** Уведомление админам о постбеке игрового партнёра (03.12.2026): афиша игр пересылает сюда каждый постбек с верным ключом сети
     *  (ожидает / подтверждено / отклонено). Ничего не начисляет: награду по-прежнему выдаёт /landing-offer. */
    @GetMapping("/landing-notify")
    public ResponseEntity<String> landingNotify(@RequestParam Map<String, String> params) {
        if (!isValidToken(params.get("token"), landingToken)) {
            log.warn("[LandingNotify] rejected: bad token");
            return ResponseEntity.status(403).body("forbidden");
        }
        try {
            Map<String, String> fields = new java.util.HashMap<>();
            for (String k : new String[]{"status", "tg", "program", "action", "payout", "id", "reward"}) {
                String v = params.get(k);
                if (v != null) fields.put(k, cutTo(v, 200));
            }
            eventPublisher.publishEvent(new ru.gamebot.platform.event.LandingPostbackEvent(this, fields));
            return ResponseEntity.ok("ok");
        } catch (Exception e) {
            log.warn("[LandingNotify] failed: {}", e.getMessage());
            return ResponseEntity.ok("error");
        }
    }

    /** Афиша игр (09.12.2026): партнёр сообщил, что действие игрока на проверке (state=hold) или отклонено (state=declined). Только учёт строки «Ждёт подтверждения партнёра»: ничего не начисляет. */
    @GetMapping("/landing-hold")
    public ResponseEntity<String> landingHold(@RequestParam Map<String, String> params) {
        if (!isValidToken(params.get("token"), landingToken)) {
            log.warn("[LandingHold] rejected: bad token");
            return ResponseEntity.status(403).body("forbidden");
        }
        try {
            String pathOffer = String.valueOf(params.get("offer")).split("_")[0];
            if ("declined".equals(params.get("state")) && ru.gamebot.platform.service.GamePathService.game(pathOffer) != null) {
                gamePathService.decline(params.get("subid"), pathOffer);
                if ((pathOffer + "_login").equals(params.get("offer"))) return ResponseEntity.ok("ok");   // вход уже оплачен заранее, строки ожидания нет
            }
            return ResponseEntity.ok(partnerHoldService.handle(params.get("state"), params.get("subid"), params.get("offer"), params.get("id")));
        } catch (Exception e) {
            log.warn("[LandingHold] failed: {}", e.getMessage());
            return ResponseEntity.ok("error");
        }
    }

    @GetMapping("/landing-offer")
    public ResponseEntity<String> landingOffer(@RequestParam Map<String, String> params) {
        ResponseEntity<String> result = landingOfferPay(params);
        if (result.getStatusCode().is2xxSuccessful() && "ok".equals(result.getBody())) {
            partnerHoldService.release("landing", params.get("id"));   // партнёр подтвердил: строка «ждёт подтверждения» исчезает, деньги уже на балансе
        }
        return result;
    }

    private ResponseEntity<String> landingOfferPay(Map<String, String> params) {
        if (!isValidToken(params.get("token"), landingToken)) {
            log.warn("[LandingOffer] Postback rejected: bad token");
            return ResponseEntity.status(403).body("forbidden");
        }
        // subid = Telegram ID игрока, offer = ключ оффера квеста (rodina, sacralium), id = ID действия в сети (для лога). Размер выплаты лендинг уже проверил.
        if ("sacralium1".equals(params.get("offer")) || "sacralium1_ru".equals(params.get("offer"))) {   // промежуточный этап: начисление без закрытия квеста
            try {
                return ResponseEntity.ok(gameStageRewardService.paySacraliumStage1(params.get("subid"), "sacralium1_ru".equals(params.get("offer"))));
            } catch (Exception e) {
                log.error("[LandingOffer] sacralium stage 1 failed, subid={}", params.get("subid"), e);
                return ResponseEntity.ok("error");
            }
        }
        String offer = String.valueOf(params.get("offer"));
        if (offer.equals("rodina") || offer.startsWith("rodina_")) {   // «Родина РП»: каждый шаг оплачивается отдельно; «rodina» без шага - прежнее имя цели «Активный игрок»
            try {
                return ResponseEntity.ok(gameStageRewardService.payRodinaStage(params.get("subid"),
                        offer.equals("rodina") ? "active" : offer.substring("rodina_".length()), params.get("id")));
            } catch (Exception e) {
                log.error("[LandingOffer] {} failed, subid={}", offer, params.get("subid"), e);
                return ResponseEntity.ok("error");
            }
        }
        if (offer.startsWith("amazing_") || offer.startsWith("arizona_") || offer.startsWith("throne_") || offer.startsWith("lostark_") || offer.startsWith("archeage_") || offer.startsWith("allods_") || offer.startsWith("atomicheart_") || offer.startsWith("perfectworld_") || offer.startsWith("warface_")) {   // «Амазинг Онлайн» и «Аризона РП»: каждая цель оплачивается отдельно (amazing_quests, arizona_org и т.п.)
            try {
                return ResponseEntity.ok(gameStageRewardService.payStage(offer.substring(0, offer.indexOf('_')), params.get("subid"), offer.substring(offer.indexOf('_') + 1), params.get("id")));
            } catch (Exception e) {
                log.error("[LandingOffer] {} failed, subid={}", offer, params.get("subid"), e);
                return ResponseEntity.ok("error");
            }
        }
        String ruBase = offer.endsWith("_ru") ? offer.substring(0, offer.length() - 3) : null;
        if (ruBase != null && ru.gamebot.platform.service.GameStageRewardService.RUSSIA_EXTRAS.containsKey(ruBase)) {   // Россия: обычное одобрение квеста и разовая доплата
            ResponseEntity<String> approved = processConversion("landing", params.get("subid"), ruBase, params.get("id"), null);
            if (!"ok".equals(approved.getBody())) return approved;
            try {
                return ResponseEntity.ok(gameStageRewardService.payRussiaExtra(params.get("subid"), ruBase));
            } catch (Exception e) {
                log.error("[LandingOffer] {} RU extra failed, subid={}", ruBase, params.get("subid"), e);
                return ResponseEntity.ok("extra error");
            }
        }
        return processConversion("landing", params.get("subid"), params.get("offer"), params.get("id"), null);
    }

    @GetMapping("/landing")
    public ResponseEntity<String> landing(@RequestParam Map<String, String> params) {
        if (!isValidToken(params.get("token"), leadgidToken)) {
            return ResponseEntity.status(403).body("forbidden");
        }
        try {
            Long sid = digitsToLong(params.get("sid"));
            String step = switch (String.valueOf(params.get("e"))) {
                case "view" -> ru.gamebot.platform.service.NewbieFunnelService.LP_VIEW;
                case "card" -> ru.gamebot.platform.service.NewbieFunnelService.LP_CARD;
                case "click" -> ru.gamebot.platform.service.NewbieFunnelService.LP_CLICK;
                default -> null;
            };
            if (sid == null || step == null) return ResponseEntity.ok("ignored");
            QuestSubmission sub = questSubmissionRepository.findById(sid).orElse(null);
            if (sub == null || sub.getUser() == null) return ResponseEntity.ok("ignored");
            newbieFunnelService.log(sub.getUser().getTelegramId(), step);
            return ResponseEntity.ok("ok");
        } catch (Exception e) {
            log.warn("[Landing] signal failed, params={}: {}", params, e.getMessage());
            return ResponseEntity.ok("error");
        }
    }

    /** Статус LeadGid (английский или русский) к одному из PENDING / APPROVED / REJECTED / UNKNOWN. */
    private static String normalizeLeadgidStatus(String raw) {
        if (raw == null) return ru.gamebot.platform.domain.model.LeadgidConversion.UNKNOWN;
        String s = raw.trim().toLowerCase();
        if (s.contains("reject") || s.contains("declin") || s.contains("cancel") || s.contains("fraud") || s.contains("trash") || s.contains("denied") || s.contains("refus") || s.contains("отклон")) {
            return ru.gamebot.platform.domain.model.LeadgidConversion.REJECTED;
        }
        // «Подлежит оплате» в кабинете LeadGid = банк подтвердил: payable / approved / confirmed / paid
        if (s.contains("approv") || s.contains("confirm") || s.contains("accept") || s.contains("paid") || s.contains("payable") || s.contains("success") || s.contains("complet")
                || s.contains("подтверж") || s.contains("одобр") || s.contains("оплат")) {
            return ru.gamebot.platform.domain.model.LeadgidConversion.APPROVED;
        }
        if (s.contains("hold") || s.contains("pend") || s.contains("wait") || s.contains("review") || s.contains("moder") || s.contains("check") || s.contains("new")
                || s.contains("провер") || s.contains("ожид")) {
            return ru.gamebot.platform.domain.model.LeadgidConversion.PENDING;
        }
        return ru.gamebot.platform.domain.model.LeadgidConversion.UNKNOWN;
    }

    private static String cutTo(String v, int n) {
        if (v == null) return null;
        return v.length() <= n ? v : v.substring(0, n);
    }

    /** Первые цифры строки как число («10106» или «S10106»); null, если цифр нет. */
    private static Long digitsToLong(String v) {
        if (v == null) return null;
        String d = v.replaceAll("[^0-9]", "");
        if (d.isEmpty() || d.length() > 18) return null;
        try {
            return Long.parseLong(d);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String firstNonBlank(Map<String, String> params, String... keys) {
        for (String key : keys) {
            String v = params.get(key);
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return null;
    }

    /**
     * Reward URL для рекламных постов AdsGram в самом боте (не мини-апп). В отличие от actionpay/admitad
     * это НЕ сервер-сервер вызов — сюда переходит реальный браузер игрока после клика по "Забрать награду",
     * поэтому ответ — читаемый HTML, а не голый текст. AdsGram не документирует точное имя параметра
     * с ID игрока в финальном редиректе — логируем все параметры целиком, чтобы свериться с реальностью
     * при первом тестовом проходе (см. память проекта / план фичи), и пробуем несколько вероятных имён.
     * Награда начисляется только если у игрока есть непросроченный "ожидающий показ"
     * ({@link UserService#markAdRequested}) — сам по себе токен в URL не секрет для конкретного игрока
     * (Telegram ID не является тайной), это вторая линия защиты от прямого вызова эндпоинта.
     */
    @GetMapping(value = "/adsgram", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> adsgramReward(@RequestParam Map<String, String> params) {
        if (!isValidToken(params.get("token"), adsgramRewardToken)) {
            log.warn("[AdsgramReward] Postback rejected: bad token");
            return ResponseEntity.status(403).body(rewardPage(UserService.AdRewardResult.NOT_GRANTED));
        }
        log.info("[AdsgramReward] incoming params: {}", params);

        Long telegramId = parseFirstLong(params, "tgid", "userid", "user_id", "uid");
        UserService.AdRewardResult result = telegramId == null
                ? UserService.AdRewardResult.NOT_GRANTED
                : userService.claimPendingAdReward(telegramId, UserService.AdRewardSource.ADSGRAM);
        if (!result.granted()) {
            log.warn("[AdsgramReward] Reward not granted (telegramId={}, params={})", telegramId, params);
        }
        return ResponseEntity.ok(rewardPage(result));
    }

    /** Тот же паттерн, что и adsgramReward — Telega.io зовёт GET на этот URL при наступлении REWARD-события
     * в мини-аппе, [userid] в примере из их формы (docs всплывающая подсказка "What is a Reward URL?")
     * заменяется реальным Telegram ID. Реиспользует тот же UserService.claimPendingAdReward/markAdRequested,
     * что и бот-реклама AdsGram — источник рекламы (какая именно сеть) для лимита/защиты не важен. */
    @GetMapping(value = "/telega", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> telegaReward(@RequestParam Map<String, String> params) {
        if (!isValidToken(params.get("token"), telegaRewardToken)) {
            log.warn("[TelegaReward] Postback rejected: bad token");
            return ResponseEntity.status(403).body(rewardPage(UserService.AdRewardResult.NOT_GRANTED));
        }
        log.info("[TelegaReward] incoming params: {}", params);

        Long telegramId = parseFirstLong(params, "userid", "user_id", "tgid", "uid");
        UserService.AdRewardResult result = telegramId == null
                ? UserService.AdRewardResult.NOT_GRANTED
                : userService.claimPendingAdReward(telegramId, UserService.AdRewardSource.TELEGA);
        if (!result.granted()) {
            log.warn("[TelegaReward] Reward not granted (telegramId={}, params={})", telegramId, params);
        }
        return ResponseEntity.ok(rewardPage(result));
    }

    private Long parseFirstLong(Map<String, String> params, String... keys) {
        for (String key : keys) {
            String raw = params.get(key);
            if (raw != null && !raw.isBlank()) {
                try {
                    return Long.parseLong(raw.trim());
                } catch (NumberFormatException ignored) {
                    // пробуем следующее имя параметра
                }
            }
        }
        return null;
    }

    private String rewardPage(UserService.AdRewardResult result) {
        String message;
        if (!result.granted()) {
            message = "Не удалось начислить награду — попробуйте посмотреть рекламу заново.";
        } else if (result.wheelSpin()) {
            message = "✅ Просмотр засчитан! Спин рекламного колеса ждёт вас в мини-приложении.";
        } else if (result.milestoneBonus() > 0) {
            message = "✅ Награда начислена! +" + result.totalExc() + " EXC (включая бонус за "
                    + result.viewsToday() + "/" + result.dailyCap() + " просмотров сегодня)";
        } else {
            message = "✅ Награда начислена! +" + result.totalExc() + " EXC";
        }
        return "<html><body style=\"font-family:sans-serif;text-align:center;padding:40px\">"
                + message + "<br><br><a href=\"https://t.me/invitetogamebot\">Вернуться в бота</a>"
                + "</body></html>";
    }

    private boolean isValidToken(String provided, String expected) {
        return expected != null && !expected.isBlank() && expected.equals(provided);
    }

    private ResponseEntity<String> processConversion(String network, String subaccount, String offer,
                                                       String externalId, String paymentRaw) {
        if (subaccount == null || subaccount.isBlank()) {
            return ResponseEntity.badRequest().body("missing subaccount");
        }
        // код игрока (RefCode, с 03.12.2026) или Telegram ID из старых ссылок
        Long parsedId = ru.gamebot.platform.service.RefCode.telegramIdOf(subaccount);
        if (parsedId == null) {
            log.warn("[{}] Postback rejected: subaccount is not a telegram id: {}", network, subaccount);
            return ResponseEntity.badRequest().body("bad subaccount");
        }
        long telegramId = parsedId;

        AppUser user = appUserRepository.findByTelegramId(telegramId).orElse(null);
        if (user == null) {
            log.warn("[{}] Postback: user not found for telegramId={}", network, telegramId);
            return ResponseEntity.ok("user not found");
        }

        if (offer == null || offer.isBlank()) {
            log.warn("[{}] Postback rejected: missing offer id, subaccount={}", network, subaccount);
            return ResponseEntity.badRequest().body("missing offer");
        }
        Quest quest = questRepository
                .findFirstByExternalAutoApproveTrueAndActiveTrueAndExternalNetworkAndExternalOfferId(network, offer.trim())
                .orElse(null);
        if (quest == null) {
            log.error("[{}] Postback received for unknown/inactive offer id={}, subaccount={}", network, offer, subaccount);
            return ResponseEntity.ok("no active quest for this offer");
        }

        Long paymentRub = parsePaymentRub(paymentRaw);

        QuestSubmission existing = questService.getLatestSubmission(user, quest);
        boolean alreadyApproved = existing != null && existing.getStatus() == SubmissionStatus.APPROVED;

        QuestSubmission submission = questService.approveExternalConversion(user, quest, paymentRub);
        if (submission == null) {
            log.info("[{}] Postback below minimum payment threshold, telegramId={}, offer={}, payment={}",
                    network, telegramId, offer, paymentRaw);
            return ResponseEntity.ok("below minimum payment");
        }

        log.info("[{}] Postback processed for telegramId={}, externalId={}, submissionId={}, alreadyApproved={}",
                network, telegramId, externalId, submission.getId(), alreadyApproved);

        if (!alreadyApproved) {
            eventPublisher.publishEvent(new ExternalQuestApprovedEvent(this, submission.getId()));
        }

        return ResponseEntity.ok("ok");
    }

    private Long parsePaymentRub(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Math.round(Double.parseDouble(raw.trim().replace(",", ".")));
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
