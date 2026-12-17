package ru.gamebot.platform.api.dto;

import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class RewardItemDto {
    private Long id;
    private String title;
    private String description;
    private String category;
    private long priceCoins;
    private long effectivePrice;
    /** Цена в токенах спонсорского баланса; 0 - оплата спонсорскими недоступна (выключатель, нет токенов, донат-игры). */
    private long sponsorPrice;
    /** Товар магазина в рублях (17.12.2026): основная цена - sponsorPrice, оплата рублями с баланса; false - звёзды, рамки и прочее по-старому. */
    private boolean rubleShop;
    /** Человекочитаемый статус доступности (уровень/cooldown/лимиты) — уже готовая строка для отображения. */
    private String statusNote;
    /** true, если товар сейчас нельзя купить (статус начинается с 🔒/⏳/🚫). */
    private boolean locked;
    /** Если задано — перед покупкой нужно запросить у игрока эти данные (см. userDataPrompt). */
    private String userDataPrompt;
    /** Ключ рамки аватара (например "fire") — заполнен только для рамок (purchase_group=avatar_frame). */
    private String avatarFrameImage;
}
