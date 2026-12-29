package com.example.instagramreelai.service;

import com.example.instagramreelai.config.AppProperties;
import com.example.instagramreelai.entity.AppUser;
import com.example.instagramreelai.repository.AppUserRepository;
import com.example.instagramreelai.security.JwtTokenProvider;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;

/**
 * Supervises the embedded Python Mobile-API cloud worker inside the container so
 * automated Reel commenting and ManyChat DM harvesting run 24/7 with zero local laptop needed.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CloudWorkerSupervisor {

    private static final String VENV_PYTHON = "/opt/worker-venv/bin/python";
    private static final String WORKER_SCRIPT = "/app/workers/cloud_comment_worker.py";
    private static final int MAX_LOG_LINES = 100;

    private final Environment environment;
    private final AppProperties appProperties;
    private final AppUserRepository userRepository;
    private final JwtTokenProvider jwtTokenProvider;

    private final ConcurrentLinkedDeque<String> recentLogs = new ConcurrentLinkedDeque<>();
    private volatile Process workerProcess;
    private volatile boolean enabled = false;

    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        boolean cloudEnabled = "true".equalsIgnoreCase(environment.getProperty("CLOUD_WORKER_ENABLED",
                System.getenv().getOrDefault("CLOUD_WORKER_ENABLED", "false")));
        if (!cloudEnabled) {
            String msg = "[CloudWorkerSupervisor] Cloud worker disabled (local laptop mode). Set CLOUD_WORKER_ENABLED=true only with a static residential proxy.";
            log.info(msg);
            recentLogs.addLast(msg);
            return;
        }
        boolean hasPython = Files.exists(Path.of(VENV_PYTHON));
        boolean hasScript = Files.exists(Path.of(WORKER_SCRIPT));
        if (!hasPython || !hasScript) {
            String msg = "[CloudWorkerSupervisor] Skipping auto-launch (hasPython=" + hasPython + ", hasScript=" + hasScript + ")";
            log.info(msg);
            recentLogs.addLast(msg);
            return;
        }
        enabled = true;
        startWorkerProcess();
    }

    @Scheduled(fixedDelay = 15000)
    public void watchdog() {
        if (!enabled) return;
        Process proc = workerProcess;
        if (proc == null || !proc.isAlive()) {
            log.warn("[CloudWorkerSupervisor] Cloud worker not running; (re)starting...");
            startWorkerProcess();
        }
    }

    private synchronized void startWorkerProcess() {
        if (workerProcess != null && workerProcess.isAlive()) {
            return;
        }
        try {
            String port = environment.getProperty("local.server.port");
            if (port == null || port.isBlank()) {
                port = environment.getProperty("server.port", "8085");
            }
            String backendUrl = "http://127.0.0.1:" + port;

            String adminSubject = userRepository.findFirstByRoleOrderByCreatedAtAsc("ADMIN")
                    .map(AppUser::getUsername)
                    .orElse("internal-worker");
            String workerJwt = jwtTokenProvider.generateToken(adminSubject, "ADMIN");

            ProcessBuilder pb = new ProcessBuilder(
                    VENV_PYTHON, "-u", WORKER_SCRIPT,
                    "--server", backendUrl,
                    "--token", workerJwt,
                    "--interval", "20"
            );
            pb.redirectErrorStream(true);
            pb.environment().put("WORKER_AUTH_TOKEN", workerJwt);
            pb.environment().put("PYTHONUNBUFFERED", "1");

            Process proc = pb.start();
            workerProcess = proc;
            log.info("[CloudWorkerSupervisor] Launched embedded cloud worker targeting {}", backendUrl);

            Thread logThread = new Thread(() -> {
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(proc.getInputStream()))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        log.info("[CloudWorker] {}", line);
                        recentLogs.addLast(line);
                        while (recentLogs.size() > MAX_LOG_LINES) {
                            recentLogs.pollFirst();
                        }
                    }
                } catch (Exception e) {
                    log.debug("[CloudWorkerSupervisor] Log reader ended: {}", e.getMessage());
                }
            }, "cloud-worker-logs");
            logThread.setDaemon(true);
            logThread.start();
        } catch (Exception e) {
            log.error("[CloudWorkerSupervisor] Failed to launch embedded cloud worker: {}", e.getMessage());
            recentLogs.addLast("ERROR launching worker: " + e.getMessage());
        }
    }

    public List<String> getRecentLogs() {
        return new ArrayList<>(recentLogs);
    }

    public boolean isWorkerAlive() {
        return workerProcess != null && workerProcess.isAlive();
    }

    @PreDestroy
    public void shutdown() {
        enabled = false;
        if (workerProcess != null && workerProcess.isAlive()) {
            workerProcess.destroyForcibly();
        }
    }
}
