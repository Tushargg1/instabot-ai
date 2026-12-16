package com.example.instagramreelai.controller;

import com.example.instagramreelai.service.ReelThumbnailService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

@RestController
@RequestMapping("/api/public/thumbnails")
@RequiredArgsConstructor
public class PublicThumbnailController {

    private final ReelThumbnailService thumbnailService;

    @GetMapping("/{reelId}")
    public ResponseEntity<byte[]> getThumbnail(@PathVariable UUID reelId) {
        return thumbnailService.getThumbnail(reelId)
                .map(thumb -> ResponseEntity.ok()
                        .cacheControl(CacheControl.maxAge(24, TimeUnit.HOURS).cachePublic())
                        .contentType(MediaType.parseMediaType(thumb.contentType()))
                        .body(thumb.bytes()))
                .orElseGet(() -> ResponseEntity.status(404)
                        .cacheControl(CacheControl.noStore())
                        .build());
    }
}
