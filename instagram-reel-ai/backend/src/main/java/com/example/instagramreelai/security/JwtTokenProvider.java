package com.example.instagramreelai.security;

import com.example.instagramreelai.config.AppProperties;
import com.example.instagramreelai.entity.AppUser;
import com.example.instagramreelai.repository.AppUserRepository;
import com.example.instagramreelai.service.UserSettingsService;
import io.jsonwebtoken.*;
import io.jsonwebtoken.security.Keys;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Date;
import java.util.Optional;

@Slf4j
@Component
public class JwtTokenProvider {

    private static final String WEAK_PLACEHOLDER = "change_me_to_a_long_random_secret";

    private final AppProperties appProperties;
    private final AppUserRepository userRepository;
    private final UserSettingsService userSettingsService;
    private SecretKey key;

    public JwtTokenProvider(AppProperties appProperties) {
        this(appProperties, null, null);
    }

    @Autowired
    public JwtTokenProvider(
            AppProperties appProperties,
            AppUserRepository userRepository,
            UserSettingsService userSettingsService) {
        this.appProperties = appProperties;
        this.userRepository = userRepository;
        this.userSettingsService = userSettingsService;
    }

    @PostConstruct
    public void init() {
        String secret = appProperties.getJwt().getSecret();
        if (isWeakOrMissing(secret)) {
            secret = loadOrCreateDbSigningSecret();
            if (isWeakOrMissing(secret)) {
                secret = generateStrongSecret();
                log.warn("Generated ephemeral 256-bit JWT signing secret (set JWT_SECRET env var for persistence across restarts).");
            }
        }
        this.key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
    }

    private boolean isWeakOrMissing(String secret) {
        return secret == null
                || secret.isBlank()
                || WEAK_PLACEHOLDER.equals(secret.trim())
                || secret.getBytes(StandardCharsets.UTF_8).length < 32;
    }

    private String loadOrCreateDbSigningSecret() {
        if (userRepository == null || userSettingsService == null) {
            return null;
        }
        try {
            Optional<AppUser> adminOpt = userRepository.findFirstByRoleOrderByCreatedAtAsc("ADMIN");
            if (adminOpt.isEmpty()) {
                adminOpt = userRepository.findAll().stream().findFirst();
            }
            if (adminOpt.isEmpty()) {
                return null;
            }
            AppUser holder = adminOpt.get();
            Optional<String> existing = userSettingsService.getSetting(holder.getId(), UserSettingsService.SYSTEM_JWT_SECRET);
            if (existing.isPresent() && !isWeakOrMissing(existing.get())) {
                log.info("Loaded persisted 256-bit JWT signing secret from encrypted DB settings.");
                return existing.get();
            }
            String generated = generateStrongSecret();
            userSettingsService.saveSetting(holder.getId(), UserSettingsService.SYSTEM_JWT_SECRET, generated);
            log.info("Generated and encrypted new 256-bit JWT signing secret in DB settings.");
            return generated;
        } catch (Exception e) {
            log.warn("Could not load/save DB JWT signing secret: {}", e.getMessage());
            return null;
        }
    }

    private static String generateStrongSecret() {
        byte[] bytes = new byte[48];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public String generateToken(String username, String role) {
        Date now = new Date();
        Date expiry = new Date(now.getTime() + appProperties.getJwt().getExpirationMs());

        return Jwts.builder()
                .subject(username)
                .claim("role", role)
                .issuedAt(now)
                .expiration(expiry)
                .signWith(key)
                .compact();
    }

    public String generatePortalUserToken(String igsid, String instagramUsername) {
        Date now = new Date();
        Date expiry = new Date(now.getTime() + appProperties.getJwt().getExpirationMs());

        return Jwts.builder()
                .subject(instagramUsername)
                .claim("role", "IG_USER")
                .claim("igsid", igsid)
                .issuedAt(now)
                .expiration(expiry)
                .signWith(key)
                .compact();
    }

    public String getUsernameFromToken(String token) {
        return parseClaims(token).getSubject();
    }

    public String getRoleFromToken(String token) {
        return parseClaims(token).get("role", String.class);
    }

    public String getIgsidFromToken(String token) {
        return parseClaims(token).get("igsid", String.class);
    }

    public boolean validateToken(String token) {
        try {
            parseClaims(token);
            return true;
        } catch (JwtException | IllegalArgumentException e) {
            return false;
        }
    }

    private Claims parseClaims(String token) {
        return Jwts.parser()
                .verifyWith(key)
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }
}
