package ru.gamebot.platform.api.controller;

import java.io.IOException;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import ru.gamebot.platform.api.dto.MyQuestDto;
import ru.gamebot.platform.util.DurationFormatter;
import ru.gamebot.platform.api.dto.QuestActionResponseDto;
import ru.gamebot.platform.api.dto.QuestDetailDto;
import ru.gamebot.platform.api.dto.QuestDto;
import ru.gamebot.platform.bot.GamePlatformBot;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.model.Quest;
import ru.gamebot.platform.domain.model.QuestSubmission;
import ru.gamebot.platform.domain.repository.AppUserRepository;
import ru.gamebot.platform.service.BrawlQuestVerificationService;
import ru.gamebot.platform.service.QuestActionStatus;
import ru.gamebot.platform.service.QuestService;
import ru.gamebot.platform.service.TelegramFileService;

@Slf4j
@RestController
@RequestMapping("/api/quests")
@RequiredArgsConstructor
public class QuestController {

    private static final DateTimeFormatter ISO_FMT = DateTimeFormatter.ISO_LOCAL_DATE_TIME;

    /** Обложки игр в памяти: file_id -> байты (десяток картинок по ~100 КБ). */
    private static final java.util.concurrent.ConcurrentHashMap<String, byte[]> GAME_PHOTO_CACHE = new java.util.concurrent.ConcurrentHashMap<>();
    private static final int GAME_PHOTO_CACHE_MAX = 64;

    private final QuestService questService;
    private final ru.gamebot.platform.service.WithdrawBudgetService withdrawBudgetService;
    private final ru.gamebot.platform.service.UgcPilotService ugcPilotService;
    private final AppUserRepository appUserRepository;
    private final ru.gamebot.platform.domain.repository.QuestSubmissionRepository questSubmissionRepository;
    private final TelegramFileService telegramFileService;
    private final GamePlatformBot gamePlatformBot;
    private final BrawlQuestVerificationService brawlQuestVerificationService;
    private final ru.gamebot.platform.service.ClashRoyaleQuestVerificationService clashRoyaleQuestVerificationService;
    private final ru.gamebot.platform.service.QuestRewardBoostService questRewardBoostService;
    private final ru.gamebot.platform.service.GameCatalogService gameCatalogService;
    private final ru.gamebot.platform.service.GameCoverService gameCoverService;
    private final ru.gamebot.platform.service.UserService userService;
    private final ru.gamebot.platform.service.SinkShopService sinkShopService;
    private final ru.gamebot.platform.service.SponsoredQuestsService sponsoredQuestsService;
    private final ru.gamebot.platform.service.PartnerQuestFunnelService partnerQuestFunnelService;
    private final ru.gamebot.platform.config.AppProperties appProperties;
    private final ru.gamebot.platform.service.SponsorBalanceService sponsorBalanceService;
    private final ru.gamebot.platform.service.SquadService squadService;
    private final ru.gamebot.platform.service.GamePathService gamePathService;

    /** Награда для списка «Мои квесты» — там вперемешку активные и уже закрытые заявки, поэтому недельное
     *  снижение (правило 3.4) сюда НЕ подмешиваем: для уже одобренного квеста цифра «как если бы брали
     *  сейчас» была бы ложью о том, сколько реально начислили. Для обычных квестов — номинал; для
     *  repeatableNoCooldownEligible (пилот "квесты без стен") — сумма за следующее прохождение по кривой
     *  убывания. user == null (гость) — просто базовая цена. Показ ДО взятия — displayRewardCoins ниже. */
    private long historyRewardCoins(AppUser user, Quest quest) {
        return user != null && quest.isRepeatableNoCooldownEligible()
                ? questService.computeReward(user, quest).coins()
                : quest.getRewardCoins();
    }

    private static final QuestService.WeeklyLimitStatus NO_WEEKLY_LIMIT = new QuestService.WeeklyLimitStatus(0, 0, false);

    /** Недельный лимит (правило 3.4) для показа игроку. Считается по игре+категории, а квестов в списке
     *  десятки — cache живёт один запрос и не даёт делать десятки одинаковых COUNT. Гостю и квестам с
     *  собственной кривой убывания (repeatableNoCooldown + потолок окна) лимит не показываем и в кэш
     *  их не кладём — иначе один такой квест "отравил" бы кэш всей игры+категории. */
    private QuestService.WeeklyLimitStatus weeklyStatus(Map<String, QuestService.WeeklyLimitStatus> cache, AppUser user, Quest quest) {
        if (user == null || (quest.isRepeatableNoCooldownEligible() && quest.getTargetPeriodCeiling() != null)) {
            return NO_WEEKLY_LIMIT;
        }
        return cache.computeIfAbsent(quest.getGameName() + "|" + quest.getCategory(),
                key -> questService.weeklyLimitStatus(user, quest));
    }

    /** Награда для показа ДО взятия квеста: у обычных квестов — номинал, вдвое меньше, если недельный
     *  лимит уже исчерпан (иначе игрок видел бы 1500, а получал 750 без объяснений). */
    private long displayRewardCoins(AppUser user, Quest quest, QuestService.WeeklyLimitStatus weekly) {
        if (user == null) {
            return quest.getRewardCoins();
        }
        if (quest.isRepeatableNoCooldownEligible()) {
            return questService.computeReward(user, quest).coins();
        }
        return weekly.reached() ? QuestService.diminishedCoins(quest.getRewardCoins()) : quest.getRewardCoins();
    }

    /** Числовой прогресс для авто-верифицируемого квеста — тот же расчёт, что и в GamePlatformBot.autoVerifyProgressLabel,
     *  но без готового текста: фронтенд Mini App рисует прогресс сам (бар/проценты), не текстовой строкой. */
    private record AutoVerifyProgress(Integer progress, Integer target) {
        static final AutoVerifyProgress NONE = new AutoVerifyProgress(null, null);
    }

    private AutoVerifyProgress computeAutoVerifyProgress(Quest quest, QuestSubmission submission) {
        if (submission == null) {
            return AutoVerifyProgress.NONE;
        }
        if (quest.getBrawlVerifyType() != null) {
            boolean measured = !quest.getBrawlVerifyType().usesProfileBaseline()
                    || submission.getBrawlBaselineTrophies() != null;
            return new AutoVerifyProgress(measured ? submission.getBrawlProgressCount() : null, quest.getBrawlTargetCount());
        }
        if (quest.getClashVerifyType() != null) {
            boolean measured = submission.getClashBaselineValue() != null;
            return new AutoVerifyProgress(measured ? submission.getClashProgressCount() : null, quest.getClashTargetCount());
        }
        if (quest.getClashRoyaleVerifyType() != null) {
            boolean measured = submission.getClashRoyaleBaselineValue() != null;
            return new AutoVerifyProgress(measured ? submission.getClashRoyaleProgressCount() : null, quest.getClashRoyaleTargetCount());
        }
        if (quest.getDotaVerifyType() != null) {
            return new AutoVerifyProgress(submission.getDotaBestValue(), quest.getDotaTargetCount());
        }
        if (quest.getCs2VerifyType() != null) {
            boolean measured = submission.getCs2BaselineValue() != null;
            return new AutoVerifyProgress(measured ? submission.getCs2ProgressCount() : null, quest.getCs2TargetCount());
        }
        if (quest.getPubgVerifyType() != null) {
            return new AutoVerifyProgress(submission.getPubgProgressCount(), quest.getPubgTargetCount());
        }
        return AutoVerifyProgress.NONE;
    }

