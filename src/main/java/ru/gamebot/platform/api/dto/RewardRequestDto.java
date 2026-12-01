package ru.gamebot.platform.api.dto;

import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class RewardRequestDto {
    private Long id;
    private long displayId;
    private String rewardTitle;
    private String category;
    private long priceCoins;
    /** Оплачено рублями: priceCoins тогда в единицах 100 = 1 ₽. */
    private boolean fromSponsor;
    private String status;
    private String adminComment;
    private String createdAt;
}
