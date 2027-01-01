package com.example.instagramreelai.service;

import com.example.instagramreelai.entity.ExtractedKnowledgeItem;
import com.example.instagramreelai.entity.Reel;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class KnowledgeIntelligenceTest {

    @Test
    void normalizesFragmentedCategoriesIntoCanonicalTaxonomy() {
        assertEquals("Companies", KnowledgeService.normalizeCategory("PeopleOrCompanies", "OpenAI", "AI lab"));
        assertEquals("Companies", KnowledgeService.normalizeCategory("People", "Sam Altman", "CEO"));
        assertEquals("Tools", KnowledgeService.normalizeCategory("Products", "OpusClip", "Video clipping app"));
        assertEquals("Design & UX", KnowledgeService.normalizeCategory("Design Patterns", "Bento Grid", "Layout"));
        assertEquals("Design & UX", KnowledgeService.normalizeCategory("Design Principles", "Contrast", "Accessibility"));
        assertEquals("GitHub Repos", KnowledgeService.normalizeCategory("GitHub Repositories", "AutoGPT", "Agent repo"));
        assertEquals("Jobs & Careers", KnowledgeService.normalizeCategory("Jobs", "Remote Engineer", "Hiring now"));
        assertEquals("Prompts & Workflows", KnowledgeService.normalizeCategory("Workflow", "Lead Gen", "Prompt flow"));
        assertEquals("Guides & Skills", KnowledgeService.normalizeCategory("Skills & Guides", "React 19", "Tutorial"));
    }

    @Test
    void normalizesBrandSpellingsAndDevanagariDrift() {
        assertEquals("Use Gemini and ChatGPT daily", KnowledgeService.normalizeInlineText("Use जैमिनाई and Chat GPT daily"));
        assertEquals("Seedance 2.5", KnowledgeService.normalizeTitle("Sedans 2.5"));
        assertEquals("ElevenLabs", KnowledgeService.normalizeTitle("Eleven Labs"));
        assertEquals("GitHub", KnowledgeService.normalizeTitle("Git Hub"));
        assertEquals("n8n", KnowledgeService.normalizeTitle("n 8 n"));
    }

    @Test
    void classifiesSmartCollectionsAccurately() {
        assertEquals(KnowledgeService.COLLECTION_JOBS,
                KnowledgeService.classifyCollection("Jobs & Careers", "Remote Dev", "Hiring 5 engineers", "$40/hr", List.of("remote")));
        assertEquals(KnowledgeService.COLLECTION_PROMPTS,
                KnowledgeService.classifyCollection("Resources", "Viral Script", "Copy-paste system prompt", "Act as...", List.of()));
        assertEquals(KnowledgeService.COLLECTION_ACTIONABLE,
                KnowledgeService.classifyCollection("Tools", "Cloud Deal", "Claim credit before deadline", "15L deal expires Friday", List.of()));
        assertEquals(KnowledgeService.COLLECTION_TOOLS,
                KnowledgeService.classifyCollection("Tools", "OpusClip", "Clips videos", "Fast edits", List.of("video")));
    }

    @Test
    void detectsFreeVsPaidConflictAcrossDifferentReels() {
        Reel reelA = Reel.builder().id(UUID.randomUUID()).build();
        Reel reelB = Reel.builder().id(UUID.randomUUID()).build();

        ExtractedKnowledgeItem itemA = ExtractedKnowledgeItem.builder()
                .reel(reelA)
                .title("Kling AI")
                .summary("Generates cinematic video on the free tier.")
                .build();
        ExtractedKnowledgeItem itemB = ExtractedKnowledgeItem.builder()
                .reel(reelB)
                .title("Kling AI")
                .summary("Requires paid subscription at $20/mo.")
                .build();

        String conflict = KnowledgeService.detectConflictNote(List.of(itemA, itemB));
        assertNotNull(conflict);
        assertTrue(conflict.contains("Conflicting claims"));
        assertTrue(conflict.contains("2 Reels"));
    }

    @Test
    void rejectsConflictWhenOnlyOneReelMentioned() {
        Reel reelA = Reel.builder().id(UUID.randomUUID()).build();
        ExtractedKnowledgeItem itemA = ExtractedKnowledgeItem.builder()
                .reel(reelA)
                .title("Runway")
                .summary("Free tier available, pro plan $15/mo.")
                .build();
        ExtractedKnowledgeItem itemB = ExtractedKnowledgeItem.builder()
                .reel(reelA)
                .title("Runway")
                .summary("Pro plan costs $35/mo.")
                .build();

        assertNull(KnowledgeService.detectConflictNote(List.of(itemA, itemB)));
    }

    @Test
    void detectsDifferentPricingAcrossReels() {
        Reel reelA = Reel.builder().id(UUID.randomUUID()).build();
        Reel reelB = Reel.builder().id(UUID.randomUUID()).build();

        ExtractedKnowledgeItem a = ExtractedKnowledgeItem.builder()
                .reel(reelA).title("Cursor").keyData("Costs $20/mo").build();
        ExtractedKnowledgeItem b = ExtractedKnowledgeItem.builder()
                .reel(reelB).title("Cursor").keyData("Team plan $40/mo").build();

        String conflict = KnowledgeService.detectConflictNote(List.of(a, b));
        assertNotNull(conflict);
        assertTrue(conflict.contains("Different pricing"));
    }

    @Test
    void blocksUnsafeInternalUrisForSsrfProtection() {
        assertFalse(KnowledgeLinkHealthService.isSafeExternalUri(URI.create("http://127.0.0.1:8080/health")));
        assertFalse(KnowledgeLinkHealthService.isSafeExternalUri(URI.create("http://localhost/admin")));
        assertFalse(KnowledgeLinkHealthService.isSafeExternalUri(URI.create("http://169.254.169.254/latest/meta-data/")));
        assertFalse(KnowledgeLinkHealthService.isSafeExternalUri(URI.create("ftp://example.com/file")));
    }
}
