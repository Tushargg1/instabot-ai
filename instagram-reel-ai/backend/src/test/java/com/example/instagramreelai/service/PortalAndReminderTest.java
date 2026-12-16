package com.example.instagramreelai.service;

import com.example.instagramreelai.config.AppProperties;
import com.example.instagramreelai.entity.DmUserAccount;
import com.example.instagramreelai.repository.*;
import com.example.instagramreelai.security.JwtTokenProvider;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class PortalAndReminderTest {

    @Test
    void normalizeUsernameStripsAtAndLowercases() {
        assertEquals("tushrr.x", PortalAuthService.normalizeUsername("  @Tushrr.X  "));
        assertEquals("workeraszz", PortalAuthService.normalizeUsername("@@WorkerAszz"));
        assertEquals("", PortalAuthService.normalizeUsername("   "));
    }

    @Test
    void jwtTokenProviderEmbedsRoleAndIgsidForPortalUsers() {
        AppProperties props = new AppProperties();
        props.getJwt().setSecret("super-secret-test-key-with-at-least-32-characters-123456");
        props.getJwt().setExpirationMs(3600_000L);
        JwtTokenProvider provider = new JwtTokenProvider(props);
        provider.init();

        String token = provider.generatePortalUserToken("1533223205231035", "tushrr.x");
        assertTrue(provider.validateToken(token));
        assertEquals("tushrr.x", provider.getUsernameFromToken(token));
        assertEquals("IG_USER", provider.getRoleFromToken(token));
        assertEquals("1533223205231035", provider.getIgsidFromToken(token));
    }

    @Test
    void jwtTokenProviderRejectsWeakPlaceholderAndGeneratesStrongDbSecret() {
        AppProperties props = new AppProperties();
        props.getJwt().setSecret("change_me_to_a_long_random_secret");
        props.getJwt().setExpirationMs(3600_000L);

        var adminId = java.util.UUID.randomUUID();
        var adminUser = com.example.instagramreelai.entity.AppUser.builder()
                .id(adminId)
                .username("admin@example.com")
                .role("ADMIN")
                .build();
        AppUserRepository userRepo = mock(AppUserRepository.class);
        UserSettingsService settingsService = mock(UserSettingsService.class);
        org.mockito.Mockito.when(userRepo.findFirstByRoleOrderByCreatedAtAsc("ADMIN"))
                .thenReturn(java.util.Optional.of(adminUser));
        org.mockito.Mockito.when(settingsService.getSetting(adminId, UserSettingsService.SYSTEM_JWT_SECRET))
                .thenReturn(java.util.Optional.empty());

        JwtTokenProvider provider = new JwtTokenProvider(props, userRepo, settingsService);
        provider.init();

        org.mockito.ArgumentCaptor<String> savedSecret = org.mockito.ArgumentCaptor.forClass(String.class);
        org.mockito.Mockito.verify(settingsService).saveSetting(
                org.mockito.Mockito.eq(adminId),
                org.mockito.Mockito.eq(UserSettingsService.SYSTEM_JWT_SECRET),
                savedSecret.capture()
        );
        assertNotEquals("change_me_to_a_long_random_secret", savedSecret.getValue());
        assertTrue(savedSecret.getValue().length() >= 48);

        String validToken = provider.generateToken("admin@example.com", "ADMIN");
        assertTrue(provider.validateToken(validToken));

        String weakForgedToken = io.jsonwebtoken.Jwts.builder()
                .subject("attacker")
                .signWith(io.jsonwebtoken.security.Keys.hmacShaKeyFor(
                        "change_me_to_a_long_random_secret".getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                .compact();
        assertFalse(provider.validateToken(weakForgedToken));
    }

    @Test
    void deterministicReminderParserHandlesRelativeAndClockTimes() {
        AppProperties props = new AppProperties();
        ReminderService service = new ReminderService(
                mock(UserReminderRepository.class),
                mock(DmUserAccountRepository.class),
                mock(ReelRepository.class),
                mock(ReelRequestRepository.class),
                mock(ReelResourceRepository.class),
                mock(PortalAuthService.class),
                mock(com.example.instagramreelai.instagram.InstagramClient.class),
                props,
                new ObjectMapper()
        );

        DmUserAccount account = DmUserAccount.builder()
                .igsid("111")
                .pendingReminderPrompt("Apply for Google Internship")
                .pendingReminderAt(Instant.now().plus(6, ChronoUnit.HOURS))
                .build();

        ReminderService.ParsedReminder rel = service.deterministicParse("remind me in 2 hours", account);
        assertNotNull(rel);
        assertEquals("Apply for Google Internship", rel.title());
        long diffMins = ChronoUnit.MINUTES.between(Instant.now(), rel.remindAt());
        assertTrue(diffMins >= 118 && diffMins <= 122, "Expected ~120 mins ahead, got " + diffMins);

        ReminderService.ParsedReminder tod = service.deterministicParse("remind me tomorrow at 10:30 am", account);
        assertNotNull(tod);
        assertTrue(tod.remindAt().isAfter(Instant.now()));
    }

    @Test
    void sanitizeHttpUrlRejectsUnsafeSchemes() {
        assertEquals("https://example.com/job", ReminderService.sanitizeHttpUrl("  https://example.com/job "));
        assertEquals("http://example.com", ReminderService.sanitizeHttpUrl("http://example.com"));
        assertNull(ReminderService.sanitizeHttpUrl("   "));
        assertThrows(IllegalArgumentException.class, () -> ReminderService.sanitizeHttpUrl("javascript:alert(1)"));
        assertThrows(IllegalArgumentException.class, () -> ReminderService.sanitizeHttpUrl("data:text/html,<script>alert(1)</script>"));
    }

    @Test
    void resolveThumbnailFetchUrlHandlesInstagramAndYouTube() {
        var igReel = com.example.instagramreelai.entity.Reel.builder()
                .sourceUrl("https://www.instagram.com/reel/Dgj880Pztgn/")
                .build();
        assertEquals("https://www.instagram.com/p/Dgj880Pztgn/media/?size=l",
                ReelThumbnailService.resolveThumbnailFetchUrl(igReel));

        var ytShort = com.example.instagramreelai.entity.Reel.builder()
                .sourceUrl("https://youtube.com/shorts/abc123XYZ")
                .build();
        assertEquals("https://i.ytimg.com/vi/abc123XYZ/hqdefault.jpg",
                ReelThumbnailService.resolveThumbnailFetchUrl(ytShort));
    }
}
