package ru.gamebot.platform.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;
import ru.gamebot.platform.service.TrafficSourceService;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Создаёт (если ещё нет) источники трафика сайта и Яндекс Директа, чтобы клики и новые игроки
 * считались в разделе «Трафик». Только добавляет отсутствующие, существующие не трогает.
 * Код yd_<кампания> = utm_campaign в ссылке объявления (yd_games1 ↔ utm_campaign=games1).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AdTrafficSourceSeeder implements CommandLineRunner {

    private final TrafficSourceService trafficSourceService;

    @Override
    public void run(String... args) {
        Map<String, String> sources = new LinkedHashMap<>();
        sources.put("yd_games1", "Яндекс Директ: games1");
        sources.put("site_hero", "Сайт: кнопка в шапке");
        sources.put("site_final", "Сайт: нижняя кнопка");
        sources.forEach((code, name) -> {
            try {
                if (trafficSourceService.findByCode(code).isEmpty()) {
                    trafficSourceService.create(name, code);
                    log.info("Traffic source created: {}", code);
                }
            } catch (Exception e) {
                log.warn("Failed to ensure traffic source {}", code, e);
            }
        });
    }
}
