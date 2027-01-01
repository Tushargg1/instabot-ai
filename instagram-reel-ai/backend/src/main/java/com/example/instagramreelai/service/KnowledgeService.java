package com.example.instagramreelai.service;

import com.example.instagramreelai.dto.AiSummaryResult;
import com.example.instagramreelai.dto.CategoryCountDto;
import com.example.instagramreelai.dto.ExtractedKnowledgeItemDto;
import com.example.instagramreelai.entity.ExtractedKnowledgeItem;
import com.example.instagramreelai.entity.Reel;
import com.example.instagramreelai.entity.ReelRequest;
import com.example.instagramreelai.entity.ReelSummary;
import com.example.instagramreelai.entity.UserReminder;
import com.example.instagramreelai.instagram.InstagramUserProfile;
import com.example.instagramreelai.repository.ExtractedKnowledgeItemRepository;
import com.example.instagramreelai.repository.ReelRepository;
import com.example.instagramreelai.repository.ReelRequestRepository;
import com.example.instagramreelai.repository.ReelSummaryRepository;
import com.example.instagramreelai.repository.UserReminderRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Slf4j
@Service
@RequiredArgsConstructor
public class KnowledgeService {

    public static final List<String> CANONICAL_CATEGORIES = List.of(
            "Tools",
            "Jobs & Careers",
            "GitHub Repos",
            "Prompts & Workflows",
            "Guides & Skills",
            "Design & UX",
            "AI Models",
            "Companies",
            "Resources"
    );

    public static final String COLLECTION_ACTIONABLE = "ACTIONABLE_THIS_WEEK";
    public static final String COLLECTION_TOOLS = "TOOLS_TO_TRY";
    public static final String COLLECTION_PROMPTS = "SAVED_PROMPTS";
    public static final String COLLECTION_JOBS = "JOB_OPPORTUNITIES";
    public static final String COLLECTION_GENERAL = "GENERAL";

    private static final Pattern FREE_PATTERN = Pattern.compile(
            "\\b(free\\s*tier|free\\s*plan|100%\\s*free|completely\\s*free|free\\s*to\\s*use|free\\s*tool|open[-\\s]?source|free)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern PAID_PATTERN = Pattern.compile(
            "(\\$\\s*\\d+(?:[.,]\\d+)?|₹\\s*\\d+(?:[.,]\\d+)?|\\bpaid\\s*only\\b|\\bsubscription\\b|\\bper\\s*month\\b|/mo\\b|\\bpro\\s*plan\\b|\\bpricing\\b|\\busd\\s*\\d+)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern PRICE_TOKEN_PATTERN = Pattern.compile(
            "(?:\\$|₹|USD\\s*|INR\\s*)\\s*(\\d+(?:[.,]\\d+)?)(?:\\s*(?:/mo|per\\s*month|/month|/yr|per\\s*year|k|l|lakh))?",
            Pattern.CASE_INSENSITIVE);

    private static final Map<String, String> BRAND_REPLACEMENTS = new LinkedHashMap<>();
    static {
        BRAND_REPLACEMENTS.put("जैमिनाई", "Gemini");
        BRAND_REPLACEMENTS.put("जेमिनाई", "Gemini");
        BRAND_REPLACEMENTS.put("जेमिनी", "Gemini");
        BRAND_REPLACEMENTS.put("चैट जीपीटी", "ChatGPT");
        BRAND_REPLACEMENTS.put("चैटजीपीटी", "ChatGPT");
        BRAND_REPLACEMENTS.put("क्लॉड", "Claude");
        BRAND_REPLACEMENTS.put("क्लाउड एआई", "Claude");
        BRAND_REPLACEMENTS.put("सीडेंस 2.5", "Seedance 2.5");
        BRAND_REPLACEMENTS.put("सीडेंस", "Seedance");
    }

