package com.example.instagramreelai.service;

import com.example.instagramreelai.config.AppProperties;
import com.example.instagramreelai.entity.*;
import com.example.instagramreelai.instagram.InstagramClient;
import com.example.instagramreelai.repository.ManualActionRepository;
import com.example.instagramreelai.repository.ReelRequestRepository;
import com.example.instagramreelai.repository.ReelResourceRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Automatically catches incoming DMs from creators (e.g., ManyChat / automated replies
 * after our worker comments on their Reel), extracts the resource link, marks the
 * ReelResource as AVAILABLE, completes the ManualAction, and fans out the link
 * directly to all followers who requested this Reel.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CreatorLinkHarvesterService {

    private static final Pattern URL_PATTERN = Pattern.compile(
            "(?i)\\b(?:https?://|www\\.)[^\\s<>\\[\\]{}\"']+"
    );

    private final ManualActionRepository actionRepository;
    private final ReelResourceRepository resourceRepository;
    private final ReelRequestRepository requestRepository;
    private final InstagramClient instagramClient;
    private final AppProperties appProperties;
    private final EncryptionService encryptionService;

    @Transactional
    public boolean tryHarvestLinkFromDm(String senderId, String dmText, String accountId) {
        if (dmText == null || dmText.isBlank()) return false;

        Matcher matcher = URL_PATTERN.matcher(dmText);
        if (!matcher.find()) return false;

        String extractedUrl = matcher.group(0);
        if (extractedUrl.regionMatches(true, 0, "www.", 0, 4)) {
            extractedUrl = "https://" + extractedUrl;
        }

        // Clean trailing punctuation
        while (extractedUrl.length() > 0 && ".,;:!?)]}".indexOf(extractedUrl.charAt(extractedUrl.length() - 1)) >= 0) {
            extractedUrl = extractedUrl.substring(0, extractedUrl.length() - 1);
        }

        // Find open manual action(s) awaiting comment/DM links
        List<ManualAction> openActions = actionRepository.findByStatusInOrderByCreatedAtDesc(
                List.of(ManualActionStatus.PENDING, ManualActionStatus.CLAIMED)
        );

        if (openActions.isEmpty()) {
            log.info("Incoming DM contained URL {} but no open manual actions awaiting links", extractedUrl);
            return false;
        }

        // Match the action: either by creator username or by most recent open action
        ManualAction targetAction = openActions.get(0);
        for (ManualAction action : openActions) {
            Reel reel = action.getResource().getReel();
            if (reel.getCreatorUsername() != null && dmText.toLowerCase().contains(reel.getCreatorUsername().toLowerCase())) {
                targetAction = action;
                break;
            }
        }

        ReelResource resource = targetAction.getResource();
        Reel reel = resource.getReel();
        Instant now = Instant.now();

        // 1. Update ReelResource
        resource.setResourceUrl(extractedUrl);
        resource.setStatus("AVAILABLE");
        resource.setLastVerifiedAt(now);
        resourceRepository.save(resource);

        // 2. Complete ManualAction
        targetAction.setStatus(ManualActionStatus.COMPLETED);
        targetAction.setResult(extractedUrl);
        targetAction.setCompletedAt(now);
        targetAction.setFailureReason(null);
        actionRepository.save(targetAction);

        log.info("Successfully harvested resource link {} for reel={} via incoming DM from sender={}",
                extractedUrl, reel.getId(), senderId);

        // 3. Fan out the harvested link to all users who requested this Reel
        fanOutLinkToRequesters(reel, extractedUrl, accountId);

        return true;
    }

    public void fanOutLinkToRequesters(Reel reel, String resourceUrl, String accountId) {
        try {
            List<ReelRequest> requests = requestRepository.findByReelId(reel.getId());
            if (requests.isEmpty()) return;

            InstagramAccount account = reel.getInstagramAccount();
            String accId = account != null ? account.getInstagramAccountId()
                    : (accountId != null ? accountId : appProperties.getInstagram().getAccountId());
            String token = account != null && account.getAccessTokenEncrypted() != null
                    ? encryptionService.decrypt(account.getAccessTokenEncrypted())
                    : appProperties.getInstagram().getAccessToken();

            String reelTitle = reel.getSummary() != null && reel.getSummary().getTitle() != null
                    ? reel.getSummary().getTitle() : "your Reel";

            String message = "🎁 Great news! We just retrieved the direct resource link from the creator for " + reelTitle + ":\n\n"
                    + "🔗 " + resourceUrl + "\n\n"
                    + "Let me know if you need any other breakdowns or guides!";

            for (ReelRequest req : requests) {
                if (req.getInstagramSenderId() != null && !req.getInstagramSenderId().isBlank()) {
                    boolean sent = instagramClient.sendReply(accId, req.getInstagramSenderId(), message, token);
                    if (sent) {
                        log.info("Delivered harvested link to requester={}", req.getInstagramSenderId());
                    }
                }
            }
        } catch (Exception e) {
            log.error("Failed to fan out harvested link to requesters of reel={}", reel.getId(), e);
        }
    }
}
