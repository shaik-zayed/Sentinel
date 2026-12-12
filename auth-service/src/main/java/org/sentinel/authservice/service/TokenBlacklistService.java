package org.sentinel.authservice.service;

import io.jsonwebtoken.Claims;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.sentinel.authservice.exception.TokenBlacklistException;
import org.sentinel.authservice.util.JwtUtil;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * Blacklist for ACCESS tokens, backed by Redis. Each entry's TTL equals the token's
 * remaining life, so it disappears on its own. Refresh tokens are NOT handled here;
 * they live in MySQL (RefreshTokenService).
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class TokenBlacklistService {

    private static final String KEY_PREFIX = "blacklist:jti:";

    private final StringRedisTemplate redisTemplate;
    private final JwtUtil jwtUtil;

    public void blacklistToken(String token, UUID userId, String reason) {
        try {
            String jti = jwtUtil.extractClaim(token, Claims::getId);
            Instant expiresAt = jwtUtil.extractExpirationAsInstantTime(token);
            long ttlSeconds = Duration.between(Instant.now(), expiresAt).getSeconds();

            if (ttlSeconds <= 0) {
                log.debug("Skipped blacklisting already-expired token, JTI: {}", jti);
                return;
            }

            redisTemplate.opsForValue().set(KEY_PREFIX + jti, reason, Duration.ofSeconds(ttlSeconds));
            log.info("Blacklisted access token - JTI: {}, User: {}, Reason: {}, TTL: {}s",
                    jti, userId, reason, ttlSeconds);

        } catch (Exception e) {
            log.error("Failed to blacklist token: {}", e.getMessage(), e);
            throw new TokenBlacklistException("Token blacklisting failed", e);
        }
    }

    /** Callers on the authentication path must treat an exception here as "deny". */
    public boolean isTokenBlacklisted(String jti) {
        return Boolean.TRUE.equals(redisTemplate.hasKey(KEY_PREFIX + jti));
    }

    public boolean isTokenBlacklistedByToken(String token) {
        String jti = jwtUtil.extractClaim(token, Claims::getId);
        return isTokenBlacklisted(jti);
    }
}