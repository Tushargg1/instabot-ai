package com.example.instagramreelai.controller;

import com.example.instagramreelai.entity.*;
import com.example.instagramreelai.repository.*;
import com.example.instagramreelai.service.PortalAuthService;
import com.example.instagramreelai.service.ReelTranslationService;
import com.example.instagramreelai.service.ReminderService;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * Authenticated Instagram User Portal endpoints.
 * Strictly isolated by the authenticated user's verified IGSID from the JWT token.
 */
@RestController
@RequestMapping("/api/portal")
@RequiredArgsConstructor
public class UserPortalController {

    private final PortalAuthService portalAuthService;
    private final ReminderService reminderService;
    private final ReelTranslationService reelTranslationService;
    private final DmUserAccountRepository userAccountRepository;
    private final ReelRequestRepository reelRequestRepository;
    private final ReelResourceRepository reelResourceRepository;
    private final ExtractedKnowledgeItemRepository knowledgeItemRepository;
    private final UserReminderRepository userReminderRepository;
    private final ObjectMapper objectMapper;

    private String requireIgsid(Authentication auth) {
        if (auth == null || !(auth.getDetails() instanceof String igsid) || igsid.isBlank()) {
            throw new IllegalStateException("Missing or invalid Instagram user session.");
        }
        boolean isIgUser = auth.getAuthorities().stream()
                .anyMatch(a -> "ROLE_IG_USER".equals(a.getAuthority()));
        if (!isIgUser) {
            throw new IllegalStateException("Unauthorized role for user portal.");
        }
        return igsid;
    }

    @GetMapping("/me")
    public ResponseEntity<?> me(Authentication auth) {
        String igsid = requireIgsid(auth);
        DmUserAccount account = portalAuthService.getOrCreateByIgsid(igsid);
        List<ReelRequest> requests = reelRequestRepository.findByInstagramSenderIdWithReelAndSummary(igsid);
        long uniqueReels = requests.stream().map(r -> r.getReel().getId()).distinct().count();
        long pendingReminders = userReminderRepository.countByIgsidAndStatus(igsid, "PENDING");
        long sentReminders = userReminderRepository.countByIgsidAndStatus(igsid, "SENT");

        Map<String, Object> profile = new LinkedHashMap<>();
        profile.put("igsid", igsid);
        profile.put("username", account.getInstagramUsername() != null ? account.getInstagramUsername() : auth.getName());
        profile.put("displayName", account.getDisplayName() != null ? account.getDisplayName() : auth.getName());
        profile.put("profilePicUrl", account.getProfilePicUrl() != null ? account.getProfilePicUrl() : "");
        profile.put("totalReels", uniqueReels);
        profile.put("pendingReminders", pendingReminders);
        profile.put("sentReminders", sentReminders);
        profile.put("hasPassword", account.getPasswordHash() != null && !account.getPasswordHash().isBlank());
        profile.put("canSetPasswordWithoutCurrent", portalAuthService.canSetPasswordWithoutCurrent(account));
        return ResponseEntity.ok(profile);
    }

