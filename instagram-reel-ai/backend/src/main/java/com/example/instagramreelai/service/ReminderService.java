package com.example.instagramreelai.service;

import com.example.instagramreelai.config.AppProperties;
import com.example.instagramreelai.dto.AiSummaryResult;
import com.example.instagramreelai.entity.*;
import com.example.instagramreelai.instagram.InstagramClient;
import com.example.instagramreelai.repository.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Slf4j
@Service
@RequiredArgsConstructor
public class ReminderService {

    private static final String GROQ_CHAT_URL = "https://api.groq.com/openai/v1/chat/completions";
    private static final String MODEL = "llama-3.3-70b-versatile";
    private static final ZoneId DISPLAY_ZONE = ZoneId.of("Asia/Kolkata");
    private static final DateTimeFormatter DISPLAY_FMT = DateTimeFormatter.ofPattern("dd MMM yyyy, hh:mm a 'IST'");

    private static final List<String> ACTIONABLE_KEYWORDS = List.of(
            "apply", "application", "job", "hiring", "intern", "internship", "opening", "vacancy",
            "deadline", "last date", "closes", "closing", "expires", "expiry", "register", "registration",
            "scholarship", "fellowship", "hackathon", "contest", "exam", "form", "submit", "grant",
            "cohort", "bootcamp", "enroll", "admission", "offer", "career"
    );

