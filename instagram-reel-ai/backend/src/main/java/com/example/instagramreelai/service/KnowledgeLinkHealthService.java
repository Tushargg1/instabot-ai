package com.example.instagramreelai.service;

import com.example.instagramreelai.entity.ExtractedKnowledgeItem;
import com.example.instagramreelai.repository.ExtractedKnowledgeItemRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * Checks freshness and HTTP health of URLs stored on Knowledge Hub items.
 * Rejects private/loopback/link-local addresses to prevent SSRF.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KnowledgeLinkHealthService {

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(6);
    private static final int MAX_REDIRECTS = 3;
    private static final String USER_AGENT = "UniReelVerse-LinkChecker/1.0 (+https://unireelverse.vercel.app)";

    private final ExtractedKnowledgeItemRepository itemRepository;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(REQUEST_TIMEOUT)
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    /**
     * Runs once daily at 04:30 UTC to keep link status fresh.
     */
    @Scheduled(cron = "0 30 4 * * *")
    public void scheduledLinkCheck() {
        try {
            Map<String, Object> summary = checkAllLinks();
            log.info("Scheduled knowledge link check complete: {}", summary);
        } catch (Exception e) {
            log.warn("Scheduled knowledge link check failed: {}", e.getMessage());
        }
    }

    public Map<String, Object> checkAllLinks() {
        List<ExtractedKnowledgeItem> items = itemRepository.findAll();
        Instant verifiedAt = Instant.now();

        int checked = 0;
        int live = 0;
        int redirect = 0;
        int restricted = 0;
        int dead = 0;
        int missing = 0;

        // Deduplicate HTTP probes by normalized URL within the same batch
        Map<String, LinkCheckResult> urlCache = new HashMap<>();

        for (ExtractedKnowledgeItem item : items) {
            String rawUrl = item.getUrl();
            if (rawUrl == null || rawUrl.isBlank()) {
                item.setLinkStatus("MISSING");
                item.setLinkHttpCode(null);
                item.setLastVerifiedAt(verifiedAt);
                missing++;
                continue;
            }

            String normalizedUrl = rawUrl.trim();
            if (!normalizedUrl.startsWith("http://") && !normalizedUrl.startsWith("https://")) {
                normalizedUrl = "https://" + normalizedUrl;
            }

            LinkCheckResult result = urlCache.computeIfAbsent(normalizedUrl, this::probeUrl);
            item.setLinkStatus(result.status());
            item.setLinkHttpCode(result.httpCode());
            item.setLastVerifiedAt(verifiedAt);
            checked++;

            switch (result.status()) {
                case "LIVE" -> live++;
                case "REDIRECT" -> redirect++;
                case "RESTRICTED" -> restricted++;
                default -> dead++;
            }
        }

        itemRepository.saveAll(items);

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("total", items.size());
        summary.put("checked", checked);
        summary.put("live", live);
        summary.put("redirect", redirect);
        summary.put("restricted", restricted);
        summary.put("dead", dead);
        summary.put("missing", missing);
        summary.put("verifiedAt", verifiedAt.toString());
        return summary;
    }

    LinkCheckResult probeUrl(String urlStr) {
        String current = urlStr;
        boolean sawRedirect = false;

        try {
            for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
                URI uri = URI.create(current);
                if (!isSafeExternalUri(uri)) {
                    return new LinkCheckResult("DEAD", null);
                }

                HttpResponse<Void> resp = sendProbe(uri, "HEAD");
                int code = resp.statusCode();

                // Some hosts block HEAD (405/403/400/501) — retry once with GET
                if (code == 405 || code == 403 || code == 400 || code == 501) {
                    resp = sendProbe(uri, "GET");
                    code = resp.statusCode();
                }

                if (code >= 300 && code < 400) {
                    String location = resp.headers().firstValue("Location").orElse(null);
                    if (location == null || location.isBlank()) {
                        return new LinkCheckResult("REDIRECT", code);
                    }
                    URI next = uri.resolve(location.trim());
                    if (!isSafeExternalUri(next)) {
                        return new LinkCheckResult("DEAD", code);
                    }
                    current = next.toString();
                    sawRedirect = true;
                    continue;
                }

                if (code >= 200 && code < 300) {
                    return new LinkCheckResult(sawRedirect ? "REDIRECT" : "LIVE", code);
                }
                if (code == 401 || code == 403 || code == 429) {
                    return new LinkCheckResult("RESTRICTED", code);
                }
                return new LinkCheckResult("DEAD", code);
            }
            return new LinkCheckResult("REDIRECT", 302);
        } catch (Exception e) {
            return new LinkCheckResult("DEAD", null);
        }
    }

    private HttpResponse<Void> sendProbe(URI uri, String method) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(uri)
                .timeout(REQUEST_TIMEOUT)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "*/*");
        if ("HEAD".equals(method)) {
            builder.method("HEAD", HttpRequest.BodyPublishers.noBody());
        } else {
            builder.GET();
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.discarding());
    }

    static boolean isSafeExternalUri(URI uri) {
        if (uri == null || uri.getScheme() == null || uri.getHost() == null) {
            return false;
        }
        String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            return false;
        }
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        if (host.equals("localhost") || host.endsWith(".local") || host.endsWith(".internal")) {
            return false;
        }
        try {
            InetAddress[] addresses = InetAddress.getAllByName(host);
            if (addresses.length == 0) return false;
            for (InetAddress addr : addresses) {
                if (addr.isAnyLocalAddress()
                        || addr.isLoopbackAddress()
                        || addr.isLinkLocalAddress()
                        || addr.isSiteLocalAddress()
                        || addr.isMulticastAddress()) {
                    return false;
                }
                byte[] raw = addr.getAddress();
                if (raw.length == 4) {
                    int b0 = raw[0] & 0xFF;
                    int b1 = raw[1] & 0xFF;
                    // Reject CGNAT 100.64.0.0/10 and cloud metadata 169.254.0.0/16
                    if (b0 == 100 && b1 >= 64 && b1 <= 127) return false;
                    if (b0 == 169 && b1 == 254) return false;
                }
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public record LinkCheckResult(String status, Integer httpCode) {}
}
