package ru.gamebot.platform.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import ru.gamebot.platform.domain.model.AppSetting;
import ru.gamebot.platform.domain.repository.AppSettingRepository;

/** Закрытие магазина, Бустов и EGC Pass (20.12.2026, схема «фарм + вывод на карту партнёра»). Выключатель: app_settings 'shop.closed' = true
 *  (по умолчанию выключен), админ-команда /shopclose. Уже оплаченный EGC Pass работает до конца срока, продлить и купить новый нельзя. */
@Service
@RequiredArgsConstructor
public class ShopClosureService {

    public static final String KEY = "shop.closed";
    public static final String MESSAGE = "Магазин закрыт. Накопленные EXC и рубли остаются у тебя.";

    private final AppSettingRepository appSettingRepository;

    public boolean closed() {
        return appSettingRepository.findById(KEY).map(AppSetting::getValue)
                .map(v -> "true".equalsIgnoreCase(v.trim())).orElse(false);
    }

    public void set(boolean closed) {
        AppSetting s = new AppSetting();
        s.setKey(KEY);
        s.setValue(String.valueOf(closed));
        appSettingRepository.save(s);
    }
}
