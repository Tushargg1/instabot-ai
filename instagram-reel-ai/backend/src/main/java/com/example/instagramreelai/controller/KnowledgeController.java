package com.example.instagramreelai.controller;

import com.example.instagramreelai.dto.CategoryCountDto;
import com.example.instagramreelai.dto.ExtractedKnowledgeItemDto;
import com.example.instagramreelai.entity.UserReminder;
import com.example.instagramreelai.service.KnowledgeLinkHealthService;
import com.example.instagramreelai.service.KnowledgeService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/knowledge")
@RequiredArgsConstructor
public class KnowledgeController {

    private final KnowledgeService knowledgeService;
    private final KnowledgeLinkHealthService linkHealthService;

    @GetMapping
    public ResponseEntity<Page<ExtractedKnowledgeItemDto>> search(
            @RequestParam(required = false) String query,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String subCategory,
            @RequestParam(required = false) String collection,
            @RequestParam(required = false) String linkStatus,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        PageRequest pageRequest = PageRequest.of(
                Math.max(0, page),
                Math.max(1, Math.min(100, size)),
                Sort.by(Sort.Direction.DESC, "createdAt")
        );
        return ResponseEntity.ok(knowledgeService.search(query, category, subCategory, collection, linkStatus, pageRequest));
    }

    @GetMapping("/categories")
    public ResponseEntity<List<CategoryCountDto>> getCategories() {
        return ResponseEntity.ok(knowledgeService.getCategoriesHierarchy());
    }

    @GetMapping("/stats")
    public ResponseEntity<Map<String, Object>> getStats() {
        return ResponseEntity.ok(knowledgeService.getStats());
    }

    @PostMapping("/backfill")
    public ResponseEntity<Map<String, Object>> backfill() {
        int count = knowledgeService.backfillFromSummaries();
        return ResponseEntity.ok(Map.of("message", "Backfill complete", "createdCount", count));
    }

    @PostMapping("/normalize")
    public ResponseEntity<Map<String, Object>> normalize() {
        return ResponseEntity.ok(knowledgeService.normalizeExistingItems());
    }

    @PostMapping("/check-links")
    public ResponseEntity<Map<String, Object>> checkLinks() {
        return ResponseEntity.ok(linkHealthService.checkAllLinks());
    }

    @PostMapping("/{id}/reminder")
    public ResponseEntity<?> createReminder(
            @PathVariable UUID id,
            @RequestBody ReminderRequest request) {
        try {
            UserReminder saved = knowledgeService.createReminderForItem(
                    id,
                    request.remindAt(),
                    request.deadlineAt(),
                    request.title()
            );
            return ResponseEntity.ok(Map.of(
                    "id", saved.getId(),
                    "title", saved.getTitle(),
                    "remindAt", saved.getRemindAt().toString(),
                    "recipientUsername", saved.getInstagramUsername() != null ? saved.getInstagramUsername() : saved.getIgsid(),
                    "status", saved.getStatus()
            ));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    public record ReminderRequest(String title, Instant remindAt, Instant deadlineAt) {}
}
