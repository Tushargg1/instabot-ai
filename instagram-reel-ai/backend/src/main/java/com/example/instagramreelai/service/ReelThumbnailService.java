package com.example.instagramreelai.service;

import com.example.instagramreelai.entity.Reel;
import com.example.instagramreelai.repository.ReelRepository;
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
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fetches and caches thumbnail images for Reels (Instagram, YouTube Shorts, etc.)
 * and serves them from our domain to avoid browser Cross-Origin-Resource-Policy blocks.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReelThumbnailService {

    private static final Pattern IG_SHORTCODE = Pattern.compile("/(?:reel|reels|p)/([A-Za-z0-9_-]+)");
    private static final Pattern YT_ID = Pattern.compile("(?:youtube\\.com/shorts/|youtu\\.be/|v=)([A-Za-z0-9_-]{6,})");
    private static final Path THUMB_CACHE_DIR = Path.of("/tmp/instagram-reel-ai/thumbs");

    private final ReelRepository reelRepository;
    private final Map<UUID, CachedThumb> memoryCache = new ConcurrentHashMap<>();
    private final HttpClient httpClient = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(8))
            .build();

    public Optional<CachedThumb> getThumbnail(UUID reelId) {
        CachedThumb mem = memoryCache.get(reelId);
        if (mem != null && mem.bytes().length > 0) {
            return Optional.of(mem);
        }

        // Check disk cache
        try {
            Path diskFile = THUMB_CACHE_DIR.resolve(reelId + ".jpg");
            if (Files.exists(diskFile) && Files.size(diskFile) > 500) {
                byte[] bytes = Files.readAllBytes(diskFile);
                CachedThumb thumb = new CachedThumb(bytes, "image/jpeg");
                memoryCache.put(reelId, thumb);
                return Optional.of(thumb);
            }
        } catch (Exception ignored) {}

        Optional<Reel> reelOpt = reelRepository.findById(reelId);
        if (reelOpt.isEmpty()) return Optional.empty();
        Reel reel = reelOpt.get();

        String candidateUrl = resolveThumbnailFetchUrl(reel);
        if (candidateUrl == null) return Optional.empty();

        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(candidateUrl))
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
                    .timeout(Duration.ofSeconds(10))
                    .GET()
                    .build();
            HttpResponse<byte[]> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofByteArray());
            String contentType = resp.headers().firstValue("Content-Type").orElse("image/jpeg");
            if (resp.statusCode() == 200 && contentType.startsWith("image/") && resp.body().length > 500) {
                CachedThumb thumb = new CachedThumb(resp.body(), contentType);
                if (memoryCache.size() > 200) memoryCache.clear();
                memoryCache.put(reelId, thumb);
                try {
                    Files.createDirectories(THUMB_CACHE_DIR);
                    Files.write(THUMB_CACHE_DIR.resolve(reelId + ".jpg"), resp.body());
                } catch (Exception ignored) {}
                return Optional.of(thumb);
            }
        } catch (Exception e) {
            log.debug("Thumbnail fetch skipped for reel={}: {}", reelId, e.getMessage());
        }
        return Optional.empty();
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
}
