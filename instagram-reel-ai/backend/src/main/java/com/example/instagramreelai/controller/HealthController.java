package com.example.instagramreelai.controller;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/health")
public class HealthController {

    private final JdbcTemplate jdbcTemplate;

    public HealthController(@Autowired(required = false) JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @RequestMapping(method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<Map<String, Object>> health() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("service", "instagram-reel-ai");
        body.put("timestamp", Instant.now().toString());

        if (jdbcTemplate == null) {
            body.put("status", "UP");
            body.put("database", "SKIPPED");
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(body);
        }

        long startedNs = System.nanoTime();
        try {
            Integer ok = jdbcTemplate.queryForObject("SELECT 1", Integer.class);
            long latencyMs = Math.max(0L, (System.nanoTime() - startedNs) / 1_000_000L);
            boolean dbUp = ok != null && ok == 1;
            body.put("status", dbUp ? "UP" : "DEGRADED");
            body.put("database", dbUp ? "UP" : "DOWN");
            body.put("dbLatencyMs", latencyMs);
            return ResponseEntity.status(dbUp ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE)
                    .cacheControl(CacheControl.noStore())
                    .body(body);
        } catch (Exception ex) {
            long latencyMs = Math.max(0L, (System.nanoTime() - startedNs) / 1_000_000L);
            body.put("status", "DEGRADED");
            body.put("database", "DOWN");
            body.put("dbLatencyMs", latencyMs);
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .cacheControl(CacheControl.noStore())
                    .body(body);
        }
    }
}