    @GetMapping
    public List<QuestDto> quests(
            @RequestParam(required = false) String game,
            @RequestParam(required = false) String category,
            @AuthenticationPrincipal Long telegramId) {
        var quests = new java.util.ArrayList<>((game != null && !game.isBlank())
                ? (category != null ? questService.findActiveByGameNameAndCategory(game, category)
                                    : questService.findActiveByGameName(game))
                : (category != null ? questService.findByCategory(category)
                                    : questService.findActiveQuests()));
        // Квесты «подпишись на канал» (спонсор) сдаются только в боте (кнопка «Я подписался»), в мини-апп их не показываем
        quests.removeIf(q -> q.getChannelCheckChatId() != null);
        // Новые квесты сверху — та же логика, что и в sendQuestList в боте (см. Quest.isEffectivelyNew).
        quests.sort(java.util.Comparator.comparing(Quest::isEffectivelyNew, java.util.Comparator.reverseOrder())
                .thenComparing(Quest::getTitle, String.CASE_INSENSITIVE_ORDER));

        Map<Long, String> statusByQuestId = new HashMap<>();
        AppUser currentUser = telegramId != null ? appUserRepository.findByTelegramId(telegramId).orElse(null) : null;
        if (currentUser != null) {
            for (QuestSubmission s : questService.getUserSubmissions(currentUser)) {
                // Отменённая заявка = «не брал» (как в боте): статус «Отменён» на карточке сбивал с толку
                if (s.getStatus() == ru.gamebot.platform.domain.enums.SubmissionStatus.CANCELLED) continue;
                statusByQuestId.putIfAbsent(s.getQuest().getId(), s.getStatus().name());
            }
        }

        // У квестов игр, переведённых на FLAT-режим (CS2/Dota 2/PUBG и т.п.), поле category в БД
        // часто остаётся заполнено ещё со времён деления на Лёгкие/Средние/Сложные — сама награда
        // уже единая (см. аудит наградной политики), но без этой правки мини-апп всё равно рисовал бы
        // устаревшие заголовки категорий. Обнуляем category в DTO для таких игр, не трогая базу.
        Map<String, Boolean> flatByGame = new HashMap<>();
        Map<String, QuestService.WeeklyLimitStatus> weeklyCache = new HashMap<>();
        return quests.stream().map(q -> QuestDto.builder()
                .id(q.getId())
                .title(q.getTitle())
                .description(q.getDescription())
                .gameName(q.getGameName())
                .category(flatByGame.computeIfAbsent(q.getGameName(), gameCatalogService::isFlat) ? null : q.getCategory())
                .platform(q.getPlatform())
                .durationDays(q.getDurationDays())
                .rewardXp(questService.scaledXp(q))
                .rewardCoins(displayRewardCoins(currentUser, q, weeklyStatus(weeklyCache, currentUser, q)))
                .sponsorReward(sponsorBalanceService.applies(q))
                .limitReward(gamePlatformBot.limitRewardLabel(q, currentUser == null ? null : currentUser.getId()))
                .ugcExcash(questService.ugcExcashActive(q))
                .rewardDiminished(weeklyStatus(weeklyCache, currentUser, q).reached())
                .weeklyLimit(weeklyStatus(weeklyCache, currentUser, q).limit())
                .ticketReward(q.getTicketReward())
                .councilOnly(q.isCouncilOnly())
                .sponsored(q.isSponsored())
                .externalAutoApprove(q.isExternalAutoApprove())
                .brawlAutoVerify(q.getBrawlVerifyType() != null || q.getClashVerifyType() != null || q.getClashRoyaleVerifyType() != null || q.getDotaVerifyType() != null || q.getCs2VerifyType() != null || q.getPubgVerifyType() != null)
                .highlightNew(q.isEffectivelyNew())
                .submissionStatus(statusByQuestId.get(q.getId()))
                .build()).toList();
    }

    @GetMapping("/games")
    public List<String> games(@AuthenticationPrincipal Long telegramId) {
        List<String> games = questService.findActiveGameNames();
        if (telegramId == null) {
            return questService.applyGamePriority(games);
        }
        return appUserRepository.findByTelegramId(telegramId)
                .map(user -> questService.sortGamesByInterest(user, games))
                .orElseGet(() -> questService.applyGamePriority(games));
    }

    /** Обложка игры для карточек в разделе квестов — тот же паттерн проксирования Telegram file_id,
     *  что и ProfileController.getAvatar. 404, если у игры не загружено фото через админку —
     *  фронтенд на этот случай показывает градиентную заглушку. */
    @GetMapping("/games/{name}/photo")
    public org.springframework.http.ResponseEntity<byte[]> gamePhoto(@PathVariable String name) {
        // Прямые return из тела метода (не лямбда в Optional.map) — return-выражение получает
        // целевой тип из объявленного ResponseEntity<byte[]> метода, а внутри лямбды Java не может
        // так же вывести тип для ResponseEntity.notFound().build() (wildcard-захват, не компилируется).
        // Своя обложка 16:9 из ресурсов (GameCoverService) важнее фото из админки: ровно встаёт в карточки мини-аппа и сайта.
        java.util.Optional<byte[]> ownCover = gameCoverService.bytesFor(name);
        if (ownCover.isPresent()) {
            return org.springframework.http.ResponseEntity.ok()
                    .contentType(org.springframework.http.MediaType.IMAGE_JPEG)
                    .cacheControl(org.springframework.http.CacheControl.maxAge(java.time.Duration.ofHours(1)))
                    .body(ownCover.get());
        }
        java.util.Optional<String> fileId = gameCatalogService.getPhotoFileId(name);
        if (fileId.isEmpty()) {
            return org.springframework.http.ResponseEntity.notFound().build();
        }
        // Кэш в памяти по file_id (27.10.2026): без него каждый запрос заново ходил в Telegram дважды (getFile + скачивание),
        // обложка грузилась 1-4 с. Новая загрузка фото даёт новый file_id, поэтому устаревания нет.
        byte[] cachedImage = GAME_PHOTO_CACHE.get(fileId.get());
        if (cachedImage != null) {
            return org.springframework.http.ResponseEntity.ok()
                    .contentType(org.springframework.http.MediaType.IMAGE_JPEG)
                    .cacheControl(org.springframework.http.CacheControl.maxAge(java.time.Duration.ofHours(24)))
                    .body(cachedImage);
        }
        try {
            byte[] image = telegramFileService.downloadFile(fileId.get());
            if (image != null && image.length > 0) {
                if (GAME_PHOTO_CACHE.size() >= GAME_PHOTO_CACHE_MAX) GAME_PHOTO_CACHE.clear();
                GAME_PHOTO_CACHE.put(fileId.get(), image);
            }
            return org.springframework.http.ResponseEntity.ok()
                    .contentType(org.springframework.http.MediaType.IMAGE_JPEG)
                    .cacheControl(org.springframework.http.CacheControl.maxAge(java.time.Duration.ofHours(24)))
                    .body(image);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return org.springframework.http.ResponseEntity.notFound().build();
        } catch (IOException e) {
            log.warn("Failed to fetch game photo for '{}'", name, e);
            return org.springframework.http.ResponseEntity.notFound().build();
        }
    }

