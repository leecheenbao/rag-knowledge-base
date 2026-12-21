package com.paul.rag.resilience;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import io.github.resilience4j.ratelimiter.RateLimiter;
import io.github.resilience4j.ratelimiter.RateLimiterConfig;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 依用戶端 IP 限流，只套用在會呼叫模型的端點（問答、工具助理）。
 * 一次問答要佔用 GPU 數秒，單一用戶端狂送請求就能讓其他人都排隊。
 *
 * <p>用 getRemoteAddr 而不是 X-Forwarded-For：標頭可以偽造，換個值就能繞過限流。
 * 部署在反向代理後面時，要由代理設定 Tomcat 的 RemoteIpValve 還原真實 IP。
 * 限流狀態存在單一 JVM 記憶體，多台部署時應改用 Redis 等共用儲存。
 */
public class RateLimitFilter extends OncePerRequestFilter {

    /** 防止大量不同 IP 撐爆記憶體；超過就清空重算，最壞情況是部分用戶端多拿到一輪配額。 */
    private static final int MAX_TRACKED_CLIENTS = 10_000;

    private final RateLimiterConfig config;
    private final Map<String, RateLimiter> limiters = new ConcurrentHashMap<>();

    public RateLimitFilter(int limitForPeriod, Duration period) {
        this.config = RateLimiterConfig.custom()
                .limitForPeriod(limitForPeriod)
                .limitRefreshPeriod(period)
                .timeoutDuration(Duration.ZERO)   // 不排隊等配額，直接拒絕
                .build();
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return !(path.startsWith("/api/chat") || path.startsWith("/api/assistant"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (limiters.size() > MAX_TRACKED_CLIENTS) {
            limiters.clear();
        }
        String client = request.getRemoteAddr();
        RateLimiter limiter = limiters.computeIfAbsent(client, ip -> RateLimiter.of(ip, config));
        if (limiter.acquirePermission()) {
            chain.doFilter(request, response);
            return;
        }
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setHeader("Retry-After", String.valueOf(config.getLimitRefreshPeriod().toSeconds()));
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write("{\"code\":\"RATE_LIMITED\",\"message\":\"請求太頻繁，每 %d 秒最多 %d 次，請稍後再試\"}"
                .formatted(config.getLimitRefreshPeriod().toSeconds(), config.getLimitForPeriod()));
    }
}
