package ru.gamebot.platform.service;

/** Вывод на запрещённый реквизит. Текст утверждён владельцем 01.12.2026; причину запрета игрок не видит. */
public class BlockedDestinationException extends IllegalArgumentException {

    public BlockedDestinationException() {
        super("Этот реквизит нельзя использовать для вывода\n\nУкажи другой. Если считаешь, что это ошибка, напиши в поддержку.");
    }
}
