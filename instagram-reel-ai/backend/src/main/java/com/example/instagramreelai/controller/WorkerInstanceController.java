package com.example.instagramreelai.controller;

import com.example.instagramreelai.dto.WorkerInstanceResponse;
import com.example.instagramreelai.service.AutomatedCommentWorkerService;
import com.example.instagramreelai.service.CloudWorkerSupervisor;
import com.example.instagramreelai.service.WorkerRegistryService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/workers")
@RequiredArgsConstructor
public class WorkerInstanceController {
    private final WorkerRegistryService workerRegistryService;
    private final AutomatedCommentWorkerService automatedCommentWorkerService;
    private final CloudWorkerSupervisor cloudWorkerSupervisor;

    @GetMapping("/active")
    public ResponseEntity<List<WorkerInstanceResponse>> active() {
        return ResponseEntity.ok(workerRegistryService.listActive());
    }

    @GetMapping("/stale")
    public ResponseEntity<List<WorkerInstanceResponse>> stale() {
        return ResponseEntity.ok(workerRegistryService.listStale());
    }

    /**
     * Retrieves pending comment tasks for automated background workers.
     */
    @GetMapping("/tasks/pending-comments")
    public ResponseEntity<List<Map<String, Object>>> getPendingComments() {
        return ResponseEntity.ok(automatedCommentWorkerService.getPendingCommentTasks());
    }

    /**
     * Endpoint for a worker to report that it commented on an Instagram Reel.
     */
    @PostMapping("/tasks/{actionId}/report-comment")
    public ResponseEntity<?> reportComment(
            @PathVariable UUID actionId,
            @RequestBody(required = false) Map<String, String> body) {
        String workerName = body != null ? body.get("workerName") : "worker-auto";
        String commentText = body != null ? body.get("commentText") : null;
        automatedCommentWorkerService.reportCommentPosted(actionId, workerName, commentText);
        return ResponseEntity.ok(Map.of("status", "COMMENT_REPORTED", "actionId", actionId));
    }

    /**
     * Heartbeat sent by local / cloud background comment worker.
     */
    @PostMapping("/heartbeat")
    public ResponseEntity<?> receiveHeartbeat(@RequestBody(required = false) Map<String, String> body) {
        String status = body != null ? body.get("status") : "ACTIVE";
        String account = body != null ? body.get("account") : null;
        automatedCommentWorkerService.updateWorkerHeartbeat(status, account);
        return ResponseEntity.ok(Map.of("status", "HEARTBEAT_ACK"));
    }

    /**
     * Live worker responsiveness status for UI badges.
     */
    @GetMapping("/status")
    public ResponseEntity<Map<String, Object>> getWorkerStatus() {
        return ResponseEntity.ok(automatedCommentWorkerService.getWorkerLiveStatus());
    }

    /**
     * Retrieves the saved Instagram sessionid for the cloud comment worker.
     */
    @GetMapping("/session")
    public ResponseEntity<Map<String, String>> getWorkerSession() {
        String sid = automatedCommentWorkerService.getWorkerSessionId();
        return ResponseEntity.ok(Map.of("sessionId", sid != null ? sid : ""));
    }

    /**
     * Saves/updates the Instagram sessionid for the cloud comment worker (encrypted in DB).
     */
    @PostMapping("/session")
    public ResponseEntity<Map<String, String>> saveWorkerSession(@RequestBody Map<String, String> body) {
        String sid = body != null ? body.get("sessionId") : null;
        if (sid == null || sid.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "sessionId is required"));
        }
        automatedCommentWorkerService.saveWorkerSessionId(sid);
        return ResponseEntity.ok(Map.of("status", "SESSION_SAVED"));
    }

    /**
     * Retrieves persisted instagrapi device settings (fingerprint + cookies) from encrypted DB storage.
     */
    @GetMapping("/device")
    public ResponseEntity<Map<String, String>> getWorkerDevice() {
        String deviceJson = automatedCommentWorkerService.getWorkerDeviceSettings();
        return ResponseEntity.ok(Map.of("deviceSettings", deviceJson != null ? deviceJson : ""));
    }

    /**
     * Persists instagrapi device settings (fingerprint + cookies) in encrypted DB storage
     * so Render restarts reuse the exact same virtual phone and avoid forced Instagram logouts.
     */
    @PostMapping("/device")
    public ResponseEntity<Map<String, String>> saveWorkerDevice(@RequestBody Map<String, String> body) {
        String deviceJson = body != null ? body.get("deviceSettings") : null;
        if (deviceJson == null || deviceJson.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "deviceSettings is required"));
        }
        automatedCommentWorkerService.saveWorkerDeviceSettings(deviceJson);
        return ResponseEntity.ok(Map.of("status", "DEVICE_SAVED"));
    }

    /**
     * Returns recent stdout/stderr logs and alive state for the embedded cloud worker.
     */
    @GetMapping("/logs")
    public ResponseEntity<Map<String, Object>> getWorkerLogs() {
        return ResponseEntity.ok(Map.of(
                "processAlive", cloudWorkerSupervisor.isWorkerAlive(),
                "logs", cloudWorkerSupervisor.getRecentLogs()
        ));
    }
}