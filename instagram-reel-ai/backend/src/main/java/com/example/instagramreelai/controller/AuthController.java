package com.example.instagramreelai.controller;

import com.example.instagramreelai.dto.AuthRequest;
import com.example.instagramreelai.dto.AuthResponse;
import com.example.instagramreelai.dto.RegisterRequest;
import com.example.instagramreelai.entity.AppUser;
import com.example.instagramreelai.repository.AppUserRepository;
import com.example.instagramreelai.security.JwtTokenProvider;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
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

    @PostMapping("/login")
    public ResponseEntity<?> login(@Valid @RequestBody AuthRequest request) {
        try {
            log.info("Login attempt for user: {}", request.getUsername());
            AppUser user = userRepository.findByUsername(request.getUsername())
                    .orElse(null);

            if (user == null || !passwordEncoder.matches(request.getPassword(), user.getPasswordHash())) {
                log.warn("Login failed: invalid credentials for user '{}'", request.getUsername());
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
            }

            if (!Boolean.TRUE.equals(user.getActive())) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
            }

            String token = jwtTokenProvider.generateToken(user.getUsername(), user.getRole());
            log.info("Login successful for user: {}", user.getUsername());
            return ResponseEntity.ok(new AuthResponse(token, user.getUsername(), user.getRole()));
        } catch (Exception e) {
            log.error("Login error for user '{}': {} - {}", request.getUsername(), e.getClass().getName(), e.getMessage(), e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("error", "AUTH_ERROR", "message", e.getClass().getSimpleName() + ": " + e.getMessage()));
        }
    }

    @PostMapping("/register")
    public ResponseEntity<?> register(@Valid @RequestBody RegisterRequest request) {
        try {
            if (userRepository.existsByUsername(request.getUsername())) {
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
            return ResponseEntity.status(HttpStatus.CREATED)
                    .body(new AuthResponse(token, user.getUsername(), user.getRole()));
        } catch (Exception e) {
            log.error("Register error for user '{}': {} - {}", request.getUsername(), e.getClass().getName(), e.getMessage(), e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("error", "REGISTER_ERROR", "message", e.getClass().getSimpleName() + ": " + e.getMessage()));
        }
    }

    @GetMapping("/diag")
    public ResponseEntity<?> diagnostic() {
        try {
            long userCount = userRepository.count();
            String tokenTest = jwtTokenProvider.generateToken("diag-test", "ADMIN");
            boolean tokenValid = jwtTokenProvider.validateToken(tokenTest);

            // Test password matching
            String pwTest = "N/A";
            String storedHash = "N/A";
            try {
                var adminOpt = userRepository.findByUsername("admin");
                if (adminOpt.isPresent()) {
                    storedHash = adminOpt.get().getPasswordHash();
                    // Try matching
                    boolean matches = passwordEncoder.matches("admin123", storedHash);
                    pwTest = "matches=" + matches + " hashPrefix=" + storedHash.substring(0, Math.min(10, storedHash.length()));
                } else {
                    pwTest = "admin user not found";
                }
            } catch (Exception pe) {
                pwTest = "ERROR: " + pe.getClass().getSimpleName() + ": " + pe.getMessage();
            }

            // Test encoding a new password
            String newHash = "N/A";
            try {
                newHash = passwordEncoder.encode("test123").substring(0, 20) + "...";
            } catch (Exception ee) {
                newHash = "ERROR: " + ee.getClass().getSimpleName() + ": " + ee.getMessage();
            }

            return ResponseEntity.ok(Map.of(
                    "dbConnection", "OK",
                    "userCount", userCount,
                    "jwtGeneration", tokenTest.substring(0, 20) + "...",
                    "jwtValidation", tokenValid,
                    "passwordTest", pwTest,
                    "storedHash", storedHash.substring(0, Math.min(15, storedHash.length())) + "...",
                    "newEncode", newHash
            ));
        } catch (Exception e) {
            log.error("Diag error", e);
            return ResponseEntity.status(500).body(Map.of(
                    "error", e.getClass().getName(),
                    "message", e.getMessage() != null ? e.getMessage() : "null"
            ));
        }
    }
}
