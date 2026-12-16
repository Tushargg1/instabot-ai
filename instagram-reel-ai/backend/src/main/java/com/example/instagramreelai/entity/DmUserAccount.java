package com.example.instagramreelai.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "dm_user_accounts")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DmUserAccount {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false, unique = true, length = 120)
    private String igsid;

    @Column(name = "instagram_username", length = 120)
    private String instagramUsername;

    @Column(name = "display_name", length = 200)
    private String displayName;

    @Column(name = "profile_pic_url", columnDefinition = "TEXT")
    private String profilePicUrl;

    @Column(name = "password_hash", length = 200)
    private String passwordHash;

    @Column(name = "last_otp_verified_at")
    private Instant lastOtpVerifiedAt;

    @Column(name = "last_login_at")
    private Instant lastLoginAt;

    @Column(name = "pending_reminder_reel_id")
    private UUID pendingReminderReelId;

    @Column(name = "pending_reminder_prompt", columnDefinition = "TEXT")
    private String pendingReminderPrompt;

    @Column(name = "pending_reminder_deadline_at")
    private Instant pendingReminderDeadlineAt;

    @Column(name = "pending_reminder_at")
    private Instant pendingReminderAt;

    @Column(name = "pending_reminder_set_at")
    private Instant pendingReminderSetAt;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