    @PostMapping("/password")
    public ResponseEntity<?> updatePassword(
            @RequestBody Map<String, String> body,
            Authentication auth) {
        try {
            String igsid = requireIgsid(auth);
            String currentPassword = body != null ? body.get("currentPassword") : null;
            String newPassword = body != null ? body.get("newPassword") : null;
            portalAuthService.setOrChangePassword(igsid, currentPassword, newPassword);
            return ResponseEntity.ok(Map.of("status", "PASSWORD_UPDATED", "hasPassword", true));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @GetMapping("/reels")
    public ResponseEntity<List<Map<String, Object>>> myReels(Authentication auth) {
        String igsid = requireIgsid(auth);
        List<ReelRequest> requests = reelRequestRepository.findByInstagramSenderIdWithReelAndSummary(igsid);

        // Deduplicate by reel ID while preserving newest request order
        Map<UUID, ReelRequest> uniqueByReel = new LinkedHashMap<>();
        for (ReelRequest req : requests) {
            uniqueByReel.putIfAbsent(req.getReel().getId(), req);
        }

        List<Map<String, Object>> result = new ArrayList<>();
        for (ReelRequest req : uniqueByReel.values()) {
            Reel reel = req.getReel();
            ReelSummary summary = reel.getSummary();
            Optional<ReelResource> resourceOpt = reelResourceRepository.findByReelId(reel.getId());
            List<ExtractedKnowledgeItem> knowledgeItems = knowledgeItemRepository.findByReelId(reel.getId());

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("reelId", reel.getId());
            item.put("sourceUrl", reel.getSourceUrl());
            item.put("thumbnailUrl", "/api/public/thumbnails/" + reel.getId() + "?v=2");
            item.put("platform", reel.getPlatform());
            item.put("creatorUsername", reel.getCreatorUsername());
            item.put("processingStatus", reel.getProcessingStatus());
            item.put("requestedAt", req.getCreatedAt());
            item.put("replyStatus", req.getReplyStatus());

            if (summary != null) {
                item.put("title", summary.getTitle());
                item.put("summary", summary.getSummary());
                item.put("language", summary.getLanguage());
                item.put("keyPoints", parseStringList(summary.getKeyPoints()));
                item.put("actionItems", parseStringList(summary.getActionItems()));
                item.put("tools", parseStringList(summary.getToolsOrProducts()));
                item.put("topics", parseStringList(summary.getTopics()));
                if (summary.getTitleEn() != null && !summary.getTitleEn().isBlank()) {
                    item.put("titleEn", summary.getTitleEn());
                    item.put("summaryEn", summary.getSummaryEn());
                    item.put("keyPointsEn", parseStringList(summary.getKeyPointsEn()));
                    item.put("actionItemsEn", parseStringList(summary.getActionItemsEn()));
                    item.put("toolsEn", parseStringList(summary.getToolsEn()));
                }
            } else {
                boolean isOldOrFailed = "FAILED".equalsIgnoreCase(reel.getProcessingStatus())
                        || "MEDIA_UNAVAILABLE".equalsIgnoreCase(reel.getProcessingStatus())
                        || req.getCreatedAt().isBefore(Instant.now().minus(15, ChronoUnit.MINUTES));
                item.put("title", isOldOrFailed ? "Unavailable / Incomplete Reel" : "Processing Reel...");
                item.put("summary", null);
                item.put("keyPoints", List.of());
                item.put("actionItems", List.of());
                item.put("tools", List.of());
                item.put("topics", List.of());
            }

            if (resourceOpt.isPresent()) {
                ReelResource res = resourceOpt.get();
                item.put("resourceUrl", res.getResourceUrl());
                item.put("resourceStatus", res.getStatus());
                item.put("requiredAction", res.getRequiredAction());
                item.put("actionPayload", res.getActionPayload());
            }

            item.put("knowledgeItems", knowledgeItems.stream().map(k -> Map.of(
                    "id", k.getId(),
                    "category", k.getCategory() != null ? k.getCategory() : "",
                    "title", k.getTitle() != null ? k.getTitle() : "",
                    "summary", k.getSummary() != null ? k.getSummary() : "",
                    "keyData", k.getKeyData() != null ? k.getKeyData() : ""
            )).toList());

            result.add(item);
        }

        return ResponseEntity.ok(result);
    }

    @DeleteMapping("/reels/{reelId}")
    @Transactional
    public ResponseEntity<?> deleteMyReel(@PathVariable UUID reelId, Authentication auth) {
        String igsid = requireIgsid(auth);
        int deleted = reelRequestRepository.deleteByInstagramSenderIdAndReelId(igsid, reelId);
        if (deleted == 0) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(Map.of("deleted", deleted));
    }

    @PostMapping("/reels/{reelId}/translate-english")
    public ResponseEntity<?> translateMyReelToEnglish(@PathVariable UUID reelId, Authentication auth) {
        String igsid = requireIgsid(auth);
        if (!reelRequestRepository.existsByInstagramSenderIdAndReelId(igsid, reelId)) {
            return ResponseEntity.notFound().build();
        }
        try {
            var translated = reelTranslationService.translateToEnglish(reelId);
            return ResponseEntity.ok(translated);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(422).body(Map.of("error", e.getMessage()));
        }
    }

    @DeleteMapping("/reels/cleanup")
    @Transactional
    public ResponseEntity<?> cleanupMyOldReels(
            @RequestParam(defaultValue = "stuck") String mode,
            Authentication auth) {
        String igsid = requireIgsid(auth);
        int deleted;
        if ("older_than_7d".equalsIgnoreCase(mode)) {
            deleted = reelRequestRepository.deleteOldRequestsForUser(igsid, Instant.now().minus(7, ChronoUnit.DAYS));
        } else {
            deleted = reelRequestRepository.deleteStuckRequestsForUser(igsid, Instant.now().minus(10, ChronoUnit.MINUTES));
        }
        return ResponseEntity.ok(Map.of("deleted", deleted, "mode", mode));
    }

    @GetMapping("/reminders")
    public ResponseEntity<List<ReminderService.ReminderDto>> myReminders(Authentication auth) {
        String igsid = requireIgsid(auth);
        return ResponseEntity.ok(reminderService.listForUser(igsid));
    }

    @PostMapping("/reminders")
    public ResponseEntity<?> createReminder(
            @RequestBody ReminderService.CreateReminderRequest body,
            Authentication auth) {
        try {
            String igsid = requireIgsid(auth);
            return ResponseEntity.ok(reminderService.createForUser(igsid, auth.getName(), body));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @PatchMapping("/reminders/{id}")
    public ResponseEntity<?> updateReminder(
            @PathVariable UUID id,
            @RequestBody ReminderService.UpdateReminderRequest body,
            Authentication auth) {
        try {
            String igsid = requireIgsid(auth);
            return ResponseEntity.ok(reminderService.updateForUser(igsid, id, body));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @DeleteMapping("/reminders/{id}")
    public ResponseEntity<?> deleteReminder(@PathVariable UUID id, Authentication auth) {
        try {
            String igsid = requireIgsid(auth);
            reminderService.deleteForUser(igsid, id);
            return ResponseEntity.noContent().build();
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    private List<String> parseStringList(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return objectMapper.readValue(json, new TypeReference<List<String>>() {});
        } catch (Exception e) {
            return List.of();
        }
    }
}
