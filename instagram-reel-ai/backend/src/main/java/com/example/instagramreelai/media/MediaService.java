package com.example.instagramreelai.media;

import com.example.instagramreelai.config.AppProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Slf4j
@Service
@RequiredArgsConstructor
public class MediaService {

    private static final Set<String> ALLOWED_MIME_TYPES = Set.of(
            "video/mp4", "video/quicktime", "video/webm",
            "audio/mpeg", "audio/mp4", "audio/ogg", "audio/wav"
    );

    private final AppProperties appProperties;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(30))
            .build();

    /**
     * Downloads media from the given URL to a temporary file.
     * Supports direct CDN URLs as well as YouTube Shorts, TikTok and Instagram Reels via yt-dlp.
     * For social video URLs (instagram/youtube/tiktok) we ONLY try yt-dlp — direct download would 403.
     */
    public Path downloadMedia(String mediaUrl) throws IOException, InterruptedException {
        return downloadMedia(mediaUrl, null);
    }

    public Path downloadMedia(String mediaUrl, String instagramSessionId) throws IOException, InterruptedException {
        if (isSocialVideoUrl(mediaUrl)) {
            // Never attempt direct HTTP download for social platform page URLs — always 403/redirect.
            return downloadViaYtDlp(mediaUrl, instagramSessionId);
        }
        try {
            return downloadDirect(mediaUrl);
        } catch (IOException directEx) {
            log.warn("Direct download failed ({}); falling back to yt-dlp", directEx.getMessage());
            return downloadViaYtDlp(mediaUrl, instagramSessionId);
        }
    }

    private Path downloadViaYtDlp(String url, String instagramSessionId) throws IOException, InterruptedException {
        Path tempDir = Path.of(appProperties.getMedia().getTempDir());
        Files.createDirectories(tempDir);
        Path outputFile = tempDir.resolve(UUID.randomUUID() + ".mp3");
        Path cookieFile = null;

        try {
            java.util.List<String> cmd = new java.util.ArrayList<>(java.util.List.of(
                    "yt-dlp",
                    "-f", "ba/b",
                    "-x",
                    "--audio-format", "mp3",
                    "-o", outputFile.toString(),
                    "--max-filesize", "25M",
                    "--no-playlist",
                    "--retries", "2",
                    "--socket-timeout", "15",
                    "--user-agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
            ));

            if (instagramSessionId != null && !instagramSessionId.isBlank()
                    && url != null && url.toLowerCase().contains("instagram.com")) {
                cookieFile = tempDir.resolve("ig-cookies-" + UUID.randomUUID() + ".txt");
                String netscapeCookies = "# Netscape HTTP Cookie File\n"
                        + ".instagram.com\tTRUE\t/\tTRUE\t1893456000\tsessionid\t"
                        + instagramSessionId.trim().replaceAll("[\\r\\n]", "") + "\n";
                Files.writeString(cookieFile, netscapeCookies);
                cmd.add("--cookies");
                cmd.add(cookieFile.toString());
            }
            cmd.add(url);

            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            Process process = pb.start();
            boolean finished = process.waitFor(60, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                Files.deleteIfExists(outputFile);
                throw new IOException("yt-dlp audio download timed out after 60 seconds");
            }
            if (process.exitValue() != 0 || !Files.exists(outputFile) || Files.size(outputFile) == 0) {
                String processOutput = new String(process.getInputStream().readAllBytes());
                Files.deleteIfExists(outputFile);
                log.error("yt-dlp audio extraction exited with error code {}: {}", process.exitValue(), processOutput);
                throw new IOException("yt-dlp audio extraction exited with error (code " + process.exitValue() + "): " + processOutput);
            }
            return outputFile;
        } finally {
            if (cookieFile != null) {
                try { Files.deleteIfExists(cookieFile); } catch (Exception ignored) {}
            }
        }
    }

    private boolean isSocialVideoUrl(String url) {
        if (url == null) return false;
        try {
            String host = URI.create(url).getHost();
            if (host == null) return false;
            String h = host.toLowerCase();
            // Direct CDN media URLs (cdninstagram.com, lookaside.fbsbx.com, fbcdn.net) are downloadable directly
            if (h.contains("cdninstagram.com") || h.contains("fbsbx.com") || h.contains("fbcdn.net")) {
                return false;
            }
            return h.equals("instagram.com") || h.endsWith(".instagram.com")
                    || h.equals("youtube.com") || h.endsWith(".youtube.com") || h.equals("youtu.be")
                    || h.equals("tiktok.com") || h.endsWith(".tiktok.com");
        } catch (Exception e) {
            String lower = url.toLowerCase();
            return (lower.contains("youtube.com") || lower.contains("youtu.be")
                    || lower.contains("tiktok.com")
                    || lower.contains("instagram.com"))
                    && !lower.contains("cdninstagram.com");
        }
    }

    private Path downloadDirect(String mediaUrl) throws IOException, InterruptedException {
        validateUrl(mediaUrl);

        Path tempDir = Path.of(appProperties.getMedia().getTempDir());
        Files.createDirectories(tempDir);

        Path tempFile = tempDir.resolve(UUID.randomUUID() + ".media");

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(mediaUrl))
                .timeout(Duration.ofMinutes(5))
                .GET()
                .build();

        HttpResponse<Path> response = httpClient.send(request, HttpResponse.BodyHandlers.ofFile(tempFile));

        if (response.statusCode() != 200) {
            Files.deleteIfExists(tempFile);
            throw new IOException("Download failed with status " + response.statusCode());
        }

        // Validate file size
        long maxBytes = (long) appProperties.getMedia().getMaxSizeMb() * 1024 * 1024;
        long fileSize = Files.size(tempFile);
        if (fileSize > maxBytes) {
            Files.deleteIfExists(tempFile);
            throw new IOException("Media exceeds maximum size: " + fileSize + " bytes");
        }

        return tempFile;
    }

    /**
     * Extracts audio from a video file using FFmpeg.
     * Optimized for Whisper: 16kHz mono 32kbps MP3 (~200KB per minute)
     * Cuts upload and transcription latency by >60%.
     */
    public Path extractAudio(Path videoFile) throws IOException, InterruptedException {
        Path audioFile = videoFile.resolveSibling(UUID.randomUUID() + ".mp3");
        String ffmpegPath = appProperties.getMedia().getFfmpegPath();

        ProcessBuilder pb = new ProcessBuilder(
                ffmpegPath, "-i", videoFile.toString(),
                "-vn", "-acodec", "libmp3lame", "-b:a", "32k", "-ac", "1", "-ar", "16000",
                "-y", audioFile.toString()
        );
        pb.redirectErrorStream(true);
        Process process = pb.start();

        int exitCode = process.waitFor();
        if (exitCode != 0) {
            Files.deleteIfExists(audioFile);
            throw new IOException("FFmpeg audio extraction failed with exit code " + exitCode);
        }

        return audioFile;
    }

    /**
     * Extracts a JPEG preview frame from a downloaded video file via FFmpeg.
     * Returns empty if extraction fails or the source is audio-only.
     */
    public java.util.Optional<byte[]> extractThumbnail(Path videoFile) {
        Path thumbFile = videoFile.resolveSibling(UUID.randomUUID() + ".jpg");
        String ffmpegPath = appProperties.getMedia().getFfmpegPath();
        try {
            ProcessBuilder pb = new ProcessBuilder(
                    ffmpegPath, "-y", "-ss", "00:00:00.5",
                    "-i", videoFile.toString(),
                    "-vframes", "1",
                    "-q:v", "4",
                    "-vf", "scale=480:-2",
                    thumbFile.toString()
            );
            pb.redirectErrorStream(true);
            Process process = pb.start();
            boolean done = process.waitFor(15, TimeUnit.SECONDS);
            if (!done) {
                process.destroyForcibly();
                return java.util.Optional.empty();
            }
            if (process.exitValue() == 0 && Files.exists(thumbFile) && Files.size(thumbFile) > 500) {
                return java.util.Optional.of(Files.readAllBytes(thumbFile));
            }
        } catch (Exception e) {
            log.debug("Thumbnail frame extraction skipped: {}", e.getMessage());
        } finally {
            try { Files.deleteIfExists(thumbFile); } catch (Exception ignored) {}
        }
        return java.util.Optional.empty();
    }

    /**
     * Validates a MIME type against allowed types.
     */
    public boolean isAllowedMimeType(String mimeType) {
        return mimeType != null && ALLOWED_MIME_TYPES.contains(mimeType.toLowerCase());
    }

    /**
     * Cleans up temporary files.
     */
    public void cleanup(Path... files) {
        for (Path file : files) {
            if (file != null) {
                try {
                    Files.deleteIfExists(file);
                } catch (IOException e) {
                    log.warn("Failed to delete temp file: {}", file, e);
                }
            }
        }
    }

    /**
     * SSRF protection: reject private/internal network URLs.
     */
    private void validateUrl(String url) throws IOException {
        try {
            URI uri = URI.create(url);
            String host = uri.getHost();

            if (host == null) {
                throw new IOException("Invalid URL: no host");
            }

            InetAddress address = InetAddress.getByName(host);
            if (address.isLoopbackAddress() || address.isSiteLocalAddress() ||
                    address.isLinkLocalAddress() || address.isAnyLocalAddress()) {
                throw new IOException("SSRF protection: cannot access internal address " + host);
            }

            String scheme = uri.getScheme();
            if (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme)) {
                throw new IOException("Only HTTP/HTTPS URLs are allowed");
            }
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Invalid URL: " + url, e);
        }
    }
}
