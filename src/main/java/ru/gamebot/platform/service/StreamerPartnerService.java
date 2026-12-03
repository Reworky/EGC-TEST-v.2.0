package ru.gamebot.platform.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.gamebot.platform.config.AppProperties;
import ru.gamebot.platform.domain.model.AppSetting;
import ru.gamebot.platform.domain.model.AppUser;
import ru.gamebot.platform.domain.model.StreamerPartner;
import ru.gamebot.platform.domain.repository.AppSettingRepository;
import ru.gamebot.platform.domain.repository.AppUserRepository;
import ru.gamebot.platform.domain.repository.StreamerPartnerRepository;

/**
 * «Стрим-пакет», этап 1 (решение владельца 03.12.2026). Ссылка стримера t.me/<бот>?start=s_<slug> работает как его реферальная ссылка
 * (стример получает обычные реферальные EXC: +300, +2 500 после 3 квестов друга, 10%), а зритель при активации получает подарок
 * {@link #viewerGift()} вместо обычных 500 EXC. Рублёвые выплаты стримеру и «код стрима» - этап 2.
 */
@Service
@RequiredArgsConstructor
public class StreamerPartnerService {

    public static final String GIFT_KEY = "streamer.viewerGift";
    public static final long DEFAULT_GIFT = 2_000;
    public static final long MAX_GIFT = 20_000;
    public static final String LINK_PREFIX = "s_";
    private static final Pattern NICK = Pattern.compile("[A-Za-z0-9_]{3,24}");
    private static final LocalDateTime ALL_TIME = LocalDateTime.of(2020, 1, 1, 0, 0);

    private final StreamerPartnerRepository partnerRepository;
    private final AppSettingRepository appSettingRepository;
    private final AppUserRepository appUserRepository;
    private final AppProperties appProperties;

    /** Сколько EXC получает зритель по ссылке стримера при активации (вместо обычных 500 EXC реферала). */
    public long viewerGift() {
        return appSettingRepository.findById(GIFT_KEY)
                .map(AppSetting::getValue)
                .map(v -> {
                    try {
                        return Long.parseLong(v.trim());
                    } catch (NumberFormatException e) {
                        return DEFAULT_GIFT;
                    }
                })
                .filter(v -> v >= 0 && v <= MAX_GIFT)
                .orElse(DEFAULT_GIFT);
    }

    @Transactional
    public void setViewerGift(long exc) {
        if (exc < 0 || exc > MAX_GIFT) {
            throw new IllegalArgumentException("Подарок должен быть от 0 до " + MAX_GIFT + " EXC.");
        }
        AppSetting s = appSettingRepository.findById(GIFT_KEY).orElseGet(() -> {
            AppSetting n = new AppSetting();
            n.setKey(GIFT_KEY);
            return n;
        });
        s.setValue(String.valueOf(exc));
        appSettingRepository.save(s);
    }

    public List<StreamerPartner> findAll() {
        return partnerRepository.findAllByOrderByCreatedAtDesc();
    }

    public Optional<StreamerPartner> findByTelegramId(Long telegramId) {
        return telegramId == null ? Optional.empty() : partnerRepository.findByTelegramId(telegramId);
    }

    /** Действующий партнёр по ссылке /start s_<slug>; null - ссылка не стримерская или партнёр выключен. */
    public StreamerPartner activeByStartPayload(String payload) {
        if (payload == null || !payload.startsWith(LINK_PREFIX)) return null;
        String slug = payload.substring(LINK_PREFIX.length()).trim().toLowerCase(Locale.ROOT);
        if (slug.isEmpty()) return null;
        return partnerRepository.findBySlug(slug).filter(StreamerPartner::isActive).orElse(null);
    }

    public boolean isActivePartner(Long telegramId) {
        return findByTelegramId(telegramId).map(StreamerPartner::isActive).orElse(false);
    }

    /** Действующий партнёр, который пригласил этого игрока (для подарка при активации). */
    public StreamerPartner activePartnerOf(AppUser invited) {
        if (invited == null || invited.getReferredByTelegramId() == null) return null;
        return findByTelegramId(invited.getReferredByTelegramId()).filter(StreamerPartner::isActive).orElse(null);
    }

    @Transactional
    public void recordClick(StreamerPartner partner) {
        if (partner != null && partner.getId() != null) {
            partnerRepository.incrementClicks(partner.getId());
        }
    }

    /** Выдаёт статус партнёра (или меняет ник и включает заново). Ник - латиница, цифры, _, 3-24 символа; в ссылке в нижнем регистре. */
    @Transactional
    public StreamerPartner grant(Long telegramId, String rawNick) {
        String nick = rawNick == null ? "" : rawNick.trim().replaceFirst("^@", "");
        if (!NICK.matcher(nick).matches()) {
            throw new IllegalArgumentException("Ник: латиница, цифры и _, от 3 до 24 символов.");
        }
        AppUser user = appUserRepository.findByTelegramId(telegramId)
                .orElseThrow(() -> new IllegalArgumentException("Игрок с таким Telegram ID не найден в боте (он должен хотя бы раз нажать /start)."));
        String slug = nick.toLowerCase(Locale.ROOT);
        partnerRepository.findBySlug(slug)
                .filter(other -> !other.getTelegramId().equals(user.getTelegramId()))
                .ifPresent(other -> {
                    throw new IllegalArgumentException("Ник «" + slug + "» уже занят другим партнёром.");
                });
        StreamerPartner p = partnerRepository.findByTelegramId(user.getTelegramId()).orElseGet(StreamerPartner::new);
        if (p.getId() == null) {
            p.setTelegramId(user.getTelegramId());
            p.setCreatedAt(LocalDateTime.now());
        }
        p.setSlug(slug);
        p.setDisplayName(nick);
        p.setActive(true);
        return partnerRepository.save(p);
    }

    @Transactional
    public StreamerPartner setActive(Long telegramId, boolean active) {
        StreamerPartner p = partnerRepository.findByTelegramId(telegramId)
                .orElseThrow(() -> new IllegalArgumentException("Партнёр не найден."));
        p.setActive(active);
        return partnerRepository.save(p);
    }

    public String link(StreamerPartner p) {
        return "https://t.me/" + appProperties.getBotUsername() + "?start=" + LINK_PREFIX + p.getSlug();
    }

    /** Статистика стримера. joined/active считаются по всем, кого он пригласил (и обычной реферальной ссылкой тоже). */
    public record Stats(long clicks, long joined, long joinedToday, long activated, long active, long earnedExc) {}

    public Stats stats(StreamerPartner p) {
        Long tid = p.getTelegramId();
        long joined = appUserRepository.countByReferredByTelegramIdAndCreatedAtGreaterThanEqual(tid, ALL_TIME);
        long today = appUserRepository.countByReferredByTelegramIdAndCreatedAtGreaterThanEqual(tid, LocalDate.now().atStartOfDay());
        long activated = appUserRepository.countByReferredByTelegramIdAndCreatedAtGreaterThanEqualAndRegistrationCompletedTrue(tid, ALL_TIME);
        long active = appUserRepository.countByReferredByTelegramIdAndRegistrationCompletedTrueAndBlockedFalseAndCompletedQuestsGreaterThanEqualAndCreatedAtLessThanEqual(
                tid, UserService.REFERRAL_BONUS_MIN_QUESTS, LocalDateTime.now().minusDays(UserService.REFERRAL_BONUS_MIN_AGE_DAYS));
        long earned = appUserRepository.findByTelegramId(tid).map(AppUser::getReferralEarnedExc).orElse(0L);
        return new Stats(p.getClicks(), joined, today, activated, active, earned);
    }
}
