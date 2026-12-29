package com.example.instagramreelai.service;

import com.example.instagramreelai.config.AppProperties;
import com.example.instagramreelai.entity.DmAuthChallenge;
import com.example.instagramreelai.entity.DmUserAccount;
import com.example.instagramreelai.entity.InstagramAccount;
import com.example.instagramreelai.entity.InstagramWebhookEvent;
import com.example.instagramreelai.instagram.InstagramClient;
import com.example.instagramreelai.instagram.InstagramUserProfile;
import com.example.instagramreelai.repository.*;
import com.example.instagramreelai.security.JwtTokenProvider;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class PortalAuthService {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int OTP_TTL_MINUTES = 10;
    private static final int MAX_ATTEMPTS = 5;
    private static final long OTP_COOLDOWN_SECONDS = 45;

    private final Map<String, Instant> lastOtpRequestByUser = new ConcurrentHashMap<>();

    private final DmUserAccountRepository userAccountRepository;
    private final DmAuthChallengeRepository challengeRepository;
    private final ReelRequestRepository reelRequestRepository;
    private final WebhookEventRepository webhookEventRepository;
    private final InstagramAccountRepository instagramAccountRepository;
    private final InstagramUserProfileService userProfileService;
    private final InstagramClient instagramClient;
    private final EncryptionService encryptionService;
    private final AppProperties appProperties;
    private final JwtTokenProvider jwtTokenProvider;
    private final PasswordEncoder passwordEncoder;
    private final ObjectMapper objectMapper;

    public static String normalizeUsername(String raw) {
        if (raw == null) return "";
        return raw.trim().replaceFirst("^@+", "").toLowerCase(Locale.ROOT);
    }

    /**
     * Resolves an Instagram username to its IGSID, using cached dm_user_accounts first
     * and scanning known DM/Reel senders via InstagramUserProfileService if needed.
     */
    @Transactional
    public Optional<DmUserAccount> resolveAccountByUsername(String rawUsername) {
        String clean = normalizeUsername(rawUsername);
        if (clean.isBlank()) return Optional.empty();

        Optional<DmUserAccount> cached = userAccountRepository.findByInstagramUsernameIgnoreCase(clean);
        if (cached.isPresent()) {
            return cached;
        }

        // Scan distinct sender IDs from Reel requests and DM webhook events (skipping already-cached IGSIDs)
        String botAccountId = resolveBotAccountId();
        Set<String> alreadyCachedIgsids = userAccountRepository.findAll().stream()
                .filter(a -> a.getInstagramUsername() != null && !a.getInstagramUsername().isBlank())
                .map(DmUserAccount::getIgsid)
                .collect(Collectors.toSet());
        Set<String> candidateIds = new LinkedHashSet<>();
        candidateIds.addAll(reelRequestRepository.findDistinctSenderIds());
        candidateIds.addAll(webhookEventRepository.findDistinctSenderIds());

        for (String senderId : candidateIds) {
            if (senderId == null || senderId.isBlank() || senderId.equals(botAccountId)) continue;
            if (alreadyCachedIgsids.contains(senderId)) continue;
            try {
                Optional<InstagramUserProfile> profileOpt = userProfileService.getProfile(senderId);
                if (profileOpt.isPresent()) {
                    InstagramUserProfile profile = profileOpt.get();
                    DmUserAccount saved = upsertUserAccount(senderId, profile);
                    if (profile.getUsername() != null && normalizeUsername(profile.getUsername()).equals(clean)) {
                        return Optional.of(saved);
                    }
                }
            } catch (Exception e) {
                log.debug("Profile lookup skipped for senderId={}: {}", senderId, e.getMessage());
            }
        }
        return Optional.empty();
    }

    @Transactional
    public DmUserAccount getOrCreateByIgsid(String igsid) {
        return userAccountRepository.findByIgsid(igsid).orElseGet(() -> {
            Optional<InstagramUserProfile> profileOpt = userProfileService.getProfile(igsid);
            if (profileOpt.isPresent()) {
                return upsertUserAccount(igsid, profileOpt.get());
            }
            return userAccountRepository.save(DmUserAccount.builder().igsid(igsid).build());
        });
    }

    @Transactional
    public DmUserAccount upsertUserAccount(String igsid, InstagramUserProfile profile) {
        DmUserAccount account = userAccountRepository.findByIgsid(igsid)
                .orElseGet(() -> DmUserAccount.builder().igsid(igsid).build());
        if (profile.getUsername() != null && !profile.getUsername().isBlank()) {
            account.setInstagramUsername(normalizeUsername(profile.getUsername()));
        }
        if (profile.getName() != null && !profile.getName().isBlank()) {
            account.setDisplayName(profile.getName());
        }
        if (profile.getProfilePic() != null && !profile.getProfilePic().isBlank()) {
            account.setProfilePicUrl(profile.getProfilePic());
        }
        return userAccountRepository.save(account);
    }

    /**
     * Generates a 6-digit OTP and sends it directly to the user's Instagram DM chat.
     */
    @Transactional
    public OtpRequestResult requestDmOtp(String rawUsername) {
        String cleanUsername = normalizeUsername(rawUsername);
        if (cleanUsername.isBlank()) {
            throw new IllegalArgumentException("Please enter your Instagram username.");
        }

        Instant lastReq = lastOtpRequestByUser.get(cleanUsername);
        if (lastReq != null && Instant.now().isBefore(lastReq.plusSeconds(OTP_COOLDOWN_SECONDS))) {
            long waitSec = ChronoUnit.SECONDS.between(Instant.now(), lastReq.plusSeconds(OTP_COOLDOWN_SECONDS)) + 1;
            throw new IllegalArgumentException("Please wait " + waitSec + "s before requesting another login code.");
        }

        Optional<DmUserAccount> userOpt = resolveAccountByUsername(cleanUsername);
        if (userOpt.isEmpty()) {
            throw new IllegalStateException(
                    "We couldn't find a DM thread for @" + cleanUsername + " yet. Send 'hi' or any Reel to our Instagram account first, then request your login code again.");
        }

        DmUserAccount userAccount = userOpt.get();
        String igsid = userAccount.getIgsid();
        String otp = String.format("%06d", RANDOM.nextInt(1_000_000));
        Instant expiresAt = Instant.now().plus(OTP_TTL_MINUTES, ChronoUnit.MINUTES);

        DmAuthChallenge challenge = DmAuthChallenge.builder()
                .instagramUsername(cleanUsername)
                .igsid(igsid)
                .otpCode(otp)
                .expiresAt(expiresAt)
                .attempts(0)
                .used(false)
                .build();
        challengeRepository.save(challenge);

        String dmMessage = "🔐 Your Reel Intelligence Login Code: " + otp + "\n\n"
                + "Enter this 6-digit code on the portal to view your Reels, saved links & reminders.\n"
                + "⏳ Expires in " + OTP_TTL_MINUTES + " minutes. Never share this code with anyone.";

        String accountId = resolveBotAccountId();
        String accessToken = resolveBotAccessToken(accountId);
        if (accountId == null || accessToken == null || accessToken.isBlank()) {
            throw new IllegalStateException("Instagram messaging is not configured on the server yet.");
        }

        boolean sent = instagramClient.sendReply(accountId, igsid, dmMessage, accessToken);
        if (!sent) {
            throw new IllegalStateException(
                    "Instagram did not allow sending the DM right now (Meta requires an active DM within the last 24 hours). Send 'hi' to our Instagram DM first and try again!");
        }
        lastOtpRequestByUser.put(cleanUsername, Instant.now());
        persistOutgoingBotDm(accountId, igsid, dmMessage);
        log.info("Sent DM OTP login code to @{} (igsid={})", cleanUsername, igsid);

        return new OtpRequestResult(cleanUsername, userAccount.getDisplayName(), OTP_TTL_MINUTES);
    }

    /**
     * Generates and sends a 6-digit login OTP directly in reply to an incoming DM
     * (handles users whose 24-hour Meta messaging window had expired).
     */
    @Transactional
    public Optional<String> handleLoginCommandDm(String senderId, String rawText) {
        if (rawText == null || rawText.isBlank()) return Optional.empty();
        String lower = rawText.trim().toLowerCase(Locale.ROOT);
        boolean isLoginCmd = lower.equals("login") || lower.equals("otp") || lower.equals("code")
                || lower.equals("portal") || lower.equals("vault") || lower.equals("my reels")
                || lower.equals("get code") || lower.equals("send code");
        if (!isLoginCmd) return Optional.empty();

        DmUserAccount userAccount = getOrCreateByIgsid(senderId);
        String username = userAccount.getInstagramUsername();
        if (username == null || username.isBlank()) {
            username = "ig_" + senderId;
            userAccount.setInstagramUsername(username);
            userAccountRepository.save(userAccount);
        }

        String otp = String.format("%06d", RANDOM.nextInt(1_000_000));
        Instant expiresAt = Instant.now().plus(OTP_TTL_MINUTES, ChronoUnit.MINUTES);
        challengeRepository.save(DmAuthChallenge.builder()
                .instagramUsername(username)
                .igsid(senderId)
                .otpCode(otp)
                .expiresAt(expiresAt)
                .attempts(0)
                .used(false)
                .build());
        lastOtpRequestByUser.put(username, Instant.now());

        return Optional.of("🔐 Your UniReelVerse Login Code: " + otp + "\n\n"
                + "👤 Username: @" + username + "\n"
                + "🌐 Open Portal: https://unireelverse.vercel.app\n"
                + "⏳ Expires in " + OTP_TTL_MINUTES + " minutes.");
    }

    /**
     * Verifies the DM OTP code and returns a scoped ROLE_IG_USER JWT token.
     */
    @Transactional
    public PortalAuthResult verifyDmOtp(String rawUsername, String rawCode) {
        String cleanUsername = normalizeUsername(rawUsername);
        String code = rawCode != null ? rawCode.trim() : "";
        if (cleanUsername.isBlank() || code.isBlank()) {
            throw new IllegalArgumentException("Username and 6-digit code are required.");
        }

        DmAuthChallenge challenge = challengeRepository
                .findTopByInstagramUsernameIgnoreCaseAndUsedFalseOrderByCreatedAtDesc(cleanUsername)
                .orElseThrow(() -> new IllegalArgumentException("No active login code found. Please request a new code."));

        if (Instant.now().isAfter(challenge.getExpiresAt())) {
            challenge.setUsed(true);
            challengeRepository.save(challenge);
            throw new IllegalArgumentException("Your login code has expired. Please request a new one.");
        }

        if (challenge.getAttempts() >= MAX_ATTEMPTS) {
            challenge.setUsed(true);
            challengeRepository.save(challenge);
            throw new IllegalArgumentException("Too many incorrect attempts. Please request a new code.");
        }

        boolean codeMatches = MessageDigest.isEqual(
                challenge.getOtpCode().getBytes(StandardCharsets.UTF_8),
                code.getBytes(StandardCharsets.UTF_8)
        );
        if (!codeMatches) {
            challenge.setAttempts(challenge.getAttempts() + 1);
            challengeRepository.save(challenge);
            throw new IllegalArgumentException("Invalid verification code. Check your Instagram DM and try again.");
        }

        challenge.setUsed(true);
        challengeRepository.save(challenge);

        DmUserAccount account = userAccountRepository.findByIgsid(challenge.getIgsid())
                .orElseGet(() -> DmUserAccount.builder()
                        .igsid(challenge.getIgsid())
                        .instagramUsername(cleanUsername)
                        .build());
        account.setLastLoginAt(Instant.now());
        account.setLastOtpVerifiedAt(Instant.now());
        if (account.getInstagramUsername() == null || account.getInstagramUsername().isBlank()) {
            account.setInstagramUsername(cleanUsername);
        }
        userAccountRepository.save(account);

        String token = jwtTokenProvider.generatePortalUserToken(account.getIgsid(), cleanUsername);
        return new PortalAuthResult(
                token,
                cleanUsername,
                account.getDisplayName(),
                account.getProfilePicUrl(),
                account.getIgsid()
        );
    }

    /**
     * Authenticates an Instagram portal user with their Instagram username and password.
     */
    @Transactional
    public PortalAuthResult loginWithPassword(String rawUsername, String rawPassword) {
        String cleanUsername = normalizeUsername(rawUsername);
        if (cleanUsername.isBlank() || rawPassword == null || rawPassword.isBlank()) {
            throw new IllegalArgumentException("Instagram username and password are required.");
        }

        DmUserAccount account = resolveAccountByUsername(cleanUsername)
                .orElseThrow(() -> new IllegalStateException(
                        "We couldn't find an account for @" + cleanUsername + " yet. Send 'hi' to @unireelverse.in on Instagram or sign in with an Instagram DM Code first."));

        if (account.getPasswordHash() == null || account.getPasswordHash().isBlank()) {
            throw new IllegalStateException(
                    "No password is set for @" + cleanUsername + " yet. Sign in with an Instagram DM Code once to set your password!");
        }

        if (!passwordEncoder.matches(rawPassword, account.getPasswordHash())) {
            throw new IllegalArgumentException("Invalid Instagram username or password.");
        }

        account.setLastLoginAt(Instant.now());
        String resolvedUsername = account.getInstagramUsername() != null && !account.getInstagramUsername().isBlank()
                ? account.getInstagramUsername()
                : cleanUsername;
        userAccountRepository.save(account);

        String token = jwtTokenProvider.generatePortalUserToken(account.getIgsid(), resolvedUsername);
        return new PortalAuthResult(
                token,
                resolvedUsername,
                account.getDisplayName(),
                account.getProfilePicUrl(),
                account.getIgsid()
        );
    }

    public boolean canSetPasswordWithoutCurrent(DmUserAccount account) {
        if (account.getPasswordHash() == null || account.getPasswordHash().isBlank()) {
            return true;
        }
        return account.getLastOtpVerifiedAt() != null
                && Instant.now().isBefore(account.getLastOtpVerifiedAt().plus(15, ChronoUnit.MINUTES));
    }

    /**
     * Sets a portal user's first password, resets it shortly after DM OTP verification,
     * or updates an existing password after verifying the current password.
     */
    @Transactional
    public void setOrChangePassword(String igsid, String currentPassword, String newPassword) {
        if (newPassword == null || newPassword.length() < 8 || newPassword.length() > 128) {
            throw new IllegalArgumentException("Password must be between 8 and 128 characters.");
        }
        DmUserAccount account = getOrCreateByIgsid(igsid);
        if (!canSetPasswordWithoutCurrent(account)) {
            if (currentPassword == null || currentPassword.isBlank()
                    || !passwordEncoder.matches(currentPassword, account.getPasswordHash())) {
                throw new IllegalArgumentException("Current password is incorrect.");
            }
        }
        account.setPasswordHash(passwordEncoder.encode(newPassword));
        account.setLastOtpVerifiedAt(null);
        userAccountRepository.save(account);
        log.info("Updated portal password for @{} (igsid={})", account.getInstagramUsername(), igsid);
    }

    public String resolveBotAccountId() {
        String configured = appProperties.getInstagram().getAccountId();
        if (configured != null && !configured.isBlank()) return configured;
        return instagramAccountRepository.findAll().stream()
                .filter(a -> Boolean.TRUE.equals(a.getActive()))
                .map(InstagramAccount::getInstagramAccountId)
                .findFirst()
                .orElse(null);
    }

    public String resolveBotAccessToken(String accountId) {
        String configured = appProperties.getInstagram().getAccessToken();
        if (configured != null && !configured.isBlank()) return configured;
        if (accountId != null) {
            return instagramAccountRepository.findByInstagramAccountId(accountId)
                    .map(acc -> {
                        if (acc.getAccessTokenEncrypted() == null) return null;
                        try {
                            return encryptionService.decrypt(acc.getAccessTokenEncrypted());
                        } catch (Exception e) {
                            return null;
                        }
                    })
                    .orElse(null);
        }
        return null;
    }

    public void persistOutgoingBotDm(String accountId, String recipientId, String text) {
        try {
            var event = new InstagramWebhookEvent();
            event.setExternalEventId("bot_reply_" + UUID.randomUUID());
            event.setSenderId(accountId);
            event.setRecipientId(recipientId);
            event.setEventType("text");
            event.setRawPayload(objectMapper.writeValueAsString(Map.of(
                    "entry", List.of(Map.of(
                            "messaging", List.of(Map.of(
                                    "message", Map.of("text", text)
                            ))
                    ))
            )));
            event.setReceivedAt(Instant.now());
            event.setProcessed(true);
            webhookEventRepository.save(event);
        } catch (Exception ex) {
            log.warn("Failed to persist outgoing bot DM: {}", ex.getMessage());
        }
    }

    public record OtpRequestResult(String username, String displayName, int expiresInMinutes) {}
    public record PortalAuthResult(String token, String username, String displayName, String profilePicUrl, String igsid) {}
}
