package com.example.instagramreelai.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "reel_thumbnails")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ReelThumbnail {

    @Id
    @Column(name = "reel_id", nullable = false, updatable = false)
    private UUID reelId;

    @Column(name = "content_type", nullable = false, length = 100)
    @Builder.Default
    private String contentType = "image/jpeg";

    @Column(name = "image_bytes", nullable = false, columnDefinition = "bytea")
    private byte[] imageBytes;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}
