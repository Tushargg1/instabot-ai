package com.example.instagramreelai.service;

import com.example.instagramreelai.config.AppProperties;
import com.example.instagramreelai.entity.*;
import com.example.instagramreelai.instagram.InstagramClient;
import com.example.instagramreelai.repository.AppUserRepository;
import com.example.instagramreelai.repository.ManualActionRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;

/**
 * Background worker service that detects when a Reel requires a comment (e.g. "Comment BLENDER",
 * "Comment CERTIFIED", "Comment to get the PDF") and automatically executes or dispatches
 * the comment on Instagram so that the creator's ManyChat bot will reply with the resource link.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AutomatedCommentWorkerService {

    private final ManualActionRepository actionRepository;
    private final AppUserRepository userRepository;
    private final InstagramClient instagramClient;
    private final AppProperties appProperties;
    private final EncryptionService encryptionService;
    private final UserSettingsService userSettingsService;

    // In-memory live tracking of local/external comment workers
    private volatile Instant lastWorkerHeartbeat = null;
    private volatile String liveWorkerStatus = "NOT_RESPONDING";
    private volatile String liveWorkerAccount = null;

    public String getWorkerSessionId() {
        String envSid = System.getenv("WORKER_IG_SESSIONID");
        if (envSid != null && !envSid.isBlank()) {
            return envSid.trim();
        }
        return userRepository.findFirstByRoleOrderByCreatedAtAsc("ADMIN")
                .flatMap(admin -> userSettingsService.getSetting(admin.getId(), UserSettingsService.WORKER_IG_SESSIONID))
                .orElse("");
    }

    public void saveWorkerSessionId(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) return;
        userRepository.findFirstByRoleOrderByCreatedAtAsc("ADMIN")
                .ifPresent(admin -> userSettingsService.saveSetting(
                        admin.getId(), UserSettingsService.WORKER_IG_SESSIONID, sessionId.trim()));
    }

    public String getWorkerDeviceSettings() {
        return userRepository.findFirstByRoleOrderByCreatedAtAsc("ADMIN")
                .flatMap(admin -> userSettingsService.getSetting(admin.getId(), UserSettingsService.WORKER_IG_DEVICE_SETTINGS))
                .orElse("");
    }

    public void saveWorkerDeviceSettings(String deviceSettingsJson) {
        if (deviceSettingsJson == null || deviceSettingsJson.isBlank()) return;
        userRepository.findFirstByRoleOrderByCreatedAtAsc("ADMIN")
                .ifPresent(admin -> userSettingsService.saveSetting(
                        admin.getId(), UserSettingsService.WORKER_IG_DEVICE_SETTINGS, deviceSettingsJson));
    }

    public void updateWorkerHeartbeat(String status, String account) {
        this.lastWorkerHeartbeat = Instant.now();
        this.liveWorkerStatus = (status != null && !status.isBlank()) ? status : "ACTIVE";
        if (account != null && !account.isBlank()) {
            this.liveWorkerAccount = account;
        }
    }

    public Map<String, Object> getWorkerLiveStatus() {
        boolean isOnline = lastWorkerHeartbeat != null &&
                Instant.now().isBefore(lastWorkerHeartbeat.plusSeconds(35));
        Map<String, Object> res = new HashMap<>();
        res.put("online", isOnline);
        res.put("status", isOnline ? liveWorkerStatus : "NOT_RESPONDING");
        res.put("account", liveWorkerAccount != null ? liveWorkerAccount : "Not specified");
        res.put("lastHeartbeat", lastWorkerHeartbeat != null ? lastWorkerHeartbeat.toString() : null);
        return res;
    }

    /**
     * Periodically inspects open COMMENT actions and automatically executes or claims them.
     */
    @Scheduled(fixedDelay = 15000)
    public void pollAndExecutePendingComments() {
        List<ManualAction> pendingCommentActions = actionRepository
                .findByStatusAndActionTypeOrderByCreatedAtAsc(ManualActionStatus.PENDING, "COMMENT");

        if (!pendingCommentActions.isEmpty()) {
            log.info("[AutoCommentWorker] Found {} pending COMMENT actions to execute", pendingCommentActions.size());
            for (ManualAction action : pendingCommentActions) {
                try {
                    processCommentAction(action.getId());
                } catch (Exception e) {
                    log.error("[AutoCommentWorker] Error processing action {}: {}", action.getId(), e.getMessage());
                }
            }
        }
    }

    /**
     * Triggers asynchronous comment execution for a specific action immediately.
     */
    public void triggerAsync(UUID actionId) {
        if (actionId == null) return;
        java.util.concurrent.CompletableFuture.runAsync(() -> {
            try {
                // Short delay to let outer transaction commit
                Thread.sleep(500);
                processCommentAction(actionId);
            } catch (Exception e) {
                log.warn("[AutoCommentWorker] Async trigger error for action {}: {}", actionId, e.getMessage());
            }
        });
    }

    @Transactional
    public void recaptureAction(UUID actionId) {
        ManualAction action = actionRepository.findById(actionId).orElse(null);
        if (action == null) return;
        action.setStatus(ManualActionStatus.PENDING);
        action.setResult(null);
        action.setFailureReason(null);
        action.setClaimedAt(null);
        action.setClaimedBy(null);
        action.setLeaseExpiresAt(null);
        action.setCompletedAt(null);
        actionRepository.saveAndFlush(action);
        processCommentAction(actionId);
    }

    @Transactional
    public void processCommentAction(UUID actionId) {
        ManualAction action = actionRepository.findById(actionId).orElse(null);
        if (action == null || action.getStatus() != ManualActionStatus.PENDING) {
            return;
        }

        ReelResource resource = action.getResource();
        Reel reel = resource.getReel();
        String keyword = action.getActionPayload();
        if (keyword == null || keyword.isBlank()) {
            keyword = "LINK";
        }

        Instant now = Instant.now();
        AppUser adminUser = userRepository.findFirstByRoleOrderByCreatedAtAsc("ADMIN").orElse(null);

        // Claim action for the automated worker
        action.setStatus(ManualActionStatus.CLAIMED);
        action.setClaimedBy(adminUser);
        action.setClaimedAt(now);
        action.setLeaseExpiresAt(now.plusSeconds(1800)); // 30-minute lease

        resource.setStatus("ACTION_IN_PROGRESS");

        String mediaId = reel.getExternalMediaId();
        String reelUrl = reel.getSourceUrl();
        String creator = reel.getCreatorUsername();

        // 1. Attempt commenting directly via Meta Graph API if media ID is present
        boolean apiCommented = false;
        if (mediaId != null && !mediaId.isBlank()) {
            try {
                InstagramAccount account = reel.getInstagramAccount();
                String token = account != null && account.getAccessTokenEncrypted() != null
                        ? encryptionService.decrypt(account.getAccessTokenEncrypted())
                        : appProperties.getInstagram().getAccessToken();

                Optional<String> commentId = instagramClient.postComment(mediaId, keyword, token);
                if (commentId.isPresent()) {
                    apiCommented = true;
                    action.setResult("💬 Auto-comment '" + keyword + "' posted via Instagram API (Comment ID: "
                            + commentId.get() + "). Awaiting creator ManyChat DM...");
                    log.info("[AutoCommentWorker] Successfully commented '{}' on Reel mediaId={} via Meta API",
                            keyword, mediaId);
                }
            } catch (Exception ex) {
                log.debug("[AutoCommentWorker] Meta API comment on mediaId={} failed (expected for external reels): {}",
                        mediaId, ex.getMessage());
            }
        }

        // 2. If Meta API rejected commenting on external 3rd-party media, queue for automated worker runner
        if (!apiCommented) {
            action.setResult("🤖 Worker auto-dispatched: Comment '" + keyword + "' on Reel: "
                    + (reelUrl != null ? reelUrl : ("mediaId " + mediaId))
                    + (creator != null ? (" by @" + creator) : "")
                    + ". Worker tracking active — waiting for creator ManyChat link DM.");
            log.info("[AutoCommentWorker] Action {} dispatched to worker pool: comment '{}' on {}",
                    action.getId(), keyword, reelUrl);
        }

        actionRepository.save(action);
    }

    /**
     * Return list of pending comment tasks for external browser / Playwright workers.
     */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> getPendingCommentTasks() {
        List<ManualAction> actions = actionRepository
                .findByStatusInOrderByCreatedAtDesc(List.of(ManualActionStatus.PENDING, ManualActionStatus.CLAIMED));

        List<Map<String, Object>> tasks = new ArrayList<>();
        for (ManualAction action : actions) {
            if (!"COMMENT".equalsIgnoreCase(action.getActionType())) continue;
            Reel reel = action.getResource().getReel();
            Map<String, Object> task = new HashMap<>();
            task.put("actionId", action.getId());
            task.put("resourceId", action.getResource().getId());
            task.put("reelId", reel.getId());
            task.put("reelUrl", reel.getSourceUrl());
            task.put("reelTitle", reel.getSummary() != null ? reel.getSummary().getTitle() : null);
            task.put("creatorUsername", reel.getCreatorUsername());
            task.put("commentKeyword", action.getActionPayload());
            task.put("status", action.getStatus().name());
            task.put("result", action.getResult());
            task.put("createdAt", action.getCreatedAt());
            tasks.add(task);
        }
        return tasks;
    }

    /**
     * Worker reports that it successfully posted the comment on the Reel.
     */
    @Transactional
    public void reportCommentPosted(UUID actionId, String workerName, String commentText) {
        ManualAction action = actionRepository.findById(actionId).orElse(null);
        if (action == null) return;

        String worker = workerName != null ? workerName : "worker-auto";
        String keyword = commentText != null ? commentText : action.getActionPayload();

        action.setStatus(ManualActionStatus.CLAIMED);
        action.setLeaseExpiresAt(Instant.now().plusSeconds(3600));
        action.setResult("💬 Comment '" + keyword + "' posted on Instagram by " + worker
                + ". Waiting for creator's ManyChat bot to send DM link...");
        actionRepository.save(action);

        log.info("[AutoCommentWorker] Worker '{}' confirmed comment '{}' on action {}", worker, keyword, actionId);
    }
}
