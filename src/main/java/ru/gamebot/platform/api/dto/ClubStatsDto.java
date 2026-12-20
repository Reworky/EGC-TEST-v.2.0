package ru.gamebot.platform.api.dto;

import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class ClubStatsDto {
    private long totalPlayers;
    private long newUsersWeek;
    private long totalQuestsCompleted;
    private long totalExcIssued;
    private String topGame;
    private int healthRatioPercent;
    /** Магазин закрыт (ShopClosureService): мини-апп прячет вкладку «Магазин». */
    private boolean shopClosed;
    private long payoutPoolRub;
    /** Раздел «Сколько зарабатывают в клубе»: 0 - не показывать. */
    private long earnRegularMedianExc;
    private long earnRegularTopExc;
    private long sponsorPrizeRub;
}
