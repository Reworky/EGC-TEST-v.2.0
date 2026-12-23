package ru.gamebot.platform.event;

import lombok.Value;

/** Начисление в рублях переведено в основную валюту игрока (GRAM или звёзды): бот сообщает об этом после коммита. */
@Value
public class MainCurrencyCreditEvent {
    Long telegramId;
    long rubUnits;
    String currency;
    long received;
}