    /** Персонализированный показ 1-2 квестов при заходе (аудит вовлечённости, 2026-09-14) — тот же
     *  подбор, что и кнопка "🎯 Квест для тебя" в боте (см. QuestService.recommendQuest). 204, если
     *  подобрать нечего (всё уже взято или на кулдауне) — фронтенд просто не показывает секцию. */
    @GetMapping("/recommended")
    public ResponseEntity<QuestDto> recommended(@AuthenticationPrincipal Long telegramId) {
        if (telegramId == null) {
            return ResponseEntity.noContent().build();
        }
        AppUser user = appUserRepository.findByTelegramId(telegramId).orElse(null);
        if (user == null) {
            return ResponseEntity.noContent().build();
        }
        Map<String, QuestService.WeeklyLimitStatus> weeklyCache = new HashMap<>();
        return questService.recommendQuest(user)
                .map(q -> ResponseEntity.ok(QuestDto.builder()
                        .id(q.getId())
                        .title(q.getTitle())
                        .description(q.getDescription())
                        .gameName(q.getGameName())
                        .category(q.getCategory())
                        .platform(q.getPlatform())
                        .durationDays(q.getDurationDays())
                        .rewardXp(questService.scaledXp(q))
                        .rewardCoins(displayRewardCoins(user, q, weeklyStatus(weeklyCache, user, q)))
                        .sponsorReward(sponsorBalanceService.applies(q))
                        .limitReward(gamePlatformBot.limitRewardLabel(q, user == null ? null : user.getId()))
                        .ugcExcash(questService.ugcExcashActive(q))
                        .rewardDiminished(weeklyStatus(weeklyCache, user, q).reached())
                        .weeklyLimit(weeklyStatus(weeklyCache, user, q).limit())
                        .ticketReward(q.getTicketReward())
                        .councilOnly(q.isCouncilOnly())
                        .sponsored(q.isSponsored())
                        .externalAutoApprove(q.isExternalAutoApprove())
                        .brawlAutoVerify(q.getBrawlVerifyType() != null || q.getClashVerifyType() != null || q.getClashRoyaleVerifyType() != null || q.getDotaVerifyType() != null || q.getCs2VerifyType() != null || q.getPubgVerifyType() != null)
                        .highlightNew(q.isEffectivelyNew())
                        .build()))
                .orElse(ResponseEntity.noContent().build());
    }

    /** Буст выходных на EXC за квесты (аудит вовлечённости, 2026-09-14) — та же информация, что уходит
     *  игрокам в канал при старте буста (см. WeeklyResetScheduler.startWeekendBoost), но для баннера
     *  в Mini App. Параллель с ReferralController.boostActive/boostMultiplier/boostEndsAt для рефералки. */
    @GetMapping("/boost")
    public ru.gamebot.platform.api.dto.QuestBoostDto boost() {
        var activeBoost = questRewardBoostService.findActiveBoost();
        return ru.gamebot.platform.api.dto.QuestBoostDto.builder()
                .active(activeBoost.isPresent())
                .multiplier(activeBoost.map(b -> 1 + b.getBoostPercent() / 100).orElse(null))
                .percent(activeBoost.map(b -> b.getBoostPercent()).orElse(null))
                .maxQuests(activeBoost.isPresent() ? ru.gamebot.platform.service.QuestRewardBoostService.MAX_BOOSTED_QUESTS_PER_USER : null)
                .endsAt(activeBoost.map(b -> b.getEndAt().toString()).orElse(null))
                .build();
    }

    /** Разделы спонсорских квестов с числом квестов и суммой «до N ₽» - персонально (выполненные игроком не входят), как в боте. */
    @GetMapping("/sponsored/overview")
    public ru.gamebot.platform.service.SponsoredQuestsService.Overview sponsoredOverview(@AuthenticationPrincipal Long telegramId) {
        AppUser user = telegramId != null ? appUserRepository.findByTelegramId(telegramId).orElse(null) : null;
        return sponsoredQuestsService.overview(user);
    }

    /** Бегущая строка в «Квестах» на сайте: последние выполненные игровые квесты за неделю, ники замаскированы. */
    @GetMapping("/recent-completed")
    public List<Map<String, Object>> recentCompleted() {
        java.time.LocalDateTime now = java.time.LocalDateTime.now();
        return questSubmissionRepository.findRecentApprovedGameQuests(now.minusDays(7), org.springframework.data.domain.PageRequest.of(0, 30)).stream()
                .filter(s -> !QuestService.isUgcQuest(s.getQuest()))
                .limit(15)
                .map(s -> {
                    Map<String, Object> item = new HashMap<>();
                    item.put("game", s.getQuest().getGameName());
                    item.put("title", s.getQuest().getTitle());
                    item.put("coins", s.getAwardedCoins() == null ? 0L : s.getAwardedCoins());
                    item.put("minutesAgo", Math.max(0, java.time.Duration.between(s.getUpdatedAt(), now).toMinutes()));
                    item.put("name", PayoutFeedController.maskNickname(s.getUser().getNickname()));
                    return item;
                })
                .toList();
    }

