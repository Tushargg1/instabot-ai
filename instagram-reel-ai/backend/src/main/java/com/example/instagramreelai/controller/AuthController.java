package com.example.instagramreelai.controller;

import com.example.instagramreelai.dto.AuthRequest;
import com.example.instagramreelai.dto.AuthResponse;
import com.example.instagramreelai.dto.RegisterRequest;
import com.example.instagramreelai.entity.AppUser;
import com.example.instagramreelai.repository.AppUserRepository;
import com.example.instagramreelai.config.AppProperties;
import com.example.instagramreelai.security.AuthCookieUtil;
import com.example.instagramreelai.security.JwtTokenProvider;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@Slf4j
@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AppUserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenProvider jwtTokenProvider;
    private final AppProperties appProperties;

    @PostMapping("/login")
    public ResponseEntity<?> login(
            @Valid @RequestBody AuthRequest request,
            HttpServletRequest httpReq,
            HttpServletResponse httpRes) {
        try {
            String loginId = request.getUsername() != null ? request.getUsername().trim() : "";
            log.info("Login attempt for user: {}", loginId);
            AppUser user = userRepository.findByUsernameIgnoreCase(loginId)
                    .or(() -> userRepository.findByEmailIgnoreCase(loginId))
                    .orElse(null);

            if (user == null || !passwordEncoder.matches(request.getPassword(), user.getPasswordHash())) {
                log.warn("Login failed: invalid credentials for user '{}'", loginId);
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
            }

            if (!Boolean.TRUE.equals(user.getActive())) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
            }

            String token = jwtTokenProvider.generateToken(user.getUsername(), user.getRole());
            long maxAgeSec = Math.max(60L, appProperties.getJwt().getExpirationMs() / 1000L);
            AuthCookieUtil.addAuthCookie(httpReq, httpRes, AuthCookieUtil.ADMIN_COOKIE_NAME, token, maxAgeSec);
            log.info("Login successful for user: {}", user.getUsername());
            return ResponseEntity.ok(new AuthResponse(token, user.getUsername(), user.getRole()));
        } catch (Exception e) {
            log.error("Login error for user '{}': {} - {}", request.getUsername(), e.getClass().getName(), e.getMessage(), e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("error", "AUTH_ERROR", "message", e.getClass().getSimpleName() + ": " + e.getMessage()));
        }
    }

    @PostMapping("/logout")
    public ResponseEntity<?> logout(HttpServletRequest httpReq, HttpServletResponse httpRes) {
        AuthCookieUtil.clearAuthCookie(httpReq, httpRes, AuthCookieUtil.ADMIN_COOKIE_NAME);
        return ResponseEntity.ok(Map.of("status", "LOGGED_OUT"));
    }

    @GetMapping("/me")
    public ResponseEntity<?> me(Authentication auth) {
        if (auth == null || !auth.isAuthenticated()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        String role = auth.getAuthorities().stream()
                .map(a -> a.getAuthority().replaceFirst("^ROLE_", ""))
                .findFirst()
                .orElse("USER");
        if ("IG_USER".equals(role)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.ok(Map.of(
                "authenticated", true,
                "username", auth.getName(),
                "role", role
        ));
    }

    @PostMapping("/register")
    public ResponseEntity<?> register(
            @Valid @RequestBody RegisterRequest request,
            HttpServletRequest httpReq,
            HttpServletResponse httpRes) {
        try {
            boolean allowPublicReg = Boolean.parseBoolean(System.getenv().getOrDefault("ALLOW_PUBLIC_REGISTRATION", "false"));
            if (!allowPublicReg && userRepository.count() > 0) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN)
                        .body(Map.of("error", "Public registration is disabled. Please sign in with an existing account or use the Instagram User Portal."));
            }
            if (userRepository.existsByUsernameIgnoreCase(request.getUsername())) {
                return ResponseEntity.badRequest().body(Map.of("error", "Username already taken"));
            }

            AppUser user = AppUser.builder()
                    .username(request.getUsername())
                    .passwordHash(passwordEncoder.encode(request.getPassword()))
                    .email(request.getEmail())
                    .displayName(request.getDisplayName())
                    .role("USER")
                    .active(true)
                    .build();
            userRepository.save(user);

            String token = jwtTokenProvider.generateToken(user.getUsername(), user.getRole());
            long maxAgeSec = Math.max(60L, appProperties.getJwt().getExpirationMs() / 1000L);
            AuthCookieUtil.addAuthCookie(httpReq, httpRes, AuthCookieUtil.ADMIN_COOKIE_NAME, token, maxAgeSec);
            return ResponseEntity.status(HttpStatus.CREATED)
                    .body(new AuthResponse(token, user.getUsername(), user.getRole()));
        } catch (Exception e) {
            log.error("Register error for user '{}': {} - {}", request.getUsername(), e.getClass().getName(), e.getMessage(), e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("error", "REGISTER_ERROR", "message", e.getClass().getSimpleName() + ": " + e.getMessage()));
        }
    }
}