    private static final Pattern RELATIVE_TIME_PATTERN = Pattern.compile(
            "in\\s+(\\d+)\\s*(min|mins|minute|minutes|hr|hrs|hour|hours|day|days)",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern TIME_OF_DAY_PATTERN = Pattern.compile(
            "(?:at\\s+)?(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)",
            Pattern.CASE_INSENSITIVE
    );

    private final UserReminderRepository reminderRepository;
    private final DmUserAccountRepository userAccountRepository;
    private final ReelRepository reelRepository;
    private final ReelRequestRepository reelRequestRepository;
    private final ReelResourceRepository reelResourceRepository;
    private final PortalAuthService portalAuthService;
    private final InstagramClient instagramClient;
    private final AppProperties appProperties;
    private final ObjectMapper objectMapper;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    // ------------------------------------------------------------------ PORTAL CRUD (USER-SCOPED)

    @Transactional(readOnly = true)
    public List<ReminderDto> listForUser(String igsid) {
        return reminderRepository.findByIgsidOrdered(igsid).stream()
                .map(ReminderDto::from)
                .toList();
    }

    @Transactional
    public ReminderDto createForUser(String igsid, String username, CreateReminderRequest req) {
        if (req.title() == null || req.title().isBlank()) {
            throw new IllegalArgumentException("Reminder title is required.");
        }
        if (req.remindAt() == null) {
            throw new IllegalArgumentException("Reminder date/time is required.");
        }

        Reel linkedReel = null;
        String actionUrl = sanitizeHttpUrl(req.actionUrl());
        if (req.reelId() != null) {
            // Strict ownership check: user can only attach a Reel they actually requested
            boolean ownsReel = reelRequestRepository.findByInstagramSenderIdWithReelAndSummary(igsid)
                    .stream()
                    .anyMatch(rr -> rr.getReel().getId().equals(req.reelId()));
            if (!ownsReel) {
                throw new IllegalArgumentException("You can only link reminders to Reels you shared.");
            }
            linkedReel = reelRepository.findById(req.reelId()).orElse(null);
            if (actionUrl == null && linkedReel != null) {
                actionUrl = sanitizeHttpUrl(reelResourceRepository.findByReelId(linkedReel.getId())
                        .map(ReelResource::getResourceUrl)
                        .filter(u -> u != null && !u.isBlank())
                        .orElse(linkedReel.getSourceUrl()));
            }
        }

        UserReminder reminder = UserReminder.builder()
                .igsid(igsid)
                .instagramUsername(username)
                .reel(linkedReel)
                .title(req.title().trim())
                .description(req.description() != null ? req.description().trim() : null)
                .actionUrl(actionUrl)
                .deadlineAt(req.deadlineAt())
                .remindAt(req.remindAt())
                .status("PENDING")
                .source("WEB_PORTAL")
                .build();

        return ReminderDto.from(reminderRepository.save(reminder));
    }

    @Transactional
    public ReminderDto updateForUser(String igsid, UUID reminderId, UpdateReminderRequest req) {
        UserReminder reminder = reminderRepository.findByIdAndIgsid(reminderId, igsid)
                .orElseThrow(() -> new IllegalArgumentException("Reminder not found."));

        if (req.title() != null && !req.title().isBlank()) {
            reminder.setTitle(req.title().trim());
        }
        if (req.description() != null) {
            reminder.setDescription(req.description().trim());
        }
        if (req.actionUrl() != null) {
            reminder.setActionUrl(sanitizeHttpUrl(req.actionUrl()));
        }
        if (req.deadlineAt() != null) {
            reminder.setDeadlineAt(req.deadlineAt());
        }
        if (req.remindAt() != null) {
            reminder.setRemindAt(req.remindAt());
            if ("FAILED".equals(reminder.getStatus()) || "SENT".equals(reminder.getStatus())) {
                reminder.setStatus("PENDING");
            }
        }
        if (req.status() != null && !req.status().isBlank()) {
            String upper = req.status().trim().toUpperCase(Locale.ROOT);
            if (List.of("PENDING", "COMPLETED", "CANCELLED").contains(upper)) {
                reminder.setStatus(upper);
            }
        }

        return ReminderDto.from(reminderRepository.save(reminder));
    }

    @Transactional
    public void deleteForUser(String igsid, UUID reminderId) {
        UserReminder reminder = reminderRepository.findByIdAndIgsid(reminderId, igsid)
                .orElseThrow(() -> new IllegalArgumentException("Reminder not found."));
        reminderRepository.delete(reminder);
    }

    // ------------------------------------------------------------------ PROACTIVE AI DETECTION

    /**
     * Inspects a newly summarized Reel for actionable tasks/deadlines (jobs, internships, forms,
     * scholarships, etc.) and asks the DM requester(s) if they want a DM reminder set.
     */
    public void detectAndPromptIfActionable(
            Reel reel,
            AiSummaryResult summary,
            String transcript,
            List<String> recipientSenderIds,
            String accountId,
            String accessToken) {
        if (recipientSenderIds == null || recipientSenderIds.isEmpty()) return;
        if (accountId == null || accessToken == null || accessToken.isBlank()) return;

        try {
            OpportunityDetection detection = analyzeOpportunity(summary, transcript);
            if (detection == null || !detection.actionable()) {
                return;
            }

            Instant suggestedRemindAt = detection.suggestedRemindAt() != null
                    ? detection.suggestedRemindAt()
                    : (detection.deadlineAt() != null
                            ? detection.deadlineAt().minus(24, ChronoUnit.HOURS)
                            : Instant.now().plus(12, ChronoUnit.HOURS));

            // Ensure remindAt isn't in the past
            if (suggestedRemindAt.isBefore(Instant.now().plus(10, ChronoUnit.MINUTES))) {
                suggestedRemindAt = Instant.now().plus(2, ChronoUnit.HOURS);
            }

            String deadlineLine = detection.deadlineAt() != null
                    ? "📅 Deadline: " + formatInstant(detection.deadlineAt()) + "\n"
                    : "";
            String suggestedLabel = formatInstant(suggestedRemindAt);

            String promptMsg = "⏰ Actionable Task Detected!\n"
                    + "Looks like this Reel involves: \"" + detection.title() + "\"\n"
                    + deadlineLine
                    + "\nWant me to remind you in DM before you miss it? Just reply:\n"
                    + "• \"yes\" (I'll remind you on " + suggestedLabel + ")\n"
                    + "• or \"remind me tomorrow at 10am\" / \"remind me in 3 hours\"\n"
                    + "🌐 Portal: " + resolvePortalUrl();

            for (String senderId : recipientSenderIds) {
                try {
                    DmUserAccount account = portalAuthService.getOrCreateByIgsid(senderId);
                    account.setPendingReminderReelId(reel.getId());
                    account.setPendingReminderPrompt(detection.title());
                    account.setPendingReminderDeadlineAt(detection.deadlineAt());
                    account.setPendingReminderAt(suggestedRemindAt);
                    account.setPendingReminderSetAt(Instant.now());
                    userAccountRepository.save(account);

                    if (instagramClient.sendReply(accountId, senderId, promptMsg, accessToken)) {
                        portalAuthService.persistOutgoingBotDm(accountId, senderId, promptMsg);
                    }
                } catch (Exception ex) {
                    log.warn("Failed to send proactive reminder prompt to sender={}: {}", senderId, ex.getMessage());
                }
            }
        } catch (Exception e) {
            log.warn("Proactive reminder detection error for reel={}: {}", reel.getId(), e.getMessage());
        }
    }

    // ------------------------------------------------------------------ DM NATURAL LANGUAGE PARSING

    /**
     * Handles incoming DMs like "remind me tomorrow at 10am", "set reminder for ...",
     * or "yes" when replying to a proactive deadline prompt.
     */
    @Transactional
    public Optional<String> handlePotentialReminderDm(String senderId, String rawText) {
        if (rawText == null || rawText.isBlank()) return Optional.empty();
        String trimmed = rawText.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);

        DmUserAccount account = userAccountRepository.findByIgsid(senderId).orElse(null);
        boolean hasRecentSuggestion = account != null
                && account.getPendingReminderPrompt() != null
                && account.getPendingReminderSetAt() != null
                && account.getPendingReminderSetAt().isAfter(Instant.now().minus(3, ChronoUnit.HOURS));

        boolean isExplicitReminder = lower.contains("remind") || lower.contains("reminder")
                || lower.contains("alert me") || lower.contains("notify me");
        boolean isAffirmativeReply = hasRecentSuggestion && (
                lower.equals("yes") || lower.equals("y") || lower.equals("ok") || lower.equals("okay")
                        || lower.equals("sure") || lower.equals("yep") || lower.equals("haan")
                        || lower.equals("set it") || lower.equals("set reminder") || lower.startsWith("yes ")
        );

        if (!isExplicitReminder && !isAffirmativeReply) {
            return Optional.empty();
        }

        DmUserAccount resolvedAccount = account != null ? account : portalAuthService.getOrCreateByIgsid(senderId);

        Reel linkedReel = null;
        if (hasRecentSuggestion && resolvedAccount.getPendingReminderReelId() != null) {
            linkedReel = reelRepository.findById(resolvedAccount.getPendingReminderReelId()).orElse(null);
        }
        if (linkedReel == null) {
            linkedReel = reelRequestRepository.findTopByInstagramSenderIdOrderByCreatedAtDesc(senderId)
                    .map(ReelRequest::getReel)
                    .orElse(null);
        }

        ParsedReminder parsed = parseDmReminder(trimmed, resolvedAccount, linkedReel, isAffirmativeReply);
        if (parsed == null || parsed.remindAt() == null) {
            return Optional.of("⏰ Tell me when to remind you! For example:\n"
                    + "• \"remind me tomorrow at 10am to apply\"\n"
                    + "• \"remind me in 2 hours\"\n"
                    + "• \"remind me on 20 Dec at 6pm\"");
        }

        String actionUrl = null;
        if (linkedReel != null) {
            actionUrl = reelResourceRepository.findByReelId(linkedReel.getId())
                    .map(ReelResource::getResourceUrl)
                    .filter(u -> u != null && !u.isBlank())
                    .orElse(linkedReel.getSourceUrl());
        }

        UserReminder reminder = UserReminder.builder()
                .igsid(senderId)
                .instagramUsername(resolvedAccount.getInstagramUsername())
                .reel(linkedReel)
                .title(parsed.title())
                .description(parsed.notes())
                .actionUrl(actionUrl)
                .deadlineAt(parsed.deadlineAt())
                .remindAt(parsed.remindAt())
                .status("PENDING")
                .source(hasRecentSuggestion ? "AI_PROMPTED_DM" : "DM_COMMAND")
                .build();
        reminderRepository.save(reminder);

        // Clear consumed suggestion
        if (hasRecentSuggestion) {
            resolvedAccount.setPendingReminderPrompt(null);
            resolvedAccount.setPendingReminderReelId(null);
            resolvedAccount.setPendingReminderAt(null);
            resolvedAccount.setPendingReminderDeadlineAt(null);
            resolvedAccount.setPendingReminderSetAt(null);
            userAccountRepository.save(resolvedAccount);
        }

        String reply = "✅ Reminder Set!\n"
                + "📌 Task: " + reminder.getTitle() + "\n"
                + "⏰ I'll DM you on: " + formatInstant(reminder.getRemindAt()) + "\n"
                + (reminder.getDeadlineAt() != null ? "📅 Deadline: " + formatInstant(reminder.getDeadlineAt()) + "\n" : "")
                + "🌐 Manage all reminders: " + resolvePortalUrl();

        return Optional.of(reply);
    }