    /** Выбор страны на сайте (30.12.2026), как «Выбрать страну» в боте. Страна по номеру телефона главнее выбранной. */
    @PostMapping("/geo")
    public ResponseEntity<QuestActionResponseDto> chooseCountry(@RequestBody Map<String, String> body, @AuthenticationPrincipal Long telegramId) {
        AppUser user = telegramId != null ? appUserRepository.findByTelegramId(telegramId).orElse(null) : null;
        if (user == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        String country = ru.gamebot.platform.service.PhoneCountry.known(body.get("country"));
        if (country == null) {
            return ResponseEntity.ok(QuestActionResponseDto.builder().success(false).status("UNKNOWN_COUNTRY")
                    .message("Не нашли такую страну. Напиши название по-русски, например: Сербия.").build());
        }
        user.setGeoCountry(country);
        appUserRepository.save(user);
        return ResponseEntity.ok(QuestActionResponseDto.builder().success(true).status("OK").message(country).build());
    }

    @GetMapping("/sponsored")
    public List<QuestDto> sponsored(@AuthenticationPrincipal Long telegramId) {
        AppUser currentUser = telegramId != null ? appUserRepository.findByTelegramId(telegramId).orElse(null) : null;
        // Как в боте (sendSponsoredQuestList): только активные квесты; завершённая кампания пропадает у всех, в том числе у выполнивших (решение владельца 23.10.2026).
        var quests = new java.util.ArrayList<>(sponsoredQuestsService.visibleFor(currentUser, sponsoredQuestsService.activeQuests()));
        quests.sort(java.util.Comparator.comparing(ru.gamebot.platform.service.SponsoredQuestsService::isFresh, java.util.Comparator.reverseOrder()));   // новые сверху, как в боте (02.12.2026)
        Map<Long, String> statusByQuestId = new java.util.HashMap<>();
        if (currentUser != null) {
            // последние заявки по всем квестам одним запросом (03.12.2026)
            Map<Long, QuestSubmission> latest = questService.getLatestSubmissions(currentUser, quests);
            for (var q : quests) {
                // Отменённая и просроченная заявка = «не брал» (как sponsoredQuestTag в боте)
                java.util.Optional.ofNullable(latest.get(q.getId()))
                        .filter(s -> s.getStatus() != ru.gamebot.platform.domain.enums.SubmissionStatus.CANCELLED)
                        .filter(s -> !(s.getStatus() == ru.gamebot.platform.domain.enums.SubmissionStatus.DRAFT && questService.isExpired(s)))
                        .ifPresent(s -> statusByQuestId.put(q.getId(), s.getStatus().name()));
            }
        }
        Map<String, Boolean> flatByGame = new HashMap<>();
        Map<String, QuestService.WeeklyLimitStatus> weeklyCache = new HashMap<>();
        return quests.stream().map(q -> QuestDto.builder()
                .id(q.getId()).title(q.getTitle()).description(gamePlatformBot.siteDescription(q))
                .gameName(q.getGameName())
                .category(flatByGame.computeIfAbsent(q.getGameName(), gameCatalogService::isFlat) ? null : q.getCategory())
                .platform(q.getPlatform())
                .durationDays(q.getDurationDays()).rewardXp(questService.scaledXp(q))
                .rewardCoins(displayRewardCoins(currentUser, q, weeklyStatus(weeklyCache, currentUser, q)))
                .sponsorReward(sponsorBalanceService.applies(q))
                .limitReward(gamePlatformBot.limitRewardLabel(q, currentUser == null ? null : currentUser.getId()))
                .ugcExcash(questService.ugcExcashActive(q))
                .rewardDiminished(weeklyStatus(weeklyCache, currentUser, q).reached())
                .weeklyLimit(weeklyStatus(weeklyCache, currentUser, q).limit())
                .ticketReward(q.getTicketReward())
                .partnerKey(java.util.Optional.ofNullable(ru.gamebot.platform.service.PartnerMissions.forQuest(q)).map(ru.gamebot.platform.service.PartnerMission::key).orElse(null))
                .councilOnly(q.isCouncilOnly()).sponsored(true)
                .sponsorCategory(ru.gamebot.platform.service.SponsoredQuestsService.categoryOf(q))
                .gameOfferReward(gamePlatformBot.gameOfferRewardLabel(q, currentUser == null ? null : currentUser.getId()))
                .bankRewardRub(java.util.Optional.ofNullable(ru.gamebot.platform.service.PartnerMissions.forQuest(q)).map(ru.gamebot.platform.service.PartnerMission::bankRewardRub).orElse(0))
                .bonusItem(withdrawBudgetService.lockOn() ? null : java.util.Optional.ofNullable(ru.gamebot.platform.service.PartnerMissions.forQuest(q)).map(ru.gamebot.platform.service.PartnerMission::bonusItem).orElse(null))
                .externalAutoApprove(q.isExternalAutoApprove())
                .brawlAutoVerify(q.getBrawlVerifyType() != null || q.getClashVerifyType() != null || q.getClashRoyaleVerifyType() != null || q.getDotaVerifyType() != null || q.getCs2VerifyType() != null || q.getPubgVerifyType() != null)
                .highlightNew(ru.gamebot.platform.service.SponsoredQuestsService.isFresh(q))
                .submissionStatus(statusByQuestId.get(q.getId()))
                .channelCheck(q.getChannelCheckChatId() != null)
                .seatsLeft(seatsLeft(q))
                .seatsTotal(seatsTotal(q))
                .campaignClosed(q.getChannelCheckChatId() != null && questService.isChannelCampaignClosed(q))
                .build()).toList();
    }

    /** Есть выполненный квест или не истёкшая работа в процессе (DRAFT/PENDING/NEEDS_INFO) - такой квест показываем и после закрытия кампании. */
    private boolean hasDoneOrLiveSubmission(AppUser user, Quest quest) {
        if (user == null) return false;
        QuestSubmission sub = questService.getLatestSubmission(user, quest);
        if (sub == null) return false;
        var status = sub.getStatus();
        return status == ru.gamebot.platform.domain.enums.SubmissionStatus.APPROVED
                || ((status == ru.gamebot.platform.domain.enums.SubmissionStatus.DRAFT
                || status == ru.gamebot.platform.domain.enums.SubmissionStatus.PENDING
                || status == ru.gamebot.platform.domain.enums.SubmissionStatus.NEEDS_INFO) && !questService.isExpired(sub));
    }

    /** Лимит мест кампании «подпишись на канал»; null - лимита нет (или это не подписка на канал). */
    private Integer seatsTotal(Quest q) {
        if (q.getChannelCheckChatId() == null || q.getParticipantLimit() == null || q.getParticipantLimit() <= 0) {
            return null;
        }
        return ((Number) q.getParticipantLimit()).intValue();
    }

    private Integer seatsLeft(Quest q) {
        Integer total = seatsTotal(q);
        return total == null ? null : (int) Math.max(0, total - questService.countApprovedByQuest(q));
    }

    @GetMapping("/{id}")
    public ResponseEntity<?> questDetail(@PathVariable Long id, @AuthenticationPrincipal Long telegramId) {
        Quest quest;
        try {
            quest = questService.getQuest(id);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.notFound().build();
        }

        String instruction = telegramId != null
                ? questService.personalizeInstruction(quest.getInstruction(), telegramId)
                : quest.getInstruction();

        QuestDetailDto.QuestDetailDtoBuilder builder = QuestDetailDto.builder()
                .id(quest.getId())
                .title(quest.getTitle())
                .description(gamePlatformBot.siteDescription(quest))
                .instruction(gamePlatformBot.siteInstruction(quest, instruction))
                .requirements(gamePlatformBot.siteRequirements(quest))
                .gameName(quest.getGameName())
                .category(gameCatalogService.isFlat(quest.getGameName()) ? null : quest.getCategory())
                .platform(quest.getPlatform())
                .durationDays(quest.getDurationDays())
                .rewardXp(questService.scaledXp(quest))
                .rewardCoins(quest.getRewardCoins())
                .sponsorReward(sponsorBalanceService.applies(quest))
                .limitReward(gamePlatformBot.limitRewardLabel(quest, null))
                .cardSteps(gamePlatformBot.siteCardSteps(quest, null))
                .cardAbout(gamePlatformBot.siteCardAbout(quest))
                .cardHowTo(java.util.Optional.ofNullable(ru.gamebot.platform.service.GameCardGuide.of(quest.getExternalOfferId()))
                        .map(g -> g.steps().stream().map(ru.gamebot.platform.service.GameCardGuide.Step::how).toList()).orElse(null))
                .ticketReward(quest.getTicketReward())
                .councilOnly(quest.isCouncilOnly())
                .externalAutoApprove(quest.isExternalAutoApprove())
                .oneTimePerAccount(quest.isOneTimePerAccount())
                .repeatableNoCooldownEligible(quest.isRepeatableNoCooldownEligible())
                .brawlAutoVerify(quest.getBrawlVerifyType() != null || quest.getClashVerifyType() != null || quest.getClashRoyaleVerifyType() != null || quest.getDotaVerifyType() != null || quest.getCs2VerifyType() != null || quest.getPubgVerifyType() != null)
                .sponsored(quest.isSponsored())
                .channelCheck(quest.getChannelCheckChatId() != null)
                .seatsLeft(seatsLeft(quest))
                .seatsTotal(seatsTotal(quest))
                .campaignClosed(quest.getChannelCheckChatId() != null && questService.isChannelCampaignClosed(quest));

        ru.gamebot.platform.service.PartnerMission detailPm = ru.gamebot.platform.service.PartnerMissions.forQuest(quest);
        if (detailPm != null) {
            builder.bankRewardRub(detailPm.bankRewardRub()).bonusItem(withdrawBudgetService.lockOn() ? null : detailPm.bonusItem()).partnerKey(detailPm.key());
            builder.missionQuest(QuestService.isPartnerSponsored(quest) && quest.getInstruction() != null && !quest.getInstruction().isBlank());
        }

        if (telegramId != null) {
            appUserRepository.findByTelegramId(telegramId).ifPresent(user -> {
                QuestService.WeeklyLimitStatus weekly = weeklyStatus(new HashMap<>(), user, quest);
                builder.rewardCoins(displayRewardCoins(user, quest, weekly));
                builder.rewardDiminished(weekly.reached());
                builder.limitReward(gamePlatformBot.limitRewardLabel(quest, user.getId()));
                builder.cardSteps(gamePlatformBot.siteCardSteps(quest, user.getId()));
                String advance = gamePlatformBot.siteAdvanceLine(quest, user.getId());
                if (advance != null) {   // аванс - первой плашкой под наградой
                    List<String> about = new java.util.ArrayList<>();
                    about.add(advance);
                    about.addAll(gamePlatformBot.siteCardAbout(quest));
                    builder.cardAbout(about);
                }
                builder.weeklyLimit(weekly.limit());
                builder.weeklyCompleted(weekly.completed());
                if (userService.isEgcPassActive(user)) {
                    QuestService.RewardPreview egcPreview = questService.computeReward(user, quest);
                    long egcBonus = egcPreview.egcPassBonusCoins();
                    builder.egcPassBonusCoins(egcBonus);
                    builder.egcPassBonusXp(egcPreview.egcPassXpBonus());
                    builder.egcPassBoostExhausted(egcBonus <= 0 && userService.egcPassBoostRemainingThisMonth(user) <= 0);
                }
                QuestSubmission latest = questService.getLatestSubmission(user, quest);
                if (latest != null && latest.getStatus() != ru.gamebot.platform.domain.enums.SubmissionStatus.CANCELLED) {
                    // Квест банка у менеджера (как GamePlatformBot.isManagerFlowMission): без отчётов, у ОТП сразу ссылка на заявку и кнопка менеджеру
                    if (detailPm != null && latest.getMissionStep() <= 1 && latest.getCardActivatedOn() == null && latest.getPurchaseReportedOn() == null) {
                        builder.partnerManagerFlow(true);
                        try {
                            builder.processingRub(sponsoredQuestsService.isBankCardApplication(quest) ? 0 : sponsoredQuestsService.bankRub(user, java.util.List.of(quest)));
                        } catch (Exception e) {
                            log.warn("processingRub failed for quest {}", quest.getId(), e);
                        }
                        if (detailPm.applyLink() != null) builder.partnerApplyUrl(ru.gamebot.platform.service.PartnerMissions.applyLinkFor(detailPm, latest.getId())).partnerApplyHint(detailPm.applyHint());
                        String need = detailPm.applyLink() != null ? "помогите с оформлением карты" : "расскажите, что делать, пришлите ссылку";
                        String text = ru.gamebot.platform.service.ManagerMessage.buildSimple(user, "Вопрос по квесту «Миссия: " + detailPm.missionTitle() + "»", need);
                        builder.partnerManagerUrl(ru.gamebot.platform.service.ManagerMessage.link(appProperties.getSupportUsername(), text));
                    }
                    builder.submissionStatus(latest.getStatus().name());
                    builder.submissionId(latest.getId());
                    builder.moderatorComment(latest.getModeratorComment());
                    if (latest.getExpiresAt() != null) {
                        builder.expiresAt(latest.getExpiresAt().format(ISO_FMT));
                    }
                    AutoVerifyProgress progress = computeAutoVerifyProgress(quest, latest);
                    builder.autoVerifyProgress(progress.progress());
                    builder.autoVerifyTarget(progress.target());
                    if (quest.getChannelCheckChatId() != null && quest.getChannelCheckUrl() != null
                            && latest.getStatus() == ru.gamebot.platform.domain.enums.SubmissionStatus.DRAFT
                            && !questService.isExpired(latest) && !questService.isChannelCampaignClosed(quest)) {
                        builder.channelUrl(quest.getChannelCheckUrl());
                    }
                }
            });
        }

        return ResponseEntity.ok(builder.build());
    }

    private static final String UGC_CLOSED_MESSAGE = "Технические работы. Раздел UGC временно закрыт.";

    private ResponseEntity<QuestActionResponseDto> ugcClosedResponse(Long questId) {
        if (!ugcPilotService.isClosed()) return null;
        try {
            Quest q = questService.getQuest(questId);
            if (!QuestService.isUgcQuest(q) || q.isSponsored()) return null;
        } catch (IllegalArgumentException e) {
            return null;
        }
        return ResponseEntity.ok(QuestActionResponseDto.builder().success(false).status("UGC_CLOSED").message(UGC_CLOSED_MESSAGE).build());
    }

    /** Закрыт ли раздел UGC на технические работы (мини-апп показывает заглушку вместо списка). */
    @GetMapping("/ugc-status")
    public java.util.Map<String, Object> ugcStatus() {
        return java.util.Map.of("closed", ugcPilotService.isClosed());
    }

    /** Кандидаты в партнёры для квеста «бои в команде»: рефералы и участники отряда с привязанным тегом Brawl Stars (те же правила, что в боте, sendPartnerPicker). */
    private List<AppUser> partnerCandidates(AppUser user) {
        java.util.LinkedHashMap<Long, AppUser> candidates = new java.util.LinkedHashMap<>();
        for (AppUser referral : userService.findReferredFriends(user.getTelegramId())) {
            if (referral.getBrawlStarsTag() != null) candidates.put(referral.getTelegramId(), referral);
        }
        squadService.findByUser(user).ifPresent(squad -> {
            for (AppUser member : squadService.getMembers(squad)) {
                if (!member.getTelegramId().equals(user.getTelegramId()) && member.getBrawlStarsTag() != null) {
                    candidates.put(member.getTelegramId(), member);
                }
            }
        });
        return new java.util.ArrayList<>(candidates.values());
    }

    /** Список партнёров для квеста «бои в команде»: из него игрок выбирает, с кем играть. */
    @GetMapping("/{id}/partners")
    public ResponseEntity<List<Map<String, Object>>> partners(@PathVariable Long id, @AuthenticationPrincipal Long telegramId) {
        AppUser user = telegramId == null ? null : appUserRepository.findByTelegramId(telegramId).orElse(null);
        if (user == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        List<Map<String, Object>> out = new java.util.ArrayList<>();
        for (AppUser c : partnerCandidates(user)) {
            out.add(Map.of("telegramId", c.getTelegramId(), "nickname", c.getNickname() == null ? "Игрок" : c.getNickname()));
        }
        return ResponseEntity.ok(out);
    }

    @PostMapping("/{id}/take")
    public ResponseEntity<QuestActionResponseDto> takeQuest(@PathVariable Long id, @AuthenticationPrincipal Long telegramId,
            @RequestParam(value = "partner", required = false) Long partnerTelegramId) {
        ResponseEntity<QuestActionResponseDto> ugcClosed = ugcClosedResponse(id);
        if (ugcClosed != null) return ugcClosed;
        AppUser user = appUserRepository.findByTelegramId(telegramId).orElse(null);
        if (user == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        // Та же точечная проверка подписки, что и в боте (см. GamePlatformBot.isActivelySubscribedFresh) —
        // без неё мини-апп был бы обходным путём мимо этого правила, раз общая блокировка снята. Именно
        // "Fresh"-вариант, без часового кэша: разовый флаг isRegistrationCompleted() остаётся true
        // навсегда, а кэшированная проверка позволила бы весь час брать квесты после отписки.
        // Первый квест можно взять без подписки (2026-10-10, см. GamePlatformBot.isFirstQuestFree) - подписку просим со второго.
        if (!gamePlatformBot.mayTakeQuestNow(user)) {
            return ResponseEntity.ok(QuestActionResponseDto.builder()
                    .success(false)
                    .status(QuestActionStatus.NEEDS_CHANNEL_SUBSCRIPTION.name())
                    .message(user.getCompletedQuests() > 0
                            ? "Первая награда твоя! Чтобы брать следующие квесты, подпишись на канал клуба."
                            : "Чтобы взять этот квест и начать зарабатывать EXC, сначала подпишись на канал клуба.")
                    .build());
        }
        Quest quest;
        try {
            quest = questService.getQuest(id);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.notFound().build();
        }

        // Страна: как в боте, квест из недоступной страны взять нельзя (админу и уже бравшему - можно)
        if (!ru.gamebot.platform.service.GeoRules.allowed(user, quest) && !gamePlatformBot.isEffectiveAdmin(user)
                && questService.getLatestSubmission(user, quest) == null) {
            return ResponseEntity.ok(QuestActionResponseDto.builder()
                    .success(false)
                    .status("GEO_BLOCKED")
                    .message(ru.gamebot.platform.service.GeoRules.needsCountry(user)
                            ? "Сначала выбери страну в боте: раздел «Увеличить лимит»."
                            : "Этот квест недоступен в твоей стране.")
                    .build());
        }

        // Спонсор платит за НОВЫХ подписчиков: кто уже в канале, квест взять не может (та же проверка, что в боте).
        // Если проверить не вышло (нет доступа к каналу) - не блокируем, решит проверка при сдаче.
        if (quest.getChannelCheckChatId() != null
                && Boolean.TRUE.equals(gamePlatformBot.checkQuestChannelMembership(quest, telegramId, false))) {
            return ResponseEntity.ok(QuestActionResponseDto.builder()
                    .success(false)
                    .status("ALREADY_SUBSCRIBED")
                    .message("ℹ️ Ты уже подписан на этот канал: награда за этот квест только для новых подписчиков. Загляни в другие квесты.")
                    .build());
        }

        // Кубки Clash Royale: API отдаёт не больше 14 000, игроку у потолка квест на прирост не выдаём (та же проверка, что в боте)
        String trophyCapProblem = clashRoyaleQuestVerificationService.trophyCapProblem(user, quest);
        if (trophyCapProblem != null) {
            return ResponseEntity.ok(QuestActionResponseDto.builder()
                    .success(false)
                    .status("CR_TROPHY_CAP")
                    .message(trophyCapProblem)
                    .build());
        }

        // Квест «бои в команде»: тег партнёра берём только из его настоящих кандидатов (рефералы и отряд), чужой тег подставить нельзя
        String partnerTag = null;
        if (partnerTelegramId != null && quest.getBrawlVerifyType() == ru.gamebot.platform.domain.enums.BrawlVerifyType.PARTNER_BATTLES) {
            AppUser partner = partnerCandidates(user).stream()
                    .filter(c -> partnerTelegramId.equals(c.getTelegramId())).findFirst().orElse(null);
            if (partner == null) {
                return ResponseEntity.ok(QuestActionResponseDto.builder()
                        .success(false)
                        .status(QuestActionStatus.NEEDS_BRAWL_PARTNER.name())
                        .message("Партнёр не найден или отвязал тег Brawl Stars. Выбери другого.")
                        .build());
            }
            partnerTag = partner.getBrawlStarsTag();
        }
        QuestService.QuestActionResult result = questService.takeQuestChecked(user, quest, partnerTag);
        if (result.status() == QuestActionStatus.OK && quest.getBrawlVerifyType() != null) {
            brawlQuestVerificationService.primeBaseline(result.submission().getId(), quest.getBrawlVerifyType(), user.getBrawlStarsTag());
        }
        if (result.status() == QuestActionStatus.OK && (quest.isSponsored() || ru.gamebot.platform.service.PartnerMissions.forQuest(quest) != null)) {
            // Как в боте: админам - сигнал о каждом взятии спонсорского/банковского квеста (мини-апп и сайт)
            gamePlatformBot.notifyAdminsSponsoredQuestTaken(user, quest, result.submission(), "мини-апп или сайт");
        }
        if (result.status() == QuestActionStatus.OK) {
            // Как в боте: у квеста ОТП ссылка на оформление показывается сразу, поэтому «начал» в воронке = взял квест
            ru.gamebot.platform.service.PartnerMission takenPm = ru.gamebot.platform.service.PartnerMissions.forQuest(quest);
            if (takenPm != null && "otp".equals(takenPm.key())) {
                try {
                    partnerQuestFunnelService.startClicked(user.getTelegramId());
                } catch (Exception e) {
                    log.warn("OTP funnel startClicked failed for {}", user.getTelegramId(), e);
                }
            }
        }
        QuestActionResponseDto response = toResponse(result);
        if (result.status() == QuestActionStatus.SLOTS_FULL && !userService.isEgcPassActive(user)) {
            response.setMessage("Достигнут лимит активных квестов. Завершите текущий, купите доп. слот или оформите EGC Pass: с ним 3 слота.");
        }
        if (result.status() == QuestActionStatus.OK && quest.getGameName() != null && !quest.getGameName().isBlank()
                && !quest.isSponsored() && !"UGC".equalsIgnoreCase(quest.getGameName())) {
            // Подсказка с названием игры: после «Взять» игрок должен сразу пойти в игру
            response.setMessage("🚀 Квест активен! Теперь заходите в игру «" + quest.getGameName() + "» и выполняйте задание.");
        }
        return ResponseEntity.ok(response);
    }

    /** Игроки, у которых сейчас идёт проверка подписки (двойной тап/одновременно бот и мини-апп): вторая проверка не нужна. */
    private final java.util.Set<Long> channelCheckInFlight = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** «✅ Я подписался» для спонсорской подписки на канал - тот же порядок проверок и тот же approveSubmission, что в боте
     *  (GamePlatformBot.handleChannelCheck): взят ли квест, не закрыта ли кампания, не истёк ли срок, подписан ли игрок. */
    @PostMapping("/{id}/channel-check")
    public ResponseEntity<QuestActionResponseDto> channelCheck(@PathVariable Long id, @AuthenticationPrincipal Long telegramId) {
        AppUser user = appUserRepository.findByTelegramId(telegramId).orElse(null);
        if (user == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        Quest quest;
        try {
            quest = questService.getQuest(id);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.notFound().build();
        }
        if (quest.getChannelCheckChatId() == null) {
            return ResponseEntity.badRequest().body(channelCheckReply(false, "NOT_CHANNEL_QUEST", "Этот квест не про подписку на канал."));
        }
        if (!channelCheckInFlight.add(telegramId)) {
            return ResponseEntity.ok(channelCheckReply(false, "IN_PROGRESS", "Проверяем подписку, подожди секунду."));
        }
        try {
            QuestSubmission latest = questService.getLatestSubmission(user, quest);
            if (latest == null || latest.getStatus() == ru.gamebot.platform.domain.enums.SubmissionStatus.CANCELLED) {
                return ResponseEntity.ok(channelCheckReply(false, "NOT_TAKEN", "Сначала возьми квест кнопкой «Взять»."));
            }
            if (latest.getStatus() == ru.gamebot.platform.domain.enums.SubmissionStatus.APPROVED) {
                return ResponseEntity.ok(channelCheckReply(false, "ALREADY_APPROVED", "Этот квест уже выполнен и оплачен."));
            }
            if (latest.getStatus() != ru.gamebot.platform.domain.enums.SubmissionStatus.DRAFT) {
                return ResponseEntity.ok(channelCheckReply(false, "NOT_SUBMITTABLE", "Квест сейчас нельзя сдать. Загляни в «Мои квесты»."));
            }
            if (questService.isChannelCampaignClosed(quest)) {
                return ResponseEntity.ok(channelCheckReply(false, "CAMPAIGN_CLOSED",
                        "Квест закрыт: спонсор оплатил ограниченное число подписчиков, и все места уже заняты."));
            }
            if (questService.isExpired(latest)) {
                return ResponseEntity.ok(channelCheckReply(false, "EXPIRED", "Срок квеста истёк. Возьми его заново, если он ещё доступен."));
            }
            Boolean member = gamePlatformBot.checkQuestChannelMembership(quest, telegramId, true);
            if (member == null) {
                return ResponseEntity.ok(channelCheckReply(false, "CHECK_FAILED", "Не удалось проверить подписку, попробуй чуть позже."));
            }
            if (!member) {
                return ResponseEntity.ok(channelCheckReply(false, "NOT_SUBSCRIBED",
                        "Подписки пока не видно. Открой канал, подпишись и снова нажми «Я подписался»."));
            }
            QuestSubmission done = questService.approveSubmission(latest.getId());
            String holdNote = done.getHeldCoins() != null && done.getHeldReleaseAt() != null
                    ? " Ещё +" + done.getHeldCoins() + " EXC придёт " + done.getHeldReleaseAt().format(DateTimeFormatter.ofPattern("dd.MM.yyyy"))
                            + ", если останешься в канале."
                    : "";
            return ResponseEntity.ok(channelCheckReply(true, "OK",
                    "✅ Подписка подтверждена! +" + done.getAwardedCoins() + " EXC, +" + done.getAwardedXp() + " XP." + holdNote));
        } catch (Exception e) {
            log.error("Channel check approval failed for quest {} user {}", id, telegramId, e);
            return ResponseEntity.ok(channelCheckReply(false, "ERROR", "Не получилось, попробуй чуть позже."));
        } finally {
            channelCheckInFlight.remove(telegramId);
        }
    }

    private QuestActionResponseDto channelCheckReply(boolean success, String status, String message) {
        return QuestActionResponseDto.builder().success(success).status(status).message(message).build();
    }

    /** «Мой путь» по игре квеста (сайт). Пустой ответ 204 - пути нет. */
    @GetMapping("/{id}/path")
    public ResponseEntity<?> gamePath(@PathVariable Long id, @AuthenticationPrincipal Long telegramId) {
        String offer = pathOffer(id);
        var view = telegramId == null || offer == null ? null : gamePathService.webPath(telegramId, offer);
        return view == null ? ResponseEntity.noContent().build() : ResponseEntity.ok(view);
    }

    /** Скриншот для текущей цели пути с сайта: фото уходит в чат игрока с ботом (как отчёт), оттуда берётся file_id. */
    @PostMapping("/{id}/path")
    public ResponseEntity<QuestActionResponseDto> gamePathShot(@PathVariable Long id, @AuthenticationPrincipal Long telegramId,
                                                               @RequestParam(required = false) MultipartFile photo) {
        AppUser user = appUserRepository.findByTelegramId(telegramId).orElse(null);
        String offer = pathOffer(id);
        if (user == null || offer == null) return ResponseEntity.notFound().build();
        if (photo == null || photo.isEmpty() || photo.getContentType() == null || !photo.getContentType().startsWith("image/")) {
            return pathAnswer(false, "Прикрепи скриншот картинкой.");
        }
        String refusal = gamePathService.webBlocked(telegramId, offer);   // до загрузки: чтобы не слать лишнее фото в чат
        if (refusal != null) return pathAnswer(false, refusal);
        String[] uploaded;
        try {
            uploaded = telegramFileService.uploadPhotoFull(photo.getBytes(), "path.jpg", telegramId);
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            log.warn("Failed to upload path screenshot for user {}", telegramId, e);
            return pathAnswer(false, "Не удалось загрузить скриншот. Попробуй ещё раз.");
        }
        refusal = gamePathService.webShot(user, offer, uploaded[0], uploaded[1]);
        return pathAnswer(refusal == null, refusal == null ? "Скриншот на проверке. Напишем в Telegram." : refusal);
    }

    private String pathOffer(Long questId) {
        try {
            String offer = questService.getQuest(questId).getExternalOfferId();
            return ru.gamebot.platform.service.GamePathService.game(offer) == null ? null : offer;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static ResponseEntity<QuestActionResponseDto> pathAnswer(boolean success, String message) {
        return ResponseEntity.ok(QuestActionResponseDto.builder().success(success).status(success ? "OK" : "REFUSED").message(message).build());
    }

    @PostMapping("/{id}/report")
    public ResponseEntity<QuestActionResponseDto> submitReport(
            @PathVariable Long id,
            @AuthenticationPrincipal Long telegramId,
            @RequestParam(required = false) MultipartFile photo,
            @RequestParam(required = false) String externalLink,
            @RequestParam(required = false) String comment) {
        ResponseEntity<QuestActionResponseDto> ugcClosed = ugcClosedResponse(id);
        if (ugcClosed != null) return ugcClosed;
        AppUser user = appUserRepository.findByTelegramId(telegramId).orElse(null);
        if (user == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        Quest quest;
        try {
            quest = questService.getQuest(id);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.notFound().build();
        }

        if ((photo == null || photo.isEmpty()) && (externalLink == null || externalLink.isBlank())) {
            return ResponseEntity.badRequest().body(QuestActionResponseDto.builder()
                    .success(false)
                    .status("NO_EVIDENCE")
                    .message("Прикрепите скриншот или ссылку на подтверждение.")
                    .build());
        }

        String mediaType = null;
        String fileId = null;
        String photoUniqueIds = null;
        if (photo != null && !photo.isEmpty()) {
            String contentType = photo.getContentType() != null ? photo.getContentType() : "";
            boolean isVideo = contentType.startsWith("video/");
            try {
                String filename = photo.getOriginalFilename() != null ? photo.getOriginalFilename() : (isVideo ? "report.mp4" : "report.jpg");
                if (isVideo) {
                    fileId = telegramFileService.uploadVideo(photo.getBytes(), filename, telegramId);
                    mediaType = "video";
                } else {
                    String[] uploaded = telegramFileService.uploadPhotoFull(photo.getBytes(), filename, telegramId);
                    fileId = uploaded[0];
                    photoUniqueIds = uploaded[1];
                    mediaType = "photo";
                }
            } catch (IOException | InterruptedException e) {
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                log.warn("Failed to upload report media for user {}", telegramId, e);
                return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(QuestActionResponseDto.builder()
                        .success(false)
                        .status("UPLOAD_FAILED")
                        .message("Не удалось загрузить файл. Попробуйте ещё раз.")
                        .build());
            }
        }

        // UGC (21.11.2026): ссылка на ролик проверяется до модератора - площадка, формат, повторная сдача того же ролика
        String ugcLinkProblem = questService.ugcLinkProblem(quest, externalLink);
        if (ugcLinkProblem != null) {
            return ResponseEntity.ok(QuestActionResponseDto.builder()
                    .success(false)
                    .status("INVALID_LINK")
                    .message(ugcLinkProblem)
                    .build());
        }

        QuestService.QuestActionResult result = questService.submitReportChecked(
                user, quest, mediaType, fileId, photoUniqueIds, externalLink, comment);
        return ResponseEntity.ok(toResponse(result));
    }

    /** Слоты квестов для строки «Слоты квестов: 1 из 2» в мини-аппе (14.11.2026): занято, всего, откуда третий/доп. слот и до какого времени. */
    @GetMapping("/slots")
    public ResponseEntity<Map<String, Object>> slots(@AuthenticationPrincipal Long telegramId) {
        AppUser user = appUserRepository.findByTelegramId(telegramId).orElse(null);
        if (user == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("used", questService.countActiveDrafts(user));
        body.put("max", sinkShopService.getMaxQuestSlots(user));
        body.put("fromPass", sinkShopService.isEgcPassActive(user));
        body.put("permanent", user.isPermanentExtraSlot());
        body.put("extraUntil", sinkShopService.hasExtraSlot(user) && user.getQuestSlotExtraUntil() != null
                ? user.getQuestSlotExtraUntil().format(DateTimeFormatter.ofPattern("dd.MM HH:mm")) : null);
        return ResponseEntity.ok(body);
    }

    @GetMapping("/mine")
    public ResponseEntity<List<MyQuestDto>> myQuests(@AuthenticationPrincipal Long telegramId) {
        AppUser user = appUserRepository.findByTelegramId(telegramId).orElse(null);
        if (user == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }

        Map<String, Boolean> flatByGame = new HashMap<>();
        boolean cardLock = withdrawBudgetService.lockOn();
        List<MyQuestDto> result = questService.getUserSubmissions(user).stream()
                // 20.12.2026 (владелец): заявки на карты банков - не квесты, из «Моих квестов» при схеме «карта = вывод» скрыты
                .filter(s -> {
                    if (!cardLock) return true;
                    ru.gamebot.platform.service.PartnerMission bpm = ru.gamebot.platform.service.PartnerMissions.forQuest(s.getQuest());
                    return !(bpm != null && withdrawBudgetService.missionBudgetRub(bpm) > 0); // 21.12.2026: как в боте (isBankCardQuest) - любая карта с бюджетом
                })
                .map(s -> {
                    AutoVerifyProgress progress = computeAutoVerifyProgress(s.getQuest(), s);
                    return MyQuestDto.builder()
                        .submissionId(s.getId())
                        .questId(s.getQuest().getId())
                        .title(s.getQuest().getTitle())
                        .gameName(s.getQuest().getGameName())
                        .category(flatByGame.computeIfAbsent(s.getQuest().getGameName(), gameCatalogService::isFlat) ? null : s.getQuest().getCategory())
                        .externalAutoApprove(s.getQuest().isExternalAutoApprove())
                        .sponsoredKind(s.getQuest().isSponsored() || s.getQuest().isExternalAutoApprove())
                        .bankRewardRub(java.util.Optional.ofNullable(ru.gamebot.platform.service.PartnerMissions.forQuest(s.getQuest())).map(ru.gamebot.platform.service.PartnerMission::bankRewardRub).orElse(0))
                        .brawlAutoVerify(s.getQuest().getBrawlVerifyType() != null || s.getQuest().getClashVerifyType() != null || s.getQuest().getClashRoyaleVerifyType() != null || s.getQuest().getDotaVerifyType() != null || s.getQuest().getCs2VerifyType() != null || s.getQuest().getPubgVerifyType() != null)
                        .autoVerifyProgress(progress.progress())
                        .autoVerifyTarget(progress.target())
                        .status(s.getStatus().name())
                        .updatedAt(s.getUpdatedAt() != null ? s.getUpdatedAt().format(ISO_FMT) : null)
                        .expiresAt(s.getExpiresAt() != null ? s.getExpiresAt().format(ISO_FMT) : null)
                        .moderatorComment(s.getModeratorComment())
                        .rewardXp(questService.scaledXp(s.getQuest()))
                        .rewardCoins(historyRewardCoins(user, s.getQuest()))
                        .sponsorReward(sponsorBalanceService.applies(s.getQuest()))
                        .ugcExcash(questService.ugcExcashActive(s.getQuest()))
                        .build();
                })
                .toList();
        return ResponseEntity.ok(result);
    }

    @PostMapping("/mine/{submissionId}/cancel")
    public ResponseEntity<QuestActionResponseDto> cancelMyQuest(
            @PathVariable Long submissionId, @AuthenticationPrincipal Long telegramId) {
        AppUser user = appUserRepository.findByTelegramId(telegramId).orElse(null);
        if (user == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        try {
            QuestSubmission cancelledSub = questService.cancelSubmission(submissionId, user);
            gamePlatformBot.notifyAdminsSponsoredQuestCancelled(user, cancelledSub, "мини-апп или сайт");
            return ResponseEntity.ok(QuestActionResponseDto.builder()
                    .success(true)
                    .status("CANCELLED")
                    .message("Квест отменён.")
                    .build());
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(QuestActionResponseDto.builder()
                    .success(false)
                    .status("ERROR")
                    .message(e.getMessage())
                    .build());
        } catch (Exception e) {
            // Раньше любая другая ошибка уходила как безымянные 500 без записи в лог: игрок видел «ничего не происходит» (разбор 27.10.2026, заявка 8014)
            org.slf4j.LoggerFactory.getLogger(QuestController.class).error("Cancel of submission {} failed for telegramId {}", submissionId, telegramId, e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(QuestActionResponseDto.builder()
                    .success(false)
                    .status("ERROR")
                    .message("Не удалось отменить квест. Попробуйте ещё раз или напишите в поддержку.")
                    .build());
        }
    }

    private QuestActionResponseDto toResponse(QuestService.QuestActionResult result) {
        boolean success = result.status() == QuestActionStatus.OK;
        return QuestActionResponseDto.builder()
                .success(success)
                .status(result.status().name())
                .minutesLeft(result.minutesLeft())
                .message(messageFor(result))
                .build();
    }

    private String messageFor(QuestService.QuestActionResult result) {
        return switch (result.status()) {
            case OK -> "🚀 Квест активен! Теперь заходите в игру и выполняйте задание.";
            case ALREADY_DRAFT -> "Этот квест уже взят в работу.";
            case ALREADY_PENDING -> "Отчёт уже на проверке — дождитесь решения модератора.";
            case ALREADY_APPROVED -> "Этот квест уже одобрен и оплачен.";
            case HAS_REJECTED_REPORT -> "Отчёт по этому квесту был отклонён — исправьте и отправьте заново через «Отчёт», брать квест повторно не нужно.";
            case NOT_TAKEN -> "Сначала возьмите квест.";
            case SLOTS_FULL -> "Достигнут лимит активных квестов. Завершите текущий или купите доп. слот.";
            case SAME_QUEST_COOLDOWN -> "Этот квест можно выполнять не чаще 1 раза в " + DurationFormatter.format(result.minutesLeft()) + ".";
            case GAME_COOLDOWN -> "Кулдаун по этой игре: ещё " + DurationFormatter.formatExact(result.minutesLeft()) + ". Слот и пауза между квестами на этот кулдаун не влияют: его снимает только «Снятие кулдауна» или квест в другой игре.";
            // Без фиксированного "час" — порог для новичка короче (15 мин), не всегда час.
            case TAKE_COOLDOWN -> "Новый квест можно будет взять чуть позже. Осталось " + result.minutesLeft() + " мин. Пауза между взятием квестов действует всегда: слот и снятие кулдауна её не отменяют.";
            case REJECT_COOLDOWN -> "После отклонения повторный отчёт можно отправить через " + result.minutesLeft() + " мин.";
            case HAS_PENDING_REPORT -> "У вас уже есть отчёт на проверке у модератора — дождитесь решения, прежде чем отправлять следующий.";
            case EXPIRED -> "Срок выполнения этого квеста истёк.";
            case QUEST_INACTIVE -> "Этот квест больше недоступен.";
            case NEEDS_BRAWL_TAG -> "Сначала привяжи тег Brawl Stars.";
            case NEEDS_CLASH_TAG -> "Сначала привяжи тег Clash of Clans.";
            case NEEDS_CLASH_ROYALE_TAG -> "Сначала привяжи тег Clash Royale.";
            case NEEDS_DOTA_LINK -> "Сначала привяжи аккаунт Dota 2.";
            case NEEDS_CS2_LINK -> "Сначала привяжи аккаунт Steam (CS2).";
            case NEEDS_PUBG_LINK -> "Сначала привяжи аккаунт PUBG PC.";
            case AUTO_VERIFIED_NO_REPORT -> "ℹ️ Этот квест подтверждается автоматически — отправлять отчёт не нужно и нельзя.";
            case NEEDS_BRAWL_PARTNER -> "🤝 Для этого квеста нужно выбрать партнёра: реферала или участника отряда с привязанным тегом Brawl Stars.";
            case NEEDS_CHANNEL_SUBSCRIPTION -> "📢 Чтобы брать квесты, нужно подписаться на канал клуба.";
            case EARLY_ACCESS_LOCKED -> "🔒 Этот квест пока недоступен. Попробуйте другой квест.";
            case PARTICIPANT_LIMIT_REACHED -> "🔒 Квест закрыт — набор участников завершён. Попробуйте другой квест.";
        };
    }
}
