package ru.gamebot.platform.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/** Две очереди заданий по расписанию (11.12.2026). Проверки игр ходят в чужие API по десяткам игроков и могут занимать поток надолго
 *  или зависнуть; в общей очереди из одного потока из-за этого стояли все остальные задания, включая посты канала. */
@Configuration
public class SchedulingConfig {

    public static final String GAME_CHECKS = "gameCheckScheduler";

    /** Общая очередь. Имя taskScheduler обязательно: по нему Spring выбирает очередь для @Scheduled без явного scheduler. */
    @Bean
    public ThreadPoolTaskScheduler taskScheduler() {
        return singleThread("scheduling-");
    }

    /** Очередь только для проверок игр: между собой они по-прежнему идут по одной. */
    @Bean(GAME_CHECKS)
    public ThreadPoolTaskScheduler gameCheckScheduler() {
        return singleThread("game-check-");
    }

    private static ThreadPoolTaskScheduler singleThread(String prefix) {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix(prefix);
        return scheduler;
    }
}
