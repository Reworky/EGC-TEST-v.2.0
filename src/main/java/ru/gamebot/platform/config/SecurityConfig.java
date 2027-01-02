package ru.gamebot.platform.config;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import ru.gamebot.platform.api.auth.JwtAuthFilter;

@Configuration
@RequiredArgsConstructor
public class SecurityConfig {

    private final JwtAuthFilter jwtAuthFilter;

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        return http
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        // Действия с квестом — нужен JWT (проверяем раньше общего правила ниже)
                        .requestMatchers(HttpMethod.POST, "/api/quests/*/take", "/api/quests/*/report", "/api/quests/geo").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/quests/mine").authenticated()
                        .requestMatchers("/api/quests/*/path").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/quests/mine/*/cancel").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/shop/items/*/purchase").authenticated()
                        // Публичные эндпоинты — без токена
                        .requestMatchers("/api/auth/**").permitAll()
                        .requestMatchers("/api/leaderboard").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/squads/leaderboard").permitAll()
                        .requestMatchers("/api/squads/**").authenticated()
                        .requestMatchers("/api/quests/**").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/tournament/*/photo").permitAll()
                        .requestMatchers("/api/shop/**").permitAll()
                        .requestMatchers("/api/stats").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/events/current").permitAll()
                        .requestMatchers("/api/postback/**").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/public/mediakit/*").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/public/proof").permitAll()
                        // Лента выплат для главной страницы сайта: ники замаскированы, те же данные публикуются в канале @egc_payouts
                        .requestMatchers(HttpMethod.GET, "/api/payouts/feed").permitAll()
                        // Отзывы игроков для сайта: только опубликованные в @egc_payouts, ники замаскированы
                        .requestMatchers(HttpMethod.GET, "/api/public/reviews").permitAll()
                        // Сигналы от скрипта проверки EGC VPN (heartbeat и копия базы панели): доступ по секрету в заголовке, проверяется в контроллере
                        .requestMatchers(HttpMethod.POST, "/api/public/vpn2/heartbeat", "/api/public/vpn2/panel-backup").permitAll()
                        // Личный кабинет — нужен JWT
                        .requestMatchers("/api/profile/**").authenticated()
                        .anyRequest().authenticated()
                )
                .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class)
                .build();
    }
}
