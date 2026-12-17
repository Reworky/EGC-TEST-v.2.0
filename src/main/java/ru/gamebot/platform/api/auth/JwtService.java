package ru.gamebot.platform.api.auth;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import javax.crypto.SecretKey;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import ru.gamebot.platform.config.AppProperties;

@Service
@RequiredArgsConstructor
public class JwtService {

    private final AppProperties props;

    public String generate(Long telegramId) {
        return generate(telegramId, false);
    }

    /** web = токен сайта egc-club.online (claim src=web). Рубли тратятся только с таким токеном: в Telegram (бот, мини-апп) платежи за цифровые товары только звёздами (17.12.2026). */
    public String generate(Long telegramId, boolean web) {
        SecretKey key = signingKey();
        long expiryMs = props.getJwtExpirationDays() * 24 * 60 * 60 * 1000L;
        var builder = Jwts.builder();
        if (web) builder.claim("src", "web");
        return builder
                .subject(String.valueOf(telegramId))
                .issuedAt(new Date())
                .expiration(new Date(System.currentTimeMillis() + expiryMs))
                .signWith(key)
                .compact();
    }

    public Long extractTelegramId(String token) {
        Claims claims = Jwts.parser()
                .verifyWith(signingKey())
                .build()
                .parseSignedClaims(token)
                .getPayload();
        return Long.parseLong(claims.getSubject());
    }

    /** Токен выдан для сайта (а не мини-аппа). */
    public boolean isWebToken(String token) {
        try {
            Claims claims = Jwts.parser().verifyWith(signingKey()).build().parseSignedClaims(token).getPayload();
            return "web".equals(claims.get("src", String.class));
        } catch (Exception e) {
            return false;
        }
    }

    public boolean isValid(String token) {
        try {
            extractTelegramId(token);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private SecretKey signingKey() {
        return Keys.hmacShaKeyFor(props.getJwtSecret().getBytes(StandardCharsets.UTF_8));
    }
}
