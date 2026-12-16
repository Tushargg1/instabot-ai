package com.example.instagramreelai.service;

import com.example.instagramreelai.config.AppProperties;
import com.example.instagramreelai.entity.ReelSummary;
import com.example.instagramreelai.repository.AppUserRepository;
import com.example.instagramreelai.repository.ReelSummaryRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class ReelTranslationService {

    private static final String GROQ_CHAT_URL = "https://api.groq.com/openai/v1/chat/completions";
    private static final String DEFAULT_MODEL = "openai/gpt-oss-120b";

    private static final String TRANSLATE_SYSTEM_PROMPT = """
            You are a precise translator.
            Translate the provided Instagram Reel summary fields into natural, clear English.
            Preserve technical tool names, product names, software packages, URLs, handles, numbers, and proper nouns accurately.
            If any text is already in English, keep it clean and natural in English.
            Return ONLY valid JSON with exact keys:
            {
              "title": "string",
              "summary": "string",
              "keyPoints": ["string"],
              "actionItems": ["string"],
              "tools": ["string"]
            }
            """;

    private final ReelSummaryRepository summaryRepository;
    private final AppProperties appProperties;
    private final AppUserRepository userRepository;
    private final UserSettingsService userSettingsService;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    @Transactional
    public TranslatedSummary translateToEnglish(UUID reelId) {
        ReelSummary summary = summaryRepository.findByReelId(reelId)
                .orElseThrow(() -> new IllegalArgumentException("This Reel does not have a summary yet."));

        if (summary.getTitleEn() != null && !summary.getTitleEn().isBlank()
                && summary.getSummaryEn() != null && !summary.getSummaryEn().isBlank()) {
            return new TranslatedSummary(
                    summary.getTitleEn(),
                    summary.getSummaryEn(),
                    parseList(summary.getKeyPointsEn()),
                    parseList(summary.getActionItemsEn()),
                    parseList(summary.getToolsEn())
            );
        }

        String apiKey = resolveApiKey();
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException("Translation AI key is not configured on the server.");
        }

        String model = appProperties.getOpenai().getSummaryModel();
        if (model == null || model.isBlank()
                || model.equals("gpt-4o")
                || model.equals("llama-3.3-70b-versatile")) {
            model = DEFAULT_MODEL;
        }

        try {
            Map<String, Object> sourcePayload = Map.of(
                    "title", summary.getTitle() != null ? summary.getTitle() : "",
                    "summary", summary.getSummary() != null ? summary.getSummary() : "",
                    "keyPoints", parseList(summary.getKeyPoints()),
                    "actionItems", parseList(summary.getActionItems()),
                    "tools", parseList(summary.getToolsOrProducts())
            );

            Map<String, Object> requestBody = Map.of(
                    "model", model,
                    "messages", List.of(
                            Map.of("role", "system", "content", TRANSLATE_SYSTEM_PROMPT),
                            Map.of("role", "user", "content", objectMapper.writeValueAsString(sourcePayload))
                    ),
                    "temperature", 0.2,
                    "max_tokens", 1500,
                    "response_format", Map.of("type", "json_object")
            );

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(GROQ_CHAT_URL))
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(25))
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(requestBody)))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                log.warn("Groq translation failed: status={}, body={}", response.statusCode(), response.body());
                throw new IllegalStateException("Translation service is temporarily busy. Please try again.");
            }

            JsonNode root = objectMapper.readTree(response.body());
            String content = root.path("choices").path(0).path("message").path("content").asText("");
            JsonNode translated = objectMapper.readTree(content);

            String titleEn = translated.path("title").asText(summary.getTitle());
            String summaryEn = translated.path("summary").asText(summary.getSummary());
            List<String> keyPointsEn = readStringArray(translated.get("keyPoints"), parseList(summary.getKeyPoints()));
            List<String> actionItemsEn = readStringArray(translated.get("actionItems"), parseList(summary.getActionItems()));
            List<String> toolsEn = readStringArray(translated.get("tools"), parseList(summary.getToolsOrProducts()));

            summary.setTitleEn(titleEn);
            summary.setSummaryEn(summaryEn);
            summary.setKeyPointsEn(objectMapper.writeValueAsString(keyPointsEn));
            summary.setActionItemsEn(objectMapper.writeValueAsString(actionItemsEn));
            summary.setToolsEn(objectMapper.writeValueAsString(toolsEn));
            summaryRepository.save(summary);

            return new TranslatedSummary(titleEn, summaryEn, keyPointsEn, actionItemsEn, toolsEn);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Could not translate Reel summary: " + e.getMessage(), e);
        }
    }

    private String resolveApiKey() {
        String configured = appProperties.getOpenai().getApiKey();
        if (configured != null && !configured.isBlank()) {
            return configured.trim();
        }
        return userRepository.findFirstByRoleOrderByCreatedAtAsc("ADMIN")
                .flatMap(admin -> userSettingsService.getSetting(admin.getId(), UserSettingsService.OPENAI_API_KEY))
                .orElse("");
    }

    private List<String> parseList(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return objectMapper.readValue(json, new TypeReference<List<String>>() {});
        } catch (Exception e) {
            return List.of();
        }
    }

    private List<String> readStringArray(JsonNode node, List<String> fallback) {
        if (node != null && node.isArray()) {
            return objectMapper.convertValue(node, new TypeReference<List<String>>() {});
        }
        return fallback;
    }

    public record TranslatedSummary(
            String titleEn,
            String summaryEn,
            List<String> keyPointsEn,
            List<String> actionItemsEn,
            List<String> toolsEn
    ) {}
}
