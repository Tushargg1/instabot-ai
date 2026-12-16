package com.example.instagramreelai.controller;

import com.example.instagramreelai.config.AppProperties;
import com.example.instagramreelai.security.AuthCookieUtil;
import com.example.instagramreelai.service.PortalAuthService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;

@RestController
@RequestMapping("/api/public/portal-auth")
@RequiredArgsConstructor
public class PublicPortalAuthController {

    private static final int MAX_REQUESTS_PER_IP_WINDOW = 10;
    private static final long WINDOW_SECONDS = 300; // 5 minutes
    private final Map<String, Deque<Instant>> ipRequestWindows = new ConcurrentHashMap<>();

    private final PortalAuthService portalAuthService;
    private final AppProperties appProperties;

    private boolean isRateLimited(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        String ip = (forwarded != null && !forwarded.isBlank())
                ? forwarded.split(",")[0].trim()
                : request.getRemoteAddr();
        if (ip == null || ip.isBlank()) ip = "unknown";

        Instant cutoff = Instant.now().minusSeconds(WINDOW_SECONDS);
        Deque<Instant> timestamps = ipRequestWindows.computeIfAbsent(ip, k -> new ConcurrentLinkedDeque<>());
        synchronized (timestamps) {
            while (!timestamps.isEmpty() && timestamps.peekFirst().isBefore(cutoff)) {
                timestamps.pollFirst();
            }
            if (timestamps.size() >= MAX_REQUESTS_PER_IP_WINDOW) {
                return true;
            }
            timestamps.addLast(Instant.now());
            return false;
        }
    }

    @PostMapping("/request-otp")
    public ResponseEntity<?> requestOtp(@RequestBody Map<String, String> body, HttpServletRequest request) {
        if (isRateLimited(request)) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(Map.of("error", "Too many code requests. Please wait a few minutes and try again."));
        }
        try {
            String username = body != null ? body.get("username") : null;
            var res = portalAuthService.requestDmOtp(username);
            return ResponseEntity.ok(Map.of(
                    "status", "OTP_SENT",
                    "username", res.username(),
                    "displayName", res.displayName() != null ? res.displayName() : "",
                    "expiresInMinutes", res.expiresInMinutes(),
                    "message", "Verification code sent to @" + res.username() + " in Instagram DM!"
            ));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(422).body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/verify-otp")
    public ResponseEntity<?> verifyOtp(
            @RequestBody Map<String, String> body,
            HttpServletRequest request,
            HttpServletResponse response) {
        if (isRateLimited(request)) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(Map.of("error", "Too many verification attempts. Please wait a few minutes and try again."));
        }
        try {
            String username = body != null ? body.get("username") : null;
            String code = body != null ? body.get("code") : null;
            var res = portalAuthService.verifyDmOtp(username, code);
            long maxAgeSec = Math.max(60L, appProperties.getJwt().getExpirationMs() / 1000L);
            AuthCookieUtil.addAuthCookie(request, response, AuthCookieUtil.PORTAL_COOKIE_NAME, res.token(), maxAgeSec);
            return ResponseEntity.ok(Map.of(
                    "authenticated", true,
                    "username", res.username(),
                    "displayName", res.displayName() != null ? res.displayName() : res.username(),
                    "profilePicUrl", res.profilePicUrl() != null ? res.profilePicUrl() : "",
                    "igsid", res.igsid(),
                    "role", "IG_USER"
            ));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/login")
    public ResponseEntity<?> loginWithPassword(
            @RequestBody Map<String, String> body,
            HttpServletRequest request,
            HttpServletResponse response) {
        if (isRateLimited(request)) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(Map.of("error", "Too many login attempts. Please wait a few minutes and try again."));
        }
        try {
            String username = body != null ? body.get("username") : null;
            String password = body != null ? body.get("password") : null;
            var res = portalAuthService.loginWithPassword(username, password);
            long maxAgeSec = Math.max(60L, appProperties.getJwt().getExpirationMs() / 1000L);
            AuthCookieUtil.addAuthCookie(request, response, AuthCookieUtil.PORTAL_COOKIE_NAME, res.token(), maxAgeSec);
            return ResponseEntity.ok(Map.of(
                    "authenticated", true,
                    "username", res.username(),
                    "displayName", res.displayName() != null ? res.displayName() : res.username(),
                    "profilePicUrl", res.profilePicUrl() != null ? res.profilePicUrl() : "",
                    "igsid", res.igsid(),
                    "role", "IG_USER"
            ));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(422).body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/logout")
    public ResponseEntity<?> logout(HttpServletRequest request, HttpServletResponse response) {
        AuthCookieUtil.clearAuthCookie(request, response, AuthCookieUtil.PORTAL_COOKIE_NAME);
        return ResponseEntity.ok(Map.of("status", "LOGGED_OUT"));
    }
}
