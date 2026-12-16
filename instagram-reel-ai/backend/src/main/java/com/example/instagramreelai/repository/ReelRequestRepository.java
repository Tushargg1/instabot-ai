package com.example.instagramreelai.repository;

import com.example.instagramreelai.entity.ReelRequest;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ReelRequestRepository extends JpaRepository<ReelRequest, UUID> {
    boolean existsByWebhookEventId(UUID webhookEventId);
    boolean existsByInstagramSenderIdAndReelId(String instagramSenderId, UUID reelId);
    boolean existsBySourceAndExternalRequestId(String source, String externalRequestId);
    List<ReelRequest> findByReelId(UUID reelId);
    @Query("SELECT rr FROM ReelRequest rr JOIN FETCH rr.reel r LEFT JOIN FETCH r.summary WHERE rr.instagramSenderId = :senderId ORDER BY rr.createdAt DESC")
    List<ReelRequest> findByInstagramSenderIdWithReelAndSummary(@Param("senderId") String senderId);
    @Modifying
    @Query("DELETE FROM ReelRequest rr WHERE rr.instagramSenderId = :senderId AND rr.reel.id = :reelId")
    int deleteByInstagramSenderIdAndReelId(@Param("senderId") String senderId, @Param("reelId") UUID reelId);
    @Modifying
    @Query("DELETE FROM ReelRequest rr WHERE rr.instagramSenderId = :senderId AND rr.createdAt < :cutoff")
    int deleteOldRequestsForUser(@Param("senderId") String senderId, @Param("cutoff") Instant cutoff);
    @Modifying
    @Query("DELETE FROM ReelRequest rr WHERE rr.instagramSenderId = :senderId AND rr.reel.processingStatus <> 'COMPLETED' AND rr.createdAt < :cutoff")
    int deleteStuckRequestsForUser(@Param("senderId") String senderId, @Param("cutoff") Instant cutoff);
    @Query("SELECT DISTINCT r.instagramSenderId FROM ReelRequest r WHERE r.instagramSenderId IS NOT NULL")
    List<String> findDistinctSenderIds();
    Optional<ReelRequest> findTopByInstagramSenderIdOrderByCreatedAtDesc(String instagramSenderId);
    List<ReelRequest> findByReelIdAndReplyStatusAndInstagramSenderIdIsNotNullOrderByCreatedAtAsc(
            UUID reelId, String replyStatus);
    List<ReelRequest> findByReelIdAndReplyStatusOrderByCreatedAtAsc(UUID reelId, String replyStatus);
    long countByReelId(UUID reelId);
    long countByReelUserId(UUID userId);

    @Query("SELECT r.instagramSenderId, COUNT(r), MAX(r.createdAt) FROM ReelRequest r WHERE r.instagramSenderId IS NOT NULL GROUP BY r.instagramSenderId ORDER BY COUNT(r) DESC")
    List<Object[]> findSuperfansRaw();

    @Query("SELECT COUNT(DISTINCT r.instagramSenderId) FROM ReelRequest r")
    long countDistinctRequesters();

    long countByWasFollowingInitiallyFalse();

    long countByWasFollowingInitiallyFalseAndConvertedToFollowerTrue();
}