    // ------------------------------------------------------------------ SCHEDULED DM DISPATCHER

    @Scheduled(fixedDelay = 20000)
    public void dispatchDueReminders() {
        List<UserReminder> due = reminderRepository
                .findByStatusAndRemindAtLessThanEqualOrderByRemindAtAsc("PENDING", Instant.now());
        if (due.isEmpty()) return;

        String accountId = portalAuthService.resolveBotAccountId();
        String accessToken = portalAuthService.resolveBotAccessToken(accountId);
        if (accountId == null || accessToken == null || accessToken.isBlank()) {
            log.warn("Reminder dispatcher skipped: Instagram account/token not configured.");
            return;
        }

        for (UserReminder reminder : due) {
            try {
                // Claim row first so concurrent polls cannot double-send
                reminder.setStatus("SENDING");
                reminderRepository.saveAndFlush(reminder);

                StringBuilder msg = new StringBuilder();
                msg.append("⏰ REMINDER: ").append(reminder.getTitle()).append("\n\n");
                if (reminder.getDescription() != null && !reminder.getDescription().isBlank()) {
                    msg.append("📝 ").append(reminder.getDescription()).append("\n");
                }
                if (reminder.getDeadlineAt() != null) {
                    msg.append("📅 Deadline: ").append(formatInstant(reminder.getDeadlineAt())).append("\n");
                }
                if (reminder.getActionUrl() != null && !reminder.getActionUrl().isBlank()) {
                    msg.append("🔗 Link: ").append(reminder.getActionUrl()).append("\n");
                }
                msg.append("\n🌐 Portal: ").append(resolvePortalUrl());

                boolean sent = instagramClient.sendReply(accountId, reminder.getIgsid(), msg.toString().trim(), accessToken);
                if (sent) {
                    reminder.setStatus("SENT");
                    reminder.setSentAt(Instant.now());
                    reminder.setLastError(null);
                    portalAuthService.persistOutgoingBotDm(accountId, reminder.getIgsid(), msg.toString().trim());
                    log.info("Dispatched DM reminder id={} to igsid={}", reminder.getId(), reminder.getIgsid());
                } else {
                    reminder.setStatus("FAILED");
                    reminder.setLastError("Instagram rejected DM delivery (check 24h messaging window).");
                }
            } catch (Exception e) {
                reminder.setStatus("FAILED");
                reminder.setLastError(e.getMessage());
                log.error("Failed dispatching reminder id={}: {}", reminder.getId(), e.getMessage());
            }
            reminderRepository.saveAndFlush(reminder);
        }
    }

