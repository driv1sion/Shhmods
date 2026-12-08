package com.shhmods.engine.coordination;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Unit tests for CoordinationEngine — covers signal computation,
 * trigram similarity, false-positive detection, and graceful fallback.
 */
@ExtendWith(MockitoExtension.class)
public class CoordinationEngineTest {

    @Mock
    private JdbcTemplate jdbcTemplate;

    private CoordinationEngine engine;

    @BeforeEach
    void setUp() {
        engine = new CoordinationEngine(jdbcTemplate, new ObjectMapper());
    }

    // ── Trigram Jaccard Similarity ─────────────────────────────────────────────────

    @Test
    void testTrigramJaccard_IdenticalStrings() {
        double sim = CoordinationEngine.trigramJaccard("hello world", "hello world");
        assertEquals(1.0, sim, 0.001, "Identical strings should have similarity 1.0");
    }

    @Test
    void testTrigramJaccard_CompletelyDifferent() {
        double sim = CoordinationEngine.trigramJaccard("aaabbbccc", "xxxyyzzz");
        assertEquals(0.0, sim, 0.001, "Completely different strings should have similarity 0.0");
    }

    @Test
    void testTrigramJaccard_ParaphrasedMessages() {
        // These simulate paraphrased spam that evades hash-exact matching
        String msg1 = "buy cheap pills online now limited offer";
        String msg2 = "get cheap pills online today special deal";
        double sim = CoordinationEngine.trigramJaccard(msg1, msg2);
        assertTrue(sim > 0.30, "Paraphrased messages should have non-trivial similarity. Got: " + sim);
    }

    @Test
    void testTrigramJaccard_ShortStrings() {
        // Edge cases: short strings
        double sim = CoordinationEngine.trigramJaccard("ab", "ab");
        // "ab".length() < 3 -> falls back to full string comparison
        assertEquals(1.0, sim, 0.001);

        double simDiff = CoordinationEngine.trigramJaccard("ab", "cd");
        assertEquals(0.0, simDiff, 0.001);
    }

    @Test
    void testTrigramJaccard_EmptyStrings() {
        double sim = CoordinationEngine.trigramJaccard("", "");
        assertEquals(1.0, sim, 0.001, "Both empty should return 1.0");

        double simOneEmpty = CoordinationEngine.trigramJaccard("hello", "");
        assertEquals(0.0, simOneEmpty, 0.001, "One empty string should return 0.0");
    }

    // ── Max Semantic Similarity ───────────────────────────────────────────────────

    @Test
    void testComputeMaxSemanticSimilarity_DetectsParaphrasedCoordination() {
        List<String> messages = List.of(
            "click here for free iphone now limited time",
            "click for free iphone offer limited slots",
            "completely unrelated comment about weather today"
        );
        double maxSim = CoordinationEngine.computeMaxSemanticSimilarity(messages);
        assertTrue(maxSim > 0.40, "Paraphrased coordination messages should score > 0.40. Got: " + maxSim);
    }

    @Test
    void testComputeMaxSemanticSimilarity_LegitimateDiscussion() {
        List<String> messages = List.of(
            "great game today the defence was incredible",
            "i think the goalkeeper made some key saves",
            "the attacking play was beautiful to watch tonight"
        );
        double maxSim = CoordinationEngine.computeMaxSemanticSimilarity(messages);
        // Legitimate discussion should have lower semantic similarity
        assertTrue(maxSim < 0.60, "Legitimate diverse messages should have lower similarity. Got: " + maxSim);
    }

    @Test
    void testComputeMaxSemanticSimilarity_SingleMessage() {
        double maxSim = CoordinationEngine.computeMaxSemanticSimilarity(List.of("only one message"));
        assertEquals(0.0, maxSim, "Single message should return 0.0 (no pair to compare)");
    }

    @Test
    void testComputeMaxSemanticSimilarity_NullOrEmpty() {
        assertEquals(0.0, CoordinationEngine.computeMaxSemanticSimilarity(null));
        assertEquals(0.0, CoordinationEngine.computeMaxSemanticSimilarity(List.of()));
    }

