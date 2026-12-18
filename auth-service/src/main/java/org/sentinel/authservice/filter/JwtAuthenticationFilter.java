package org.sentinel.authservice.filter;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import org.sentinel.authservice.config.SecurityConfig;
import org.sentinel.authservice.service.TokenBlacklistService;
import org.sentinel.authservice.util.JwtUtil;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Arrays;

@Slf4j
@Component
@RequiredArgsConstructor
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final AntPathMatcher PATH_MATCHER = new AntPathMatcher();

    private final JwtUtil jwtUtil;
    private final UserDetailsService userDetailsService;
    private final TokenBlacklistService tokenBlacklistService;

    @Override
    protected void doFilterInternal(
            @NonNull HttpServletRequest request,
            @NonNull HttpServletResponse response,
            @NonNull FilterChain filterChain
    ) throws ServletException, IOException {

        if (isPublicEndpoint(request.getServletPath())) {
            filterChain.doFilter(request, response);
            return;
        }

        final String authHeader = request.getHeader("Authorization");

        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            filterChain.doFilter(request, response);
            return;
        }

        final String jwt = authHeader.substring(7);

        // Blacklist check runs OUTSIDE the general try/catch below and answers 503 on error.
        // Previously an exception here fell into the catch-all: the user stayed unauthenticated
        // (refused with a generic 401) and the log only said "authError".
        String jti;
        try {
            jti = jwtUtil.extractClaim(jwt, Claims::getId);
        } catch (JwtException | IllegalArgumentException e) {
            jti = null; // structurally invalid token: normal JWT error handling below
        }

        if (jti != null) {
            try {
                if (tokenBlacklistService.isTokenBlacklisted(jti)) {
                    log.warn("Attempt to use blacklisted token - JTI: {}", jti);
                    writeUnauthorized(response, "Please login to access.");
                    return;
                }
            } catch (Exception e) {
                log.error("Blacklist check failed (failing closed) - JTI: {}, error: {}", jti, e.getMessage(), e);
                response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
                response.setContentType("application/json");
                response.getWriter().write("{\"error\":\"Authentication temporarily unavailable. Please try again.\"}");
                return;
            }
        }

        try {
            final String userEmail = jwtUtil.extractUsername(jwt);

            if (userEmail != null && SecurityContextHolder.getContext().getAuthentication() == null) {
                authenticateUser(request, jwt, userEmail);
            }

        } catch (ExpiredJwtException e) {
            log.debug("JWT token expired: {}", e.getMessage());
            request.setAttribute("expired", true);
            request.setAttribute("errorMessage", "Token has expired");

        } catch (JwtException e) {
            log.error("JWT token validation error: {}", e.getMessage());
            request.setAttribute("invalid", true);
            request.setAttribute("errorMessage", "Invalid token");

        } catch (UsernameNotFoundException e) {
            log.error("User not found: {}", e.getMessage());
            request.setAttribute("userNotFound", true);
            request.setAttribute("errorMessage", "User not found");

        } catch (Exception e) {
            log.error("Authentication error: {}", e.getMessage(), e);
            request.setAttribute("authError", true);
            request.setAttribute("errorMessage", "Authentication failed");
        }

        filterChain.doFilter(request, response);
    }

    private void writeUnauthorized(HttpServletResponse response, String message) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json");
        response.getWriter().write("{\"error\":\"" + message + "\"}");
    }

    private void authenticateUser(HttpServletRequest request, String jwt, String userEmail) {
        try {
            UserDetails userDetails = userDetailsService.loadUserByUsername(userEmail);

            if (jwtUtil.isTokenValid(jwt, userDetails)) {
                UsernamePasswordAuthenticationToken authToken =
                        new UsernamePasswordAuthenticationToken(
                                userDetails,
                                null,
                                userDetails.getAuthorities()
                        );

                authToken.setDetails(
                        new WebAuthenticationDetailsSource().buildDetails(request)
                );

                SecurityContextHolder.getContext().setAuthentication(authToken);
                log.debug("User authenticated successfully: {}", userEmail);

            } else {
                log.warn("JWT token is invalid for user: {}", userEmail);
                request.setAttribute("invalid", true);
            }
        } catch (Exception e) {
            log.error("Error during user authentication: {}", e.getMessage());
            throw e;
        }
    }

    /** Same list SecurityConfig uses, matched as path patterns (not substrings). */
    private boolean isPublicEndpoint(String path) {
        return Arrays.stream(SecurityConfig.PUBLIC_ENDPOINTS)
                .anyMatch(pattern -> PATH_MATCHER.match(pattern, path));
    }
}