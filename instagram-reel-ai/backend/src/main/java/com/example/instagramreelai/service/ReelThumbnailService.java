package com.example.instagramreelai.service;

import com.example.instagramreelai.entity.Reel;
import com.example.instagramreelai.entity.ReelThumbnail;
import com.example.instagramreelai.repository.ReelRepository;
import com.example.instagramreelai.repository.ReelThumbnailRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fetches, extracts, and permanently caches thumbnail images for Reels in PostgreSQL
 * (and memory), using FFmpeg frames, authenticated Instagram session/instagrapi, and yt-dlp
 * so previews work reliably even from cloud datacenter IPs.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReelThumbnailService {

    private static final Pattern IG_SHORTCODE = Pattern.compile("/(?:reel|reels|p)/([A-Za-z0-9_-]+)");
    private static final Pattern YT_ID = Pattern.compile("(?:youtube\\.com/shorts/|youtu\\.be/|v=)([A-Za-z0-9_-]{6,})");
    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    private static final long NEGATIVE_CACHE_SECONDS = 300;
    private static final int MAX_THUMB_BYTES = 5_000_000;

    private final ReelRepository reelRepository;
    private final ReelThumbnailRepository thumbnailRepository;
    private final AutomatedCommentWorkerService workerService;
    private final ObjectMapper objectMapper;

    private final Map<UUID, CachedThumb> memoryCache = new ConcurrentHashMap<>();
    private final Map<UUID, Instant> failedUntilCache = new ConcurrentHashMap<>();
    private final Semaphore externalFetchSemaphore = new Semaphore(2);

    private final HttpClient redirectClient = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(8))
            .build();

    private final HttpClient noRedirectClient = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(8))
            .build();

    public void saveThumbnail(UUID reelId, byte[] bytes, String contentType) {
        if (reelId == null || bytes == null || bytes.length < 500 || bytes.length > MAX_THUMB_BYTES) {
            return;
        }
        String ct = (contentType != null && contentType.startsWith("image/")) ? contentType : "image/jpeg";
        CachedThumb cached = new CachedThumb(bytes, ct);
        if (memoryCache.size() > 250) {
            memoryCache.clear();
        }
        memoryCache.put(reelId, cached);
        failedUntilCache.remove(reelId);
        try {
            thumbnailRepository.save(ReelThumbnail.builder()
                    .reelId(reelId)
                    .contentType(ct)
                    .imageBytes(bytes)
                    .build());
        } catch (Exception e) {
            log.debug("Failed persisting thumbnail for reel={}: {}", reelId, e.getMessage());
        }
    }

    public void prefetchThumbnailAsync(Reel reel) {
        if (reel == null || reel.getId() == null) return;
        UUID reelId = reel.getId();
        if (memoryCache.containsKey(reelId) || thumbnailRepository.existsById(reelId)) {
            return;
        }
        CompletableFuture.runAsync(() -> {
            try {
                getThumbnail(reelId);
            } catch (Exception ignored) {}
        });
    }

    public Optional<CachedThumb> getThumbnail(UUID reelId) {
        CachedThumb mem = memoryCache.get(reelId);
        if (mem != null && mem.bytes().length > 0) {
            return Optional.of(mem);
        }

        // Check PostgreSQL persistent cache
        try {
            Optional<ReelThumbnail> dbOpt = thumbnailRepository.findById(reelId);
            if (dbOpt.isPresent() && dbOpt.get().getImageBytes() != null && dbOpt.get().getImageBytes().length > 500) {
                CachedThumb cached = new CachedThumb(dbOpt.get().getImageBytes(), dbOpt.get().getContentType());
                if (memoryCache.size() > 250) memoryCache.clear();
                memoryCache.put(reelId, cached);
                return Optional.of(cached);
            }
        } catch (Exception e) {
            log.debug("DB thumbnail lookup failed for reel={}: {}", reelId, e.getMessage());
        }

        Instant failedUntil = failedUntilCache.get(reelId);
        if (failedUntil != null && Instant.now().isBefore(failedUntil)) {
            return Optional.empty();
        }

        Optional<Reel> reelOpt = reelRepository.findById(reelId);
        if (reelOpt.isEmpty()) return Optional.empty();
        Reel reel = reelOpt.get();

        Optional<CachedThumb> fetched = fetchExternalThumbnail(reel);
        if (fetched.isPresent()) {
            saveThumbnail(reelId, fetched.get().bytes(), fetched.get().contentType());
            return fetched;
        }

        failedUntilCache.put(reelId, Instant.now().plusSeconds(NEGATIVE_CACHE_SECONDS));
        return Optional.empty();
    }

    private Optional<CachedThumb> fetchExternalThumbnail(Reel reel) {
        String candidateUrl = resolveThumbnailFetchUrl(reel);
        String workerSessionId = safeWorkerSessionId();

        // Strategy 1: Instagram /media/?size=l with authenticated sessionid (never forwards cookie off-host)
        if (candidateUrl != null && candidateUrl.contains("instagram.com/p/") && !workerSessionId.isBlank()) {
            Optional<CachedThumb> igCookieThumb = fetchInstagramMediaEndpointWithSession(candidateUrl, workerSessionId);
            if (igCookieThumb.isPresent()) {
                return igCookieThumb;
            }
        }

        // Strategy 2: Anonymous direct URL (YouTube Shorts, TikTok, unblocked IG edges)
        if (candidateUrl != null) {
            Optional<CachedThumb> direct = downloadImageUrl(candidateUrl);
            if (direct.isPresent()) {
                return direct;
            }
        }

        // Gate heavy subprocess extractors (yt-dlp / instagrapi)
        boolean acquired = false;
        try {
            acquired = externalFetchSemaphore.tryAcquire(5, TimeUnit.SECONDS);
            if (!acquired) return Optional.empty();

            // Strategy 3: Authenticated instagrapi Mobile API (works reliably from Render cloud IPs)
            if (!workerSessionId.isBlank() && isInstagramReel(reel)) {
                Optional<String> igThumbUrl = resolveViaInstagrapi(reel, workerSessionId);
                if (igThumbUrl.isPresent()) {
                    Optional<CachedThumb> downloaded = downloadImageUrl(igThumbUrl.get());
                    if (downloaded.isPresent()) {
                        return downloaded;
                    }
                }
            }

            // Strategy 4: yt-dlp --get-thumbnail fallback (YouTube Shorts, TikTok, public Reels)
            if (reel.getSourceUrl() != null && !reel.getSourceUrl().isBlank()) {
                Optional<String> ytdlpThumb = resolveViaYtDlp(reel.getSourceUrl());
                if (ytdlpThumb.isPresent()) {
                    Optional<CachedThumb> downloaded = downloadImageUrl(ytdlpThumb.get());
                    if (downloaded.isPresent()) {
                        return downloaded;
                    }
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            if (acquired) {
                externalFetchSemaphore.release();
            }
        }

        return Optional.empty();
    }

    private Optional<CachedThumb> fetchInstagramMediaEndpointWithSession(String mediaUrl, String sessionId) {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(mediaUrl))
                    .header("User-Agent", USER_AGENT)
                    .header("Cookie", "sessionid=" + sessionId)
                    .timeout(Duration.ofSeconds(10))
                    .GET()
                    .build();
            HttpResponse<byte[]> resp = noRedirectClient.send(req, HttpResponse.BodyHandlers.ofByteArray());
            if (resp.statusCode() >= 300 && resp.statusCode() < 400) {
                String loc = resp.headers().firstValue("Location").orElse("");
                if (loc.startsWith("https://") && !loc.contains("/accounts/login")) {
                    return downloadImageUrl(loc);
                }
            } else if (resp.statusCode() == 200) {
                String ct = resp.headers().firstValue("Content-Type").orElse("");
                if (ct.startsWith("image/") && resp.body().length > 500 && resp.body().length <= MAX_THUMB_BYTES) {
                    return Optional.of(new CachedThumb(resp.body(), ct));
                }
            }
        } catch (Exception e) {
            log.debug("Authenticated IG /media fetch failed for {}: {}", mediaUrl, e.getMessage());
        }
        return Optional.empty();
    }

    private Optional<CachedThumb> downloadImageUrl(String url) {
        if (url == null || !url.startsWith("http")) return Optional.empty();
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("User-Agent", USER_AGENT)
                    .timeout(Duration.ofSeconds(10))
                    .GET()
                    .build();
            HttpResponse<byte[]> resp = redirectClient.send(req, HttpResponse.BodyHandlers.ofByteArray());
            String ct = resp.headers().firstValue("Content-Type").orElse("image/jpeg").split(";")[0].trim();
            if (resp.statusCode() == 200 && ct.startsWith("image/")
                    && resp.body().length > 500 && resp.body().length <= MAX_THUMB_BYTES) {
                return Optional.of(new CachedThumb(resp.body(), ct));
            }
        } catch (Exception e) {
            log.debug("Thumbnail image download failed for {}: {}", url, e.getMessage());
        }
        return Optional.empty();
    }

    public Optional<InstagramMediaMetadata> resolveInstagramMediaViaSession(Reel reel) {
        if (reel == null || !isInstagramReel(reel)) {
            return Optional.empty();
        }
        String workerSessionId = safeWorkerSessionId();
        if (workerSessionId.isBlank()) {
            return Optional.empty();
        }
        boolean acquired = false;
        try {
            acquired = externalFetchSemaphore.tryAcquire(8, TimeUnit.SECONDS);
            if (!acquired) return Optional.empty();
            return invokeMediaScript(reel, workerSessionId);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } finally {
            if (acquired) {
                externalFetchSemaphore.release();
            }
        }
    }

    public String getWorkerSessionId() {
        return safeWorkerSessionId();
    }

    private Optional<String> resolveViaInstagrapi(Reel reel, String sessionId) {
        return invokeMediaScript(reel, sessionId)
                .map(InstagramMediaMetadata::thumbnailUrl)
                .filter(u -> u != null && u.startsWith("https://"));
    }

    private Optional<InstagramMediaMetadata> invokeMediaScript(Reel reel, String sessionId) {
        Path scriptPath = Path.of("/app/workers/fetch_thumbnail.py");
        if (!Files.exists(scriptPath)) {
            scriptPath = Path.of("workers/fetch_thumbnail.py");
            if (!Files.exists(scriptPath)) {
                return Optional.empty();
            }
        }
        String pythonBin = Files.exists(Path.of("/opt/worker-venv/bin/python"))
                ? "/opt/worker-venv/bin/python"
                : "python3";

        String targetUrl = reel.getSourceUrl() != null ? reel.getSourceUrl() : "";
        if (targetUrl.isBlank()) {
            String sc = extractShortcodeFromCanonicalOrMediaId(reel);
            if (sc != null) {
                targetUrl = "https://www.instagram.com/reel/" + sc + "/";
            }
        }
        String mediaId = reel.getExternalMediaId() != null ? reel.getExternalMediaId() : "";
        if (targetUrl.isBlank() && mediaId.isBlank()) {
            return Optional.empty();
        }

        try {
            ProcessBuilder pb = new ProcessBuilder(pythonBin, scriptPath.toString(), targetUrl, mediaId);
            pb.environment().put("IG_THUMB_SESSIONID", sessionId);
            pb.redirectErrorStream(true);
            Process p = pb.start();
            boolean ok = p.waitFor(20, TimeUnit.SECONDS);
            if (!ok) {
                p.destroyForcibly();
                return Optional.empty();
            }
            if (p.exitValue() == 0) {
                String out = new String(p.getInputStream().readAllBytes()).trim();
                int idx = out.lastIndexOf('{');
                if (idx >= 0) {
                    JsonNode node = objectMapper.readTree(out.substring(idx));
                    String thumbUrl = node.path("thumbnailUrl").asText("");
                    String videoUrl = node.path("videoUrl").asText("");
                    String caption = node.path("caption").asText("");
                    String creator = node.path("creatorUsername").asText("");
                    return Optional.of(new InstagramMediaMetadata(
                            thumbUrl.startsWith("http") ? thumbUrl : null,
                            videoUrl.startsWith("http") ? videoUrl : null,
                            !caption.isBlank() ? caption : null,
                            !creator.isBlank() ? creator : null
                    ));
                }
            }
        } catch (Exception e) {
            log.debug("instagrapi media lookup failed for reel={}: {}", reel.getId(), e.getMessage());
        }
        return Optional.empty();
    }

    private Optional<String> resolveViaYtDlp(String sourceUrl) {
        try {
            ProcessBuilder pb = new ProcessBuilder(
                    "yt-dlp",
                    "--get-thumbnail",
                    "--no-playlist",
                    "--socket-timeout", "8",
                    "--user-agent", USER_AGENT,
                    sourceUrl
            );
            pb.redirectErrorStream(true);
            Process p = pb.start();
            boolean ok = p.waitFor(12, TimeUnit.SECONDS);
            if (!ok) {
                p.destroyForcibly();
                return Optional.empty();
            }
            if (p.exitValue() == 0) {
                String out = new String(p.getInputStream().readAllBytes()).trim();
                for (String line : out.split("\\R")) {
                    String trimmed = line.trim();
                    if (trimmed.startsWith("https://") || trimmed.startsWith("http://")) {
                        return Optional.of(trimmed);
                    }
                }
            }
        } catch (Exception e) {
            log.debug("yt-dlp thumbnail lookup failed: {}", e.getMessage());
        }
        return Optional.empty();
    }

    private String safeWorkerSessionId() {
        try {
            String sid = workerService.getWorkerSessionId();
            return sid != null ? sid.trim() : "";
        } catch (Exception e) {
            return "";
        }
    }

    private static boolean isInstagramReel(Reel reel) {
        if ("INSTAGRAM".equalsIgnoreCase(reel.getPlatform())) return true;
        String url = reel.getSourceUrl();
        return url != null && url.toLowerCase().contains("instagram.com");
    }

    public static String resolveThumbnailFetchUrl(Reel reel) {
        String url = reel.getSourceUrl();
        if (url != null) {
            Matcher yt = YT_ID.matcher(url);
            if (yt.find()) {
                return "https://i.ytimg.com/vi/" + yt.group(1) + "/hqdefault.jpg";
            }
            Matcher ig = IG_SHORTCODE.matcher(url);
            if (ig.find()) {
                return "https://www.instagram.com/p/" + ig.group(1) + "/media/?size=l";
            }
        }
        String shortcode = extractShortcodeFromCanonicalOrMediaId(reel);
        if (shortcode != null && !shortcode.isBlank()) {
            return "https://www.instagram.com/p/" + shortcode + "/media/?size=l";
        }
        return null;
    }

    private static String extractShortcodeFromCanonicalOrMediaId(Reel reel) {
        String ck = reel.getCanonicalKey();
        if (ck != null && ck.startsWith("instagram:shortcode:")) {
            return ck.substring("instagram:shortcode:".length()).trim();
        }
        if (reel.getExternalMediaId() != null && !reel.getExternalMediaId().isBlank()) {
            return ReelCanonicalizationService.idToShortcode(reel.getExternalMediaId());
        }
        return null;
    }

    public record CachedThumb(byte[] bytes, String contentType) {}
    public record InstagramMediaMetadata(String thumbnailUrl, String videoUrl, String caption, String creatorUsername) {}
}