    // ── CoordinationIncident Builder ──────────────────────────────────────────────

    @Test
    void testCoordinationIncident_BuilderSetsFields() {
        CoordinationIncident incident = CoordinationIncident.builder("tenant1")
            .burstWindowSeconds(60)
            .distinctActors(18)
            .targetConcentration(0.85)
            .maxSemanticSimilarity(0.72)
            .cohortOverlapRatio(0.40)
            .compositeScore(0.78)
            .inferredRiskLabel("SUSPECTED_COORDINATED_HARASSMENT")
            .recommendedAction("QUEUE_REVIEW")
            .falsePositiveCandidate(false)
            .actorSample(List.of(1L, 2L, 3L))
            .build();

        assertEquals("tenant1", incident.getTenantId());
        assertEquals(18, incident.getDistinctActors());
        assertEquals(0.85, incident.getTargetConcentration(), 0.001);
        assertEquals("SUSPECTED_COORDINATED_HARASSMENT", incident.getInferredRiskLabel());
        assertFalse(incident.isFalsePositiveCandidate());
        assertNotNull(incident.getDetectedAt());
        assertNotNull(incident.getExpiresAt());
        // TTL should be ~30 minutes
        assertTrue(incident.getExpiresAt().isAfter(incident.getDetectedAt()));
    }

    // ── CoordinationScore ─────────────────────────────────────────────────────────

    @Test
    void testCoordinationScore_ElevatedRiskDetected() {
        CoordinationScore score = CoordinationScore.of(
            0.80, true, 45L, 7L, Instant.now(), "inc-1", "SUSPECTED_BOT_RING");

        assertTrue(score.isElevatedRisk());
        assertTrue(score.isFresh());
        assertFalse(score.isDefaultFallback());
        assertEquals("SUSPECTED_BOT_RING", score.getRiskLabel());
    }

    @Test
    void testCoordinationScore_SafeDefault() {
        CoordinationScore score = CoordinationScore.safeDefault(0L);

        assertFalse(score.isElevatedRisk());
        assertFalse(score.isFresh());
        assertTrue(score.isDefaultFallback());
        assertEquals(0.0, score.getRiskScore());
    }

    @Test
    void testCoordinationScore_NotInClusterIsNotElevated() {
        CoordinationScore score = CoordinationScore.of(
            0.90, false, 30L, 2L, Instant.now(), null, null);
        // High score but not in cluster → not elevated (requires both conditions)
        assertFalse(score.isElevatedRisk());
    }

    @Test
    void testCoordinationScore_StaleFreshnessIsNotFresh() {
        CoordinationScore staleScore = CoordinationScore.of(
            0.70, true, 700L, 1L, Instant.now().minusSeconds(700), "inc-stale", "LABEL");
        assertFalse(staleScore.isFresh(), "Score older than 600s should not be considered fresh");
    }

    // ── getScore() graceful fallback ───────────────────────────────────────────────

    @Test
    void testGetScore_FallsBackGracefullyOnDbError() {
        when(jdbcTemplate.queryForList(contains("coordination_snapshot_meta"), any(Object.class)))
            .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("DB down"));

        CoordinationScore score = engine.getScore(42L, "GLOBAL");

