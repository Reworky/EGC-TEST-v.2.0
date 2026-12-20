package ru.gamebot.platform.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import ru.gamebot.platform.service.ShopClosureService;

/** Пока магазин закрыт (ShopClosureService), покупки из мини-аппа получают ответ «Магазин закрыт» вместо выполнения: товары, Бусты/перки, подарки Pass,
 *  донат, счета Telegram Stars (кроме восстановления серии). Тот же формат, что у остальных ответов покупки: success=false + message. */
@Component
@RequiredArgsConstructor
public class ShopClosureFilter extends OncePerRequestFilter {

    private final ShopClosureService shopClosureService;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if ("POST".equalsIgnoreCase(request.getMethod()) && isPurchase(request.getRequestURI()) && shopClosureService.closed()) {
            response.setStatus(200);
            response.setContentType("application/json;charset=UTF-8");
            response.getOutputStream().write(("{\"success\":false,\"message\":\"" + ShopClosureService.MESSAGE + "\",\"url\":null}")
                    .getBytes(StandardCharsets.UTF_8));
            return;
        }
        chain.doFilter(request, response);
    }

    private static boolean isPurchase(String uri) {
        if (uri == null) return false;
        if (uri.equals("/api/perks/purchase") || uri.equals("/api/perks/gift") || uri.equals("/api/donate/purchase")) return true;
        if (uri.startsWith("/api/shop/items/") && uri.endsWith("/purchase")) return true;
        return uri.startsWith("/api/stars/invoice/") && !uri.toUpperCase().contains("STREAK");
    }
}
