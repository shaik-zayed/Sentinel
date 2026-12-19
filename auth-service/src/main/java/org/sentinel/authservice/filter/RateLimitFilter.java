package org.sentinel.authservice.filter;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.Refill;
import io.github.bucket4j.distributed.proxy.ProxyManager;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.function.Supplier;

@Slf4j
@Component
@RequiredArgsConstructor
public class RateLimitFilter extends OncePerRequestFilter {

    private final ProxyManager<String> bucketProxyManager;

    @Value("${application.rate-limit.login.max-attempts:5}")
    private int loginMaxAttempts;

    @Value("${application.rate-limit.login.window-seconds:3600}")
    private long loginWindowSeconds;

    @Value("${application.rate-limit.general.max-requests:60}")
    private int generalMaxRequests;

    @Value("${application.rate-limit.general.window-seconds:60}")
    private long generalWindowSeconds;

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain)
            throws ServletException, IOException {

        // CORS preflights must not burn rate-limit budget
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            filterChain.doFilter(request, response);
            return;
        }

        String clientIP = getClientIP(request);
        String path = request.getRequestURI();

        if (path.contains("/api/v1/auth/login")
                && !tryConsume("ratelimit:login:" + clientIP, loginMaxAttempts, loginWindowSeconds)) {
            log.warn("Login rate limit exceeded for IP: {}", clientIP);
            sendRateLimitResponse(response, "Too many login attempts. Please try again later.");
            return;
        }

        if (!tryConsume("ratelimit:general:" + clientIP, generalMaxRequests, generalWindowSeconds)) {
            log.warn("General rate limit exceeded for IP: {}", clientIP);
            sendRateLimitResponse(response, "Too many requests. Please try again later.");
            return;
        }

        filterChain.doFilter(request, response);
    }

    /**
     * Fails OPEN: if Redis/Bucket4j errors, allow the request. Abuse prevention degrading to
     * "unlimited" during an outage is far less harmful than a security control (the
     * blacklist) doing the same — that one fails closed.
     */
    private boolean tryConsume(String key, int capacity, long windowSeconds) {
        try {
            Supplier<BucketConfiguration> configSupplier = () -> BucketConfiguration.builder()
                    .addLimit(Bandwidth.classic(capacity, Refill.greedy(capacity, Duration.ofSeconds(windowSeconds))))
                    .build();

            Bucket bucket = bucketProxyManager.builder().build(key, configSupplier);
            return bucket.tryConsume(1);

        } catch (Exception e) {
            log.error("Rate limit check failed, failing open for key {}: {}", key, e.getMessage());
            return true;
        }
    }

    private void sendRateLimitResponse(HttpServletResponse response, String message) throws IOException {
        response.setStatus(429);
        response.setContentType("application/json");
        response.getWriter().write(String.format(
                "{\"error\":\"rate_limit_exceeded\",\"message\":\"%s\",\"timestamp\":\"%s\"}",
                message, Instant.now()));
    }

    /** Still trusts X-Forwarded-For — Phase 6 makes the gateway overwrite it so this is safe. */
    private String getClientIP(HttpServletRequest request) {
        String xfHeader = request.getHeader("X-Forwarded-For");
        if (xfHeader == null) return request.getRemoteAddr();
        return xfHeader.split(",")[0].trim();
    }
}