        assertNotNull(score);
        assertTrue(score.isDefaultFallback(), "Should return safe default when DB is unavailable");
        assertEquals(0.0, score.getRiskScore());
    }

    @Test
    void testGetScore_ReturnsNoRiskWhenNoIncidents() {
        // Snapshot meta is available but no incidents for this user
        Timestamp now = Timestamp.from(Instant.now());
        when(jdbcTemplate.queryForList(contains("coordination_snapshot_meta"), any(Object.class)))
            .thenReturn(List.of(Map.of("last_computed_at", now, "snapshot_version", 5L)));
        when(jdbcTemplate.queryForList(contains("coordination_incident"), any(Object.class), any(Object.class), any(Object.class)))
            .thenReturn(List.of());

        CoordinationScore score = engine.getScore(99L, "GLOBAL");

        assertNotNull(score);
        assertFalse(score.isDefaultFallback());
        assertFalse(score.isInActiveCluster());
        assertEquals(0.0, score.getRiskScore());
    }

    @Test
    void testGetScore_ReturnsHighRiskWhenIncidentFound() {
        Timestamp now = Timestamp.from(Instant.now());
        when(jdbcTemplate.queryForList(contains("coordination_snapshot_meta"), any(Object.class)))
            .thenReturn(List.of(Map.of("last_computed_at", now, "snapshot_version", 10L)));
        when(jdbcTemplate.queryForList(contains("coordination_incident"), any(Object.class), any(Object.class), any(Object.class)))
            .thenReturn(List.of(Map.of(
                "incident_id", "uuid-inc-1",
                "composite_score", 0.82,
                "inferred_risk_label", "SUSPECTED_SPAM_RING",
                "target_user_id", 55L,
                "actor_sample", "[99]",
                "is_false_positive_candidate", false
            )));

        CoordinationScore score = engine.getScore(99L, "GLOBAL");

        assertNotNull(score);
        assertTrue(score.isInActiveCluster());
        assertEquals(0.82, score.getRiskScore(), 0.001);
        assertEquals("uuid-inc-1", score.getActiveIncidentId());
        assertEquals("SUSPECTED_SPAM_RING", score.getRiskLabel());
    }

    // ── runAnalysis() Async Path ──────────────────────────────────────────────────

    @Test
    void testRunAnalysis_IteratesTenantsAndUpdateSnapshotMeta() {
        when(jdbcTemplate.queryForList(eq("SELECT DISTINCT tenant_id FROM tenant_config"), eq(String.class)))
            .thenReturn(List.of("tenant_a", "tenant_b"));

        // For tenant_a, burst query returns empty list
        when(jdbcTemplate.queryForList(contains("WITH recent_content"), eq("tenant_a"), anyInt()))
            .thenReturn(List.of());
        // For tenant_a, targeted-burst query returns empty list
        when(jdbcTemplate.queryForList(contains("target_external_user_id"), eq("tenant_a"), anyInt()))
            .thenReturn(List.of());
        // For tenant_b, burst query returns empty list
        when(jdbcTemplate.queryForList(contains("WITH recent_content"), eq("tenant_b"), anyInt()))
            .thenReturn(List.of());
        // For tenant_b, targeted-burst query returns empty list
        when(jdbcTemplate.queryForList(contains("target_external_user_id"), eq("tenant_b"), anyInt()))
            .thenReturn(List.of());

        assertDoesNotThrow(() -> engine.runAnalysis());

        // Verify snapshot meta updated for both tenants
        verify(jdbcTemplate, times(1)).update(contains("INSERT INTO coordination_snapshot_meta"), eq("tenant_a"), eq(0));
        verify(jdbcTemplate, times(1)).update(contains("INSERT INTO coordination_snapshot_meta"), eq("tenant_b"), eq(0));
    }

    @Test
    void testRunAnalysis_GracefulDegradationOnTenantFailure() {
        when(jdbcTemplate.queryForList(eq("SELECT DISTINCT tenant_id FROM tenant_config"), eq(String.class)))
            .thenReturn(List.of("failing_tenant", "healthy_tenant"));

        // failing_tenant throws exception
        when(jdbcTemplate.queryForList(contains("WITH recent_content"), eq("failing_tenant"), anyInt()))
            .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("DB connection dropped"));

        // healthy_tenant succeeds
        when(jdbcTemplate.queryForList(contains("WITH recent_content"), eq("healthy_tenant"), anyInt()))
            .thenReturn(List.of());

        assertDoesNotThrow(() -> engine.runAnalysis());

        // healthy_tenant should still update its snapshot meta
        verify(jdbcTemplate, times(1)).update(contains("INSERT INTO coordination_snapshot_meta"), eq("healthy_tenant"), eq(0));
    }
}
