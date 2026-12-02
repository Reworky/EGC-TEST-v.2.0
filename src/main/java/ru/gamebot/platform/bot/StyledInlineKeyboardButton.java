package ru.gamebot.platform.bot;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;

/**
 * Inline-кнопка с цветом и своей эмодзи (Bot API: поля style и icon_custom_emoji_id, 02.12.2026).
 * Библиотека telegrambots 6.9.7.1 этих полей не знает, поэтому добавляем их наследником: Jackson пишет в запрос
 * поля фактического класса кнопки. style: "success" (зелёная), "primary" (синяя), "danger" (красная).
 * icon_custom_emoji_id работает, только если у владельца бота Telegram Premium (личные чаты) или куплено имя на Fragment.
 * Старые версии Telegram просто показывают обычную кнопку.
 */
public class StyledInlineKeyboardButton extends InlineKeyboardButton {

    @JsonProperty("style")
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String style;

    @JsonProperty("icon_custom_emoji_id")
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String iconCustomEmojiId;

    public StyledInlineKeyboardButton() {
        super();
    }

    public String getStyle() {
        return style;
    }

    public void setStyle(String style) {
        this.style = style;
    }

    public String getIconCustomEmojiId() {
        return iconCustomEmojiId;
    }

    public void setIconCustomEmojiId(String iconCustomEmojiId) {
        this.iconCustomEmojiId = iconCustomEmojiId;
    }
}