    /** Rejects dangerous URL schemes such as javascript: or data: (XSS protection). */
    public static String sanitizeHttpUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) return null;
        String trimmed = rawUrl.trim();
        try {
            URI uri = URI.create(trimmed);
            String scheme = uri.getScheme();
            if ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) {
                return trimmed;
            }
        } catch (Exception ignored) {}
        throw new IllegalArgumentException("Action URL must start with http:// or https://");
    }

    // ------------------------------------------------------------------ AI & PARSING HELPERS

    private OpportunityDetection analyzeOpportunity(AiSummaryResult summary, String transcript) {
        String combined = ((summary.getTitle() != null ? summary.getTitle() : "") + " "
                + (summary.getSummary() != null ? summary.getSummary() : "") + " "
                + (summary.getActionItems() != null ? String.join(" ", summary.getActionItems()) : "") + " "
                + (transcript != null ? transcript : "")).toLowerCase(Locale.ROOT);

        boolean keywordHit = ACTIONABLE_KEYWORDS.stream().anyMatch(combined::contains);
        if (!keywordHit) {
            return new OpportunityDetection(false, null, null, null);
        }

        String apiKey = appProperties.getOpenai().getApiKey();
        if (apiKey != null && !apiKey.isBlank()) {
            try {
                String nowIst = ZonedDateTime.now(DISPLAY_ZONE).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
                String prompt = """
                        Analyze this Reel summary and transcript to decide if it describes a time-sensitive action or deadline for the viewer (e.g., applying for a job/internship, registering for an exam/hackathon/scholarship/course, claiming a limited offer, filing something).
                        Current date/time (IST): %s
                        Reel title: %s
                        Summary: %s
                        Action items: %s
                        Transcript excerpt: %s

                        Return ONLY strict JSON:
                        {
                          "actionable": true or false,
                          "title": "short 4-8 word action title e.g. Apply for Google Internship",
                          "deadlineIso": "ISO-8601 timestamp with offset if a specific deadline date is mentioned, else null",
                          "suggestedRemindAtIso": "ISO-8601 timestamp with offset ~24h before deadline (or tomorrow 10:00 AM IST if no exact date), else null"
                        }
                        """.formatted(
                        nowIst,
                        summary.getTitle() != null ? summary.getTitle() : "",
                        summary.getSummary() != null ? summary.getSummary() : "",
                        summary.getActionItems() != null ? String.join("; ", summary.getActionItems()) : "",
                        transcript != null ? transcript.substring(0, Math.min(1200, transcript.length())) : ""
                );

                JsonNode json = callGroqJson(apiKey, prompt);
                if (json != null && json.path("actionable").asBoolean(false)) {
                    String title = json.path("title").asText("Complete task from Reel").trim();
                    Instant deadline = parseIsoSafe(json.path("deadlineIso").asText(null));
                    Instant remindAt = parseIsoSafe(json.path("suggestedRemindAtIso").asText(null));
                    return new OpportunityDetection(true, title, deadline, remindAt);
                }
                if (json != null && !json.path("actionable").asBoolean(true)) {
                    return new OpportunityDetection(false, null, null, null);
                }
            } catch (Exception e) {
                log.debug("Groq opportunity detection fallback: {}", e.getMessage());
            }
        }

        String fallbackTitle = summary.getTitle() != null && !summary.getTitle().isBlank()
                ? "Follow up on: " + summary.getTitle()
                : "Action from your shared Reel";
        Instant tomorrowTenAm = ZonedDateTime.now(DISPLAY_ZONE).plusDays(1)
                .withHour(10).withMinute(0).withSecond(0).withNano(0).toInstant();
        return new OpportunityDetection(true, fallbackTitle, null, tomorrowTenAm);
    }

    private ParsedReminder parseDmReminder(String message, DmUserAccount account, Reel linkedReel, boolean isAffirmative) {
        if (isAffirmative && account.getPendingReminderAt() != null) {
            String title = account.getPendingReminderPrompt() != null
                    ? account.getPendingReminderPrompt()
                    : "Follow up on Reel task";
            return new ParsedReminder(title, null, account.getPendingReminderAt(), account.getPendingReminderDeadlineAt());
        }

        String apiKey = appProperties.getOpenai().getApiKey();
        if (apiKey != null && !apiKey.isBlank()) {
            try {
                String nowIst = ZonedDateTime.now(DISPLAY_ZONE).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
                String ctxTitle = account.getPendingReminderPrompt() != null
                        ? account.getPendingReminderPrompt()
                        : (linkedReel != null && linkedReel.getSummary() != null ? linkedReel.getSummary().getTitle() : "");
                String ctxDeadline = account.getPendingReminderDeadlineAt() != null
                        ? account.getPendingReminderDeadlineAt().toString()
                        : "none";

                String prompt = """
                        Parse the user's DM into a scheduled reminder.
                        Current date/time (IST): %s
                        Recent Reel context title: %s
                        Recent detected deadline (UTC): %s
                        User DM: "%s"

                        Return ONLY strict JSON:
                        {
                          "title": "concise task title (use context title if user only gave a time like 'remind me tomorrow at 10am')",
                          "notes": "optional short note or null",
                          "remindAtIso": "ISO-8601 timestamp with +05:30 offset (must be in the future relative to current IST time)",
                          "deadlineAtIso": "ISO-8601 timestamp with offset if deadline mentioned or from context, else null"
                        }
                        """.formatted(nowIst, ctxTitle, ctxDeadline, message.replace("\"", "'"));

                JsonNode json = callGroqJson(apiKey, prompt);
                if (json != null) {
                    Instant remindAt = parseIsoSafe(json.path("remindAtIso").asText(null));
                    if (remindAt != null) {
                        String title = json.path("title").asText(ctxTitle != null && !ctxTitle.isBlank() ? ctxTitle : "Task Reminder").trim();
                        String notes = json.path("notes").isNull() ? null : json.path("notes").asText(null);
                        Instant deadlineAt = parseIsoSafe(json.path("deadlineAtIso").asText(null));
                        return new ParsedReminder(title, notes, remindAt, deadlineAt);
                    }
                }
            } catch (Exception e) {
                log.debug("Groq DM reminder parse fallback: {}", e.getMessage());
            }
        }

        return deterministicParse(message, account);
    }

    /** Deterministic time parser fallback ("in 2 hours", "tomorrow at 10am", "at 6pm"). */
    ParsedReminder deterministicParse(String message, DmUserAccount account) {
        String lower = message.toLowerCase(Locale.ROOT);
        Instant remindAt = null;

        Matcher rel = RELATIVE_TIME_PATTERN.matcher(lower);
        if (rel.find()) {
            long amount = Long.parseLong(rel.group(1));
            String unit = rel.group(2);
            if (unit.startsWith("min")) remindAt = Instant.now().plus(amount, ChronoUnit.MINUTES);
            else if (unit.startsWith("h")) remindAt = Instant.now().plus(amount, ChronoUnit.HOURS);
            else if (unit.startsWith("d")) remindAt = Instant.now().plus(amount, ChronoUnit.DAYS);
        }

        if (remindAt == null) {
            ZonedDateTime base = ZonedDateTime.now(DISPLAY_ZONE);
            if (lower.contains("tomorrow")) base = base.plusDays(1);
            Matcher tod = TIME_OF_DAY_PATTERN.matcher(lower);
            if (tod.find()) {
                int hour = Integer.parseInt(tod.group(1));
                int minute = tod.group(2) != null ? Integer.parseInt(tod.group(2)) : 0;
                String ampm = tod.group(3).toLowerCase(Locale.ROOT);
                if ("pm".equals(ampm) && hour < 12) hour += 12;
                if ("am".equals(ampm) && hour == 12) hour = 0;
                ZonedDateTime target = base.withHour(hour).withMinute(minute).withSecond(0).withNano(0);
                if (!lower.contains("tomorrow") && target.isBefore(ZonedDateTime.now(DISPLAY_ZONE))) {
                    target = target.plusDays(1);
                }
                remindAt = target.toInstant();
            } else if (lower.contains("tomorrow")) {
                remindAt = base.withHour(10).withMinute(0).withSecond(0).withNano(0).toInstant();
            }
        }

        if (remindAt == null && account != null && account.getPendingReminderAt() != null) {
            remindAt = account.getPendingReminderAt();
        }
        if (remindAt == null) return null;

        String title = (account != null && account.getPendingReminderPrompt() != null && !account.getPendingReminderPrompt().isBlank())
                ? account.getPendingReminderPrompt()
                : "Task Reminder: " + (message.length() > 60 ? message.substring(0, 60) + "..." : message);

        return new ParsedReminder(title, message, remindAt, account != null ? account.getPendingReminderDeadlineAt() : null);
    }

    private JsonNode callGroqJson(String apiKey, String prompt) throws Exception {
        Map<String, Object> body = Map.of(
                "model", MODEL,
                "temperature", 0.1,
                "response_format", Map.of("type", "json_object"),
                "messages", List.of(Map.of("role", "user", "content", prompt))
        );
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(GROQ_CHAT_URL))
                .header("Authorization", "Bearer " + apiKey)
                .header("Content-Type", "application/json")
                .timeout(Duration.ofSeconds(15))
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                .build();
        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() != 200) return null;
        String content = objectMapper.readTree(resp.body())
                .path("choices").path(0).path("message").path("content").asText("");
        if (content.isBlank()) return null;
        return objectMapper.readTree(content);
    }

    private Instant parseIsoSafe(String iso) {
        if (iso == null || iso.isBlank() || "null".equalsIgnoreCase(iso.trim())) return null;
        try {
            return OffsetDateTime.parse(iso.trim()).toInstant();
        } catch (Exception e) {
            try {
                return Instant.parse(iso.trim());
            } catch (Exception e2) {
                return null;
            }
        }
    }

    private String formatInstant(Instant instant) {
        return instant.atZone(DISPLAY_ZONE).format(DISPLAY_FMT);
    }

    private String resolvePortalUrl() {
        String envUrl = System.getenv("PUBLIC_PORTAL_URL");
        if (envUrl != null && !envUrl.isBlank()) {
            return envUrl.trim().replaceAll("/+$", "");
        }
        return "https://public-portal-ecru.vercel.app";
    }

    public record OpportunityDetection(boolean actionable, String title, Instant deadlineAt, Instant suggestedRemindAt) {}
    public record ParsedReminder(String title, String notes, Instant remindAt, Instant deadlineAt) {}

    public record CreateReminderRequest(
            UUID reelId,
            String title,
            String description,
            String actionUrl,
            Instant deadlineAt,
            Instant remindAt
    ) {}

    public record UpdateReminderRequest(
            String title,
            String description,
            String actionUrl,
            Instant deadlineAt,
            Instant remindAt,
            String status
    ) {}

    public record ReminderDto(
            UUID id,
            UUID reelId,
            String reelTitle,
            String title,
            String description,
            String actionUrl,
            Instant deadlineAt,
            Instant remindAt,
            String status,
            String source,
            Instant sentAt,
            String lastError,
            Instant createdAt
    ) {
        public static ReminderDto from(UserReminder r) {
            String rTitle = null;
            UUID rId = null;
            if (r.getReel() != null) {
                rId = r.getReel().getId();
                if (r.getReel().getSummary() != null) {
                    rTitle = r.getReel().getSummary().getTitle();
                }
            }
            return new ReminderDto(
                    r.getId(), rId, rTitle,
                    r.getTitle(), r.getDescription(), r.getActionUrl(),
                    r.getDeadlineAt(), r.getRemindAt(), r.getStatus(),
                    r.getSource(), r.getSentAt(), r.getLastError(), r.getCreatedAt()
            );
        }
    }
}