    private static final Pattern CHAT_GPT_PATTERN = Pattern.compile("\\bchat\\s+gpt\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern OPEN_AI_PATTERN = Pattern.compile("\\bopen\\s+ai\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern ELEVEN_LABS_PATTERN = Pattern.compile("\\beleven\\s+labs\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern MID_JOURNEY_PATTERN = Pattern.compile("\\bmid\\s+journey\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern GIT_HUB_PATTERN = Pattern.compile("\\bgit\\s+hub\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern SEEDANCE_DRIFT_PATTERN = Pattern.compile("\\b(?:sedans|seedans)\\s*(\\d+(?:\\.\\d+)?)?", Pattern.CASE_INSENSITIVE);
    private static final Pattern N8N_DRIFT_PATTERN = Pattern.compile("\\bn\\s*8\\s*n\\b", Pattern.CASE_INSENSITIVE);

    private final ExtractedKnowledgeItemRepository itemRepository;
    private final ReelRequestRepository requestRepository;
    private final ReelRepository reelRepository;
    private final ReelSummaryRepository summaryRepository;
    private final UserReminderRepository reminderRepository;
    private final InstagramUserProfileService userProfileService;
    private final ObjectMapper objectMapper;

    @Transactional
    public void saveExtractedItems(Reel reel, AiSummaryResult result) {
        if (result == null || result.getExtractedItems() == null || result.getExtractedItems().isEmpty()) {
            return;
        }

        String senderId = null;
        String senderUsername = null;
        String senderName = null;
        String senderAvatar = null;

        List<ReelRequest> requests = requestRepository.findByReelId(reel.getId());
        if (!requests.isEmpty()) {
            ReelRequest firstReq = requests.get(0);
            senderId = firstReq.getInstagramSenderId();
            if (senderId != null && !senderId.isBlank()) {
                Optional<InstagramUserProfile> profileOpt = userProfileService.getProfile(senderId);
                if (profileOpt.isPresent()) {
                    InstagramUserProfile p = profileOpt.get();
                    senderUsername = p.getUsername();
                    senderName = p.getName();
                    senderAvatar = p.getProfilePic();
                }
            }
        }

        String sourceReelTitle = result.getTitle() != null && !result.getTitle().isBlank()
                ? normalizeInlineText(result.getTitle())
                : (reel.getCaption() != null && !reel.getCaption().isBlank()
                    ? (reel.getCaption().length() > 60 ? reel.getCaption().substring(0, 57) + "..." : reel.getCaption())
                    : "Instagram Reel");

        for (ExtractedKnowledgeItemDto dto : result.getExtractedItems()) {
            try {
                List<String> tagList = (dto.getTags() != null && !dto.getTags().isEmpty())
                        ? dto.getTags()
                        : (result.getTopics() != null ? result.getTopics() : Collections.emptyList());
                String tagsJson = !tagList.isEmpty() ? objectMapper.writeValueAsString(tagList) : null;

                String cleanTitle = normalizeTitle(dto.getTitle() != null && !dto.getTitle().isBlank() ? dto.getTitle() : "Key Resource");
                String cleanSummary = normalizeInlineText(dto.getSummary() != null && !dto.getSummary().isBlank() ? dto.getSummary() : result.getSummary());
                String cleanKeyData = normalizeInlineText(dto.getKeyData());
                String cleanCategory = normalizeCategory(dto.getCategory(), cleanTitle, cleanSummary);
                String cleanSubCategory = normalizeSubCategory(dto.getSubCategory());
                String cleanUrl = dto.getUrl() != null && !dto.getUrl().isBlank() ? dto.getUrl().trim() : null;
                String collectionTag = classifyCollection(cleanCategory, cleanTitle, cleanSummary, cleanKeyData, tagList);

                ExtractedKnowledgeItem item = ExtractedKnowledgeItem.builder()
                        .reel(reel)
                        .title(cleanTitle)
                        .category(cleanCategory)
                        .subCategory(cleanSubCategory)
                        .summary(cleanSummary)
                        .keyData(cleanKeyData)
                        .url(cleanUrl)
                        .tags(tagsJson)
                        .requesterId(senderId)
                        .requesterUsername(senderUsername)
                        .requesterName(senderName)
                        .requesterAvatarUrl(senderAvatar)
                        .sourceReelUrl(reel.getSourceUrl())
                        .sourceReelTitle(sourceReelTitle)
                        .linkStatus(cleanUrl == null ? "MISSING" : "UNKNOWN")
                        .collectionTag(collectionTag)
                        .build();

                itemRepository.save(item);
            } catch (Exception e) {
                log.warn("Failed to persist knowledge item {}: {}", dto.getTitle(), e.getMessage());
            }
        }
        refreshConflicts();
        log.info("Saved {} normalized knowledge items for reel={}", result.getExtractedItems().size(), reel.getId());
    }

    @Transactional(readOnly = true)
    public Page<ExtractedKnowledgeItemDto> search(String query, String category, String subCategory, Pageable pageable) {
        return search(query, category, subCategory, null, null, pageable);
    }

    @Transactional(readOnly = true)
    public Page<ExtractedKnowledgeItemDto> search(
            String query,
            String category,
            String subCategory,
            String collection,
            String linkStatus,
            Pageable pageable) {
        String cleanQuery = cleanFilter(query);
        String cleanCategory = cleanFilter(category);
        String cleanSubCategory = cleanFilter(subCategory);
        String cleanCollection = cleanFilter(collection);
        String cleanLinkStatus = cleanFilter(linkStatus);

        return itemRepository.search(cleanQuery, cleanCategory, cleanSubCategory, cleanCollection, cleanLinkStatus, pageable)
                .map(this::toDto);
    }

    @Transactional(readOnly = true)
    public List<CategoryCountDto> getCategoriesHierarchy() {
        List<Object[]> categoryCounts = itemRepository.countByCategory();
        List<Object[]> subCounts = itemRepository.countByCategoryAndSubCategory();

        Map<String, List<CategoryCountDto.SubCategoryCountDto>> subMap = new HashMap<>();
        for (Object[] row : subCounts) {
            String cat = (String) row[0];
            String sub = (String) row[1];
            long count = ((Number) row[2]).longValue();
            subMap.computeIfAbsent(cat, k -> new ArrayList<>())
                    .add(CategoryCountDto.SubCategoryCountDto.builder()
                            .name(sub)
                            .count(count)
                            .build());
        }

        List<CategoryCountDto> result = new ArrayList<>();
        for (Object[] row : categoryCounts) {
            String cat = (String) row[0];
            long count = ((Number) row[1]).longValue();
            result.add(CategoryCountDto.builder()
                    .name(cat)
                    .count(count)
                    .subCategories(subMap.getOrDefault(cat, Collections.emptyList()))
                    .build());
        }

        return result;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getStats() {
        Map<String, Long> collections = new LinkedHashMap<>();
        collections.put(COLLECTION_ACTIONABLE, 0L);
        collections.put(COLLECTION_TOOLS, 0L);
        collections.put(COLLECTION_PROMPTS, 0L);
        collections.put(COLLECTION_JOBS, 0L);
        collections.put(COLLECTION_GENERAL, 0L);

        long total = 0;
        for (Object[] row : itemRepository.countByCollectionTag()) {
            String tag = row[0] != null ? row[0].toString() : COLLECTION_GENERAL;
            long count = ((Number) row[1]).longValue();
            collections.put(tag, count);
            total += count;
        }

        Map<String, Long> links = new LinkedHashMap<>();
        for (Object[] row : itemRepository.countByLinkStatus()) {
            String status = row[0] != null ? row[0].toString() : "UNKNOWN";
            links.put(status, ((Number) row[1]).longValue());
        }

        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("total", total);
        stats.put("liveLinks", links.getOrDefault("LIVE", 0L) + links.getOrDefault("REDIRECT", 0L));
        stats.put("restrictedLinks", links.getOrDefault("RESTRICTED", 0L));
        stats.put("deadLinks", links.getOrDefault("DEAD", 0L));
        stats.put("missingLinks", links.getOrDefault("MISSING", 0L));
        stats.put("uncheckedLinks", links.getOrDefault("UNKNOWN", 0L));
        stats.put("conflictsCount", itemRepository.countWithConflicts());
        stats.put("collections", collections);
        return stats;
    }

    /**
     * Cleans/normalizes every existing knowledge item into the canonical taxonomy,
     * repairs known brand spelling drifts, computes Smart Collections, flags missing URLs,
     * and detects cross-Reel claim/pricing conflicts.
     */
    @Transactional
    public Map<String, Object> normalizeExistingItems() {
        List<ExtractedKnowledgeItem> all = itemRepository.findAll();
        int updated = 0;
        int categoriesChanged = 0;
        int missingLinks = 0;

        for (ExtractedKnowledgeItem item : all) {
            boolean changed = false;

            String newTitle = normalizeTitle(item.getTitle());
            if (!Objects.equals(newTitle, item.getTitle())) {
                item.setTitle(newTitle);
                changed = true;
            }

            String newSummary = normalizeInlineText(item.getSummary());
            if (!Objects.equals(newSummary, item.getSummary())) {
                item.setSummary(newSummary);
                changed = true;
            }

            String newKeyData = normalizeInlineText(item.getKeyData());
            if (!Objects.equals(newKeyData, item.getKeyData())) {
                item.setKeyData(newKeyData);
                changed = true;
            }

            String newCategory = normalizeCategory(item.getCategory(), newTitle, newSummary);
            if (!Objects.equals(newCategory, item.getCategory())) {
                item.setCategory(newCategory);
                categoriesChanged++;
                changed = true;
            }

            String newSub = normalizeSubCategory(item.getSubCategory());
            if (!Objects.equals(newSub, item.getSubCategory())) {
                item.setSubCategory(newSub);
                changed = true;
            }

            String newReelTitle = normalizeInlineText(item.getSourceReelTitle());
            if (!Objects.equals(newReelTitle, item.getSourceReelTitle())) {
                item.setSourceReelTitle(newReelTitle);
                changed = true;
            }

            List<String> tags = parseJsonList(item.getTags());
            String newCollection = classifyCollection(newCategory, newTitle, newSummary, newKeyData, tags);
            if (!Objects.equals(newCollection, item.getCollectionTag())) {
                item.setCollectionTag(newCollection);
                changed = true;
            }

            if (item.getUrl() == null || item.getUrl().isBlank()) {
                missingLinks++;
                if (!"MISSING".equals(item.getLinkStatus())) {
                    item.setLinkStatus("MISSING");
                    changed = true;
                }
            } else if (item.getLinkStatus() == null || item.getLinkStatus().isBlank()) {
                item.setLinkStatus("UNKNOWN");
                changed = true;
            }

            if (changed) {
                updated++;
            }
        }

        int conflictsFound = applyConflicts(all);
        itemRepository.saveAll(all);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("totalItems", all.size());
        result.put("updatedCount", updated);
        result.put("categoriesChanged", categoriesChanged);
        result.put("conflictsFound", conflictsFound);
        result.put("missingLinks", missingLinks);
        return result;
    }

    @Transactional
    public int refreshConflicts() {
        List<ExtractedKnowledgeItem> all = itemRepository.findAll();
        int conflicts = applyConflicts(all);
        itemRepository.saveAll(all);
        return conflicts;
    }

    private int applyConflicts(List<ExtractedKnowledgeItem> all) {
        Map<String, List<ExtractedKnowledgeItem>> byEntity = new HashMap<>();
        for (ExtractedKnowledgeItem item : all) {
            if (item.getTitle() == null || item.getTitle().isBlank()) continue;
            String key = item.getTitle().trim().toLowerCase(Locale.ROOT);
            byEntity.computeIfAbsent(key, k -> new ArrayList<>()).add(item);
        }

        int conflictsCount = 0;
        for (List<ExtractedKnowledgeItem> group : byEntity.values()) {
            String note = detectConflictNote(group);
            for (ExtractedKnowledgeItem item : group) {
                item.setConflictNote(note);
            }
            if (note != null) {
                conflictsCount++;
            }
        }
        return conflictsCount;
    }

    /**
     * Detects conflicting pricing/access claims for the same entity across multiple Reels.
     */
    public static String detectConflictNote(List<ExtractedKnowledgeItem> group) {
        if (group == null || group.size() < 2) {
            return null;
        }
        Set<UUID> distinctReels = new HashSet<>();
        boolean hasFree = false;
        boolean hasPaid = false;
        String freeSample = null;
        String paidSample = null;
        Set<String> prices = new LinkedHashSet<>();

        for (ExtractedKnowledgeItem item : group) {
            if (item.getReel() != null && item.getReel().getId() != null) {
                distinctReels.add(item.getReel().getId());
            }
            String text = ((item.getSummary() != null ? item.getSummary() : "") + " " +
                    (item.getKeyData() != null ? item.getKeyData() : "")).trim();
            if (text.isEmpty()) continue;

            Matcher freeM = FREE_PATTERN.matcher(text);
            if (freeM.find()) {
                hasFree = true;
                if (freeSample == null) freeSample = freeM.group(1);
            }

            Matcher paidM = PAID_PATTERN.matcher(text);
            if (paidM.find()) {
                hasPaid = true;
                if (paidSample == null) paidSample = paidM.group(1);
            }

            Matcher priceM = PRICE_TOKEN_PATTERN.matcher(text);
            while (priceM.find()) {
                prices.add(priceM.group(0).trim().replaceAll("\\s+", ""));
            }
        }

        if (distinctReels.size() < 2) {
            return null;
        }
        if (hasFree && hasPaid) {
            return String.format("Conflicting claims across %d Reels: one mentions \"%s\" while another mentions \"%s\".",
                    distinctReels.size(), freeSample, paidSample);
        }
        if (prices.size() >= 2) {
            return String.format("Different pricing mentioned across %d Reels: %s.",
                    distinctReels.size(), String.join(" vs ", prices));
        }
        return null;
    }

    @Transactional
    public UserReminder createReminderForItem(UUID itemId, Instant remindAt, Instant deadlineAt, String customTitle) {
        ExtractedKnowledgeItem item = itemRepository.findById(itemId)
                .orElseThrow(() -> new IllegalArgumentException("Knowledge item not found."));
        if (item.getRequesterId() == null || item.getRequesterId().isBlank()) {
            throw new IllegalArgumentException("No Instagram requester is linked to this item. Ask the user to DM the bot first.");
        }
        if (remindAt == null) {
            throw new IllegalArgumentException("Reminder date/time is required.");
        }
        String title = (customTitle != null && !customTitle.isBlank())
                ? customTitle.trim()
                : "Follow up: " + item.getTitle();
        String actionUrl = (item.getUrl() != null && !item.getUrl().isBlank())
                ? item.getUrl().trim()
                : item.getSourceReelUrl();

        UserReminder reminder = UserReminder.builder()
                .igsid(item.getRequesterId())
                .instagramUsername(item.getRequesterUsername())
                .reel(item.getReel())
                .title(title)
                .description(item.getKeyData() != null && !item.getKeyData().isBlank() ? item.getKeyData() : item.getSummary())
                .actionUrl(actionUrl)
                .deadlineAt(deadlineAt)
                .remindAt(remindAt)
                .status("PENDING")
                .source("KNOWLEDGE_HUB")
                .build();

        return reminderRepository.save(reminder);
    }

    @Transactional
    public int backfillFromSummaries() {
        List<Reel> reels = reelRepository.findAll();
        int created = 0;

        for (Reel reel : reels) {
            List<ExtractedKnowledgeItem> existing = itemRepository.findByReelId(reel.getId());
            if (!existing.isEmpty()) continue;

            Optional<ReelSummary> summaryOpt = summaryRepository.findByReelId(reel.getId());
            if (summaryOpt.isEmpty()) continue;

            ReelSummary summary = summaryOpt.get();
            List<String> keyPoints = parseJsonList(summary.getKeyPoints());
            List<String> tools = parseJsonList(summary.getToolsOrProducts());
            List<String> topics = parseJsonList(summary.getTopics());

            String senderId = null;
            String senderUsername = null;
            String senderName = null;
            String senderAvatar = null;
            List<ReelRequest> reqs = requestRepository.findByReelId(reel.getId());
            if (!reqs.isEmpty()) {
                senderId = reqs.get(0).getInstagramSenderId();
                if (senderId != null) {
                    Optional<InstagramUserProfile> profile = userProfileService.getProfile(senderId);
                    if (profile.isPresent()) {
                        senderUsername = profile.get().getUsername();
                        senderName = profile.get().getName();
                        senderAvatar = profile.get().getProfilePic();
                    }
                }
            }

            String sourceTitle = summary.getTitle() != null && !summary.getTitle().isBlank()
                    ? normalizeInlineText(summary.getTitle()) : "Reel Insight";
            String cleanSummary = normalizeInlineText(summary.getSummary());

            if (!tools.isEmpty()) {
                for (String tool : tools) {
                    String cleanTitle = normalizeTitle(tool);
                    String cleanKeyData = !keyPoints.isEmpty() ? normalizeInlineText(keyPoints.get(0)) : null;
                    String cleanCat = normalizeCategory("Tools", cleanTitle, cleanSummary);
                    ExtractedKnowledgeItem item = ExtractedKnowledgeItem.builder()
                            .reel(reel)
                            .title(cleanTitle)
                            .category(cleanCat)
                            .subCategory("AI & Automation")
                            .summary(cleanSummary)
                            .keyData(cleanKeyData)
                            .requesterId(senderId)
                            .requesterUsername(senderUsername)
                            .requesterName(senderName)
                            .requesterAvatarUrl(senderAvatar)
                            .sourceReelUrl(reel.getSourceUrl())
                            .sourceReelTitle(sourceTitle)
                            .linkStatus("MISSING")
                            .collectionTag(classifyCollection(cleanCat, cleanTitle, cleanSummary, cleanKeyData, topics))
                            .build();
                    itemRepository.save(item);
                    created++;
                }
            } else {
                String cleanKeyData = !keyPoints.isEmpty() ? normalizeInlineText(String.join("; ", keyPoints)) : null;
                String cleanCat = normalizeCategory("Resources", sourceTitle, cleanSummary);
                ExtractedKnowledgeItem item = ExtractedKnowledgeItem.builder()
                        .reel(reel)
                        .title(sourceTitle)
                        .category(cleanCat)
                        .subCategory(!topics.isEmpty() ? normalizeSubCategory(topics.get(0)) : "General")
                        .summary(cleanSummary)
                        .keyData(cleanKeyData)
                        .requesterId(senderId)
                        .requesterUsername(senderUsername)
                        .requesterName(senderName)
                        .requesterAvatarUrl(senderAvatar)
                        .sourceReelUrl(reel.getSourceUrl())
                        .sourceReelTitle(sourceTitle)
                        .linkStatus("MISSING")
                        .collectionTag(classifyCollection(cleanCat, sourceTitle, cleanSummary, cleanKeyData, topics))
                        .build();
                itemRepository.save(item);
                created++;
            }
        }
        refreshConflicts();
        return created;
    }

    public static String normalizeCategory(String rawCategory, String title, String summary) {
        String raw = rawCategory != null ? rawCategory.trim().toLowerCase(Locale.ROOT) : "";
        String context = ((title != null ? title : "") + " " + (summary != null ? summary : "")).toLowerCase(Locale.ROOT);

        if (raw.contains("github") || raw.contains("repo") || raw.contains("open source") || raw.contains("opensource")) {
            return "GitHub Repos";
        }
        if (raw.contains("prompt") || raw.contains("workflow") || raw.contains("template")) {
            return "Prompts & Workflows";
        }
        if (raw.contains("job") || raw.contains("career") || raw.contains("hiring") || raw.contains("intern") || raw.contains("remote role")) {
            return "Jobs & Careers";
        }
        if (raw.contains("design") || raw.matches(".*\\bui\\b.*") || raw.matches(".*\\bux\\b.*") || raw.contains("pattern") || raw.contains("principle")) {
            return "Design & UX";
        }
        if (raw.contains("model") || raw.matches(".*\\bllm\\b.*") || raw.contains("foundation")) {
            return "AI Models";
        }
        if (raw.contains("people") || raw.contains("compan") || raw.contains("person") || raw.contains("creator") || raw.matches(".*\\borg(anization)?s?\\b.*") || raw.contains("startup")) {
            return "Companies";
        }
        if (raw.contains("skill") || raw.contains("guide") || raw.contains("tutorial") || raw.contains("learn") || raw.contains("course") || raw.contains("education")) {
            return "Guides & Skills";
        }
        if (raw.contains("tool") || raw.contains("product") || raw.contains("software") || raw.matches(".*\\bapps?\\b.*") || raw.contains("platform") || raw.contains("automation") || raw.contains("extension")) {
            return "Tools";
        }
        if (raw.contains("resource") || raw.contains("insight") || raw.contains("project") || raw.contains("idea") || raw.contains("finance") || raw.contains("business")) {
            // Re-route obvious jobs or prompts hiding under generic categories
            if (context.contains("hiring") || context.contains("apply") || context.contains("internship")) {
                return "Jobs & Careers";
            }
            if (context.contains("prompt")) {
                return "Prompts & Workflows";
            }
            return "Resources";
        }
        // Fallback heuristic from context
        if (context.contains("github.com") || context.contains("repository")) return "GitHub Repos";
        if (context.contains("hiring") || context.contains("job") || context.contains("internship")) return "Jobs & Careers";
        if (context.contains("prompt")) return "Prompts & Workflows";
        if (context.contains("ui/ux") || context.contains("figma")) return "Design & UX";
        return "Resources";
    }

    public static String normalizeSubCategory(String raw) {
        if (raw == null || raw.isBlank()) return "General";
        String cleaned = normalizeInlineText(raw).trim();
        return cleaned.isEmpty() ? "General" : cleaned;
    }

    public static String normalizeTitle(String raw) {
        if (raw == null) return "Key Resource";
        String text = normalizeInlineText(raw).trim().replaceAll("\\s+", " ");
        return text.isEmpty() ? "Key Resource" : text;
    }

    public static String normalizeInlineText(String raw) {
        if (raw == null) return null;
        String s = raw;
        for (Map.Entry<String, String> entry : BRAND_REPLACEMENTS.entrySet()) {
            s = s.replace(entry.getKey(), entry.getValue());
        }
        s = CHAT_GPT_PATTERN.matcher(s).replaceAll("ChatGPT");
        s = OPEN_AI_PATTERN.matcher(s).replaceAll("OpenAI");
        s = ELEVEN_LABS_PATTERN.matcher(s).replaceAll("ElevenLabs");
        s = MID_JOURNEY_PATTERN.matcher(s).replaceAll("Midjourney");
        s = GIT_HUB_PATTERN.matcher(s).replaceAll("GitHub");
        s = N8N_DRIFT_PATTERN.matcher(s).replaceAll("n8n");
        Matcher seedanceM = SEEDANCE_DRIFT_PATTERN.matcher(s);
        if (seedanceM.find()) {
            String ver = seedanceM.group(1);
            s = seedanceM.replaceAll(ver != null ? "Seedance " + ver : "Seedance");
        }
        return s.trim();
    }

    public static String classifyCollection(
            String category,
            String title,
            String summary,
            String keyData,
            List<String> tags) {
        String cat = category != null ? category : "";
        String combined = ((title != null ? title : "") + " " +
                (summary != null ? summary : "") + " " +
                (keyData != null ? keyData : "") + " " +
                (tags != null ? String.join(" ", tags) : "")).toLowerCase(Locale.ROOT);

        if (cat.equalsIgnoreCase("Jobs & Careers")
                || combined.contains("hiring")
                || combined.contains("apply ")
                || combined.contains("internship")
                || combined.contains("remote job")
                || combined.contains("vacancy")
                || combined.contains("lpa")
                || combined.contains("salary")) {
            return COLLECTION_JOBS;
        }
        if (cat.equalsIgnoreCase("Prompts & Workflows")
                || combined.contains("prompt")
                || combined.contains("system prompt")
                || combined.contains("copy-paste")
                || combined.contains("copy paste")
                || combined.contains("workflow")) {
            return COLLECTION_PROMPTS;
        }
        if (combined.contains("deadline")
                || combined.contains("last date")
                || combined.contains("apply by")
                || combined.contains("expires")
                || combined.contains("limited time")
                || combined.contains("this week")
                || combined.contains("hackathon")
                || combined.contains("bootcamp")
                || combined.contains("register")
                || combined.contains("cohort")
                || combined.contains("free trial")
                || combined.contains("deal")) {
            return COLLECTION_ACTIONABLE;
        }
        if (cat.equalsIgnoreCase("Tools")
                || cat.equalsIgnoreCase("GitHub Repos")
                || cat.equalsIgnoreCase("AI Models")) {
            return COLLECTION_TOOLS;
        }
        return COLLECTION_GENERAL;
    }

    private String cleanFilter(String value) {
        if (value == null || value.isBlank() || value.equalsIgnoreCase("all")) {
            return null;
        }
        return value.trim();
    }

    private List<String> parseJsonList(String json) {
        if (json == null || json.isBlank()) return Collections.emptyList();
        try {
            return objectMapper.readValue(json, new TypeReference<List<String>>() {});
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }

    private ExtractedKnowledgeItemDto toDto(ExtractedKnowledgeItem item) {
        List<String> tags = Collections.emptyList();
        if (item.getTags() != null && !item.getTags().isBlank()) {
            try {
                tags = objectMapper.readValue(item.getTags(), new TypeReference<List<String>>() {});
            } catch (Exception ignored) {}
        }

        return ExtractedKnowledgeItemDto.builder()
                .id(item.getId())
                .reelId(item.getReel().getId())
                .title(item.getTitle())
                .category(item.getCategory())
                .subCategory(item.getSubCategory())
                .summary(item.getSummary())
                .keyData(item.getKeyData())
                .url(item.getUrl())
                .tags(tags)
                .requesterId(item.getRequesterId())
                .requesterUsername(item.getRequesterUsername())
                .requesterName(item.getRequesterName())
                .requesterAvatarUrl(item.getRequesterAvatarUrl())
                .sourceReelUrl(item.getSourceReelUrl())
                .sourceReelTitle(item.getSourceReelTitle())
                .linkStatus(item.getLinkStatus() != null ? item.getLinkStatus() : "UNKNOWN")
                .linkHttpCode(item.getLinkHttpCode())
                .lastVerifiedAt(item.getLastVerifiedAt())
                .collectionTag(item.getCollectionTag() != null ? item.getCollectionTag() : COLLECTION_GENERAL)
                .conflictNote(item.getConflictNote())
                .createdAt(item.getCreatedAt())
                .build();
    }
}
