package com.shhmods.engine.simulation;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for PolicySimulationService covering:
 * - Deterministic replay decision logic across all policy rules
 * - False-positive reduction and workload delta calculations
 * - Multi-page streaming of historical events
 * - Error handling and graceful failure modes
 */
@ExtendWith(MockitoExtension.class)
public class PolicySimulationServiceTest {

    @Mock
    private JdbcTemplate jdbcTemplate;

    private ObjectMapper objectMapper;
    private PolicySimulationService simulationService;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        simulationService = new PolicySimulationService(jdbcTemplate, objectMapper);
    }

    // ── Pure Replay Logic Tests ──────────────────────────────────────────────────

    @Test
    void testReplayDecision_SafeContent_ReturnsAllow() {
        PolicyConfig policy = new PolicyConfig();
        Map<String, Object> signals = Map.of(
            "spam_trust", 95.0,
            "trust_spam_confidence", 0.8,
            "burst_1m", 1,
            "duplicate_24h_count", 0,
            "coord_risk_score", 0.1,
            "coord_in_cluster", false,
            "banned_word_match", false,
            "contains_url", false,
            "onnx_toxic", false
        );

        String decision = PolicySimulationService.replayDecision(signals, policy);
        assertEquals("ALLOW", decision);
    }

    @Test
    void testReplayDecision_LowTrustWithConfidence_ReturnsBlock() {
        PolicyConfig policy = new PolicyConfig();
        policy.setMinSpamTrustToAllow(30.0);

        Map<String, Object> signals = Map.of(
            "spam_trust", 20.0,
            "trust_spam_confidence", 0.60
        );

        String decision = PolicySimulationService.replayDecision(signals, policy);
        assertEquals("BLOCK", decision);
    }

    @Test
    void testReplayDecision_LowTrustLowConfidence_DoesNotBlockOnTrust() {
        PolicyConfig policy = new PolicyConfig();
        policy.setMinSpamTrustToAllow(30.0);

        // Low confidence (e.g. brand new user) should not trigger the harsh trust block
        Map<String, Object> signals = Map.of(
            "spam_trust", 20.0,
            "trust_spam_confidence", 0.20
        );

        String decision = PolicySimulationService.replayDecision(signals, policy);
        assertEquals("ALLOW", decision);
    }

    @Test
    void testReplayDecision_BurstExceeded_ReturnsThrottle() {
        PolicyConfig policy = new PolicyConfig();
        policy.setBurstLimit(3);

        Map<String, Object> signals = Map.of(
            "spam_trust", 90.0,
            "burst_1m", 4
        );

        String decision = PolicySimulationService.replayDecision(signals, policy);
        assertEquals("THROTTLE", decision);
    }

    @Test
    void testReplayDecision_DuplicateContent_ReturnsBlock() {
        PolicyConfig policy = new PolicyConfig();

        Map<String, Object> signals = Map.of(
            "duplicate_24h_count", 2
        );

        String decision = PolicySimulationService.replayDecision(signals, policy);
        assertEquals("BLOCK", decision);
    }

    @Test
    void testReplayDecision_ElevatedCoordinationRisk_ReturnsReview() {
        PolicyConfig policy = new PolicyConfig();
        policy.setCoordinationRiskThreshold(0.65);

        Map<String, Object> signals = Map.of(
            "coord_risk_score", 0.78,
            "coord_in_cluster", true
        );

        String decision = PolicySimulationService.replayDecision(signals, policy);
        assertEquals("REVIEW", decision);
    }

    @Test
    void testReplayDecision_CoordinationScoreHighButNotInCluster_ReturnsAllow() {
        PolicyConfig policy = new PolicyConfig();
        policy.setCoordinationRiskThreshold(0.65);

        // High score alone without cluster membership does not trigger coordination review
        Map<String, Object> signals = Map.of(
            "coord_risk_score", 0.85,
            "coord_in_cluster", false,
            "coordination_hash_cluster", 0
        );

        String decision = PolicySimulationService.replayDecision(signals, policy);
        assertEquals("ALLOW", decision);
    }

    @Test
    void testReplayDecision_BannedWord_ReturnsReview() {
        PolicyConfig policy = new PolicyConfig();

        Map<String, Object> signals = Map.of(
            "banned_word_match", true
        );

        String decision = PolicySimulationService.replayDecision(signals, policy);
        assertEquals("REVIEW", decision);
    }

    @Test
    void testReplayDecision_UrlWithoutPrivilege_ReturnsReview() {
        PolicyConfig policy = new PolicyConfig();
        policy.setEnableUrlPrivilegeGating(true);
        policy.setMinAccountAgeDaysForUrl(7.0);

        Map<String, Object> signals = Map.of(
            "contains_url", true,
            "spam_trust", 60.0,
            "trust_spam_confidence", 0.30,
            "account_age_days", 2.0
        );

        String decision = PolicySimulationService.replayDecision(signals, policy);
        assertEquals("REVIEW", decision);
    }

    @Test
    void testReplayDecision_UrlWithPrivilege_Allowed() {
        PolicyConfig policy = new PolicyConfig();
        policy.setEnableUrlPrivilegeGating(true);
        policy.setMinAccountAgeDaysForUrl(7.0);

        // User with high trust (>= 80) and high confidence (>= 0.55) has URL privilege
        Map<String, Object> signals = Map.of(
            "contains_url", true,
            "spam_trust", 90.0,
            "trust_spam_confidence", 0.75,
            "account_age_days", 1.0
        );

        String decision = PolicySimulationService.replayDecision(signals, policy);
        assertEquals("ALLOW", decision);
    }

    @Test
    void testReplayDecision_SevereToxicity_ReturnsBlock() {
        PolicyConfig policy = new PolicyConfig();
        policy.setBlockOnSevereToxicity(true);

        Map<String, Object> signals = Map.of(
            "onnx_toxic", true,
            "onnx_toxicity_score", 0.95,
            "onnx_flagged_categories", List.of("threat", "toxic")
        );

        String decision = PolicySimulationService.replayDecision(signals, policy);
        assertEquals("BLOCK", decision);
    }

    @Test
    void testReplayDecision_EstablishedContributor_BorderlineToxicity_AppliesLeastRestrictive() {
        PolicyConfig policy = new PolicyConfig();
        policy.setToxicityBlockThreshold(0.80);
        policy.setApplyLeastRestrictiveForContributors(true);

        // High harassment trust (0.85) and confidence (0.70) = established contributor
        Map<String, Object> signals = Map.of(
            "onnx_toxic", true,
            "onnx_toxicity_score", 0.85,
            "onnx_flagged_categories", List.of("toxic"),
            "trust_harassment_score", 0.85,
            "trust_harassment_confidence", 0.70
        );

        String decision = PolicySimulationService.replayDecision(signals, policy);
        // Least restrictive action routes to REVIEW rather than BLOCK for established contributors
        assertEquals("REVIEW", decision);
    }

    @Test
    void testReplayDecision_UnestablishedUser_HighToxicity_ReturnsBlock() {
        PolicyConfig policy = new PolicyConfig();
        policy.setToxicityBlockThreshold(0.80);

        Map<String, Object> signals = Map.of(
            "onnx_toxic", true,
            "onnx_toxicity_score", 0.88,
            "onnx_flagged_categories", List.of("toxic"),
            "trust_harassment_score", 0.30,
            "trust_harassment_confidence", 0.80
        );

        String decision = PolicySimulationService.replayDecision(signals, policy);
        assertEquals("BLOCK", decision);
    }

    // ── Full Simulation Flow Tests ───────────────────────────────────────────────

    @Test
    void testSimulate_ProcessesEventsAndReturnsTransitions() throws Exception {
        PolicyConfig candidate = new PolicyConfig();
        candidate.setToxicityBlockThreshold(0.85); // relaxed from 0.80 -> fewer blocks

        // Prepare 2 historical events:
        // Event 1: Originally BLOCK, now REVIEW under relaxed policy
        Map<String, Object> event1Signals = Map.of(
            "onnx_toxic", true,
            "onnx_toxicity_score", 0.82,
            "onnx_flagged_categories", List.of("toxic"),
            "trust_harassment_score", 0.40,
            "spam_trust", 80.0
        );
        Map<String, Object> row1 = new HashMap<>();
        row1.put("event_id", "evt-1");
        row1.put("original_decision", "BLOCK");
        row1.put("signals", objectMapper.writeValueAsString(event1Signals));
        row1.put("normalized_text", "some borderline offensive comment");
        row1.put("created_at", "2026-11-16T12:00:00Z");

        // Event 2: Originally ALLOW, remains ALLOW
        Map<String, Object> event2Signals = Map.of(
            "onnx_toxic", false,
            "spam_trust", 90.0
        );
        Map<String, Object> row2 = new HashMap<>();
        row2.put("event_id", "evt-2");
        row2.put("original_decision", "ALLOW");
        row2.put("signals", objectMapper.writeValueAsString(event2Signals));
        row2.put("normalized_text", "friendly hello");
        row2.put("created_at", "2026-11-16T13:00:00Z");

        when(jdbcTemplate.queryForList(contains("FROM moderation_event"), eq("GLOBAL"), eq(500), eq(0)))
            .thenReturn(List.of(row1, row2));
        when(jdbcTemplate.queryForObject(contains("INSERT INTO policy_simulation_run"), eq(String.class),
            any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
            .thenReturn("run-uuid-123");

        SimulationResult result = simulationService.simulate("GLOBAL", candidate, "LAST_24_HOURS");

        assertNotNull(result);
        assertTrue(result.isHasResults());
        assertEquals("run-uuid-123", result.getRunId());
        assertEquals(2, result.getEventsReplayed());
        assertEquals(1, result.getDecisionsChanged());
        assertEquals(0.5, result.getChangeRate(), 0.001);

        // Verify transition matrix contains BLOCK->REVIEW
        assertTrue(result.getTransitionMatrix().containsKey("BLOCK->REVIEW"));
        assertEquals(1, result.getTransitionMatrix().get("BLOCK->REVIEW"));

        // Verify sample changed event
        assertEquals(1, result.getSampleChangedEvents().size());
        assertEquals("evt-1", result.getSampleChangedEvents().get(0).get("event_id"));
        assertEquals("BLOCK", result.getSampleChangedEvents().get(0).get("original_decision"));
        assertEquals("REVIEW", result.getSampleChangedEvents().get(0).get("candidate_decision"));
    }

    @Test
    void testSimulate_GracefulFailureOnDbError() {
        PolicyConfig candidate = new PolicyConfig();
        when(jdbcTemplate.queryForList(contains("FROM moderation_event"), eq("GLOBAL"), eq(500), eq(0)))
            .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("Connection reset by peer"));

        SimulationResult result = simulationService.simulate("GLOBAL", candidate, "LAST_24_HOURS");

        assertNotNull(result);
        assertFalse(result.isHasResults());
        assertNotNull(result.getErrorMessage());
        assertTrue(result.getErrorMessage().contains("Connection reset"));
    }

    @Test
    void testSimulate_EmptyHistory_ReturnsZeroMetrics() {
        PolicyConfig candidate = new PolicyConfig();
        when(jdbcTemplate.queryForList(contains("FROM moderation_event"), eq("GLOBAL"), eq(500), eq(0)))
            .thenReturn(List.of());
        when(jdbcTemplate.queryForObject(contains("INSERT INTO policy_simulation_run"), eq(String.class),
            any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
            .thenReturn("run-empty");

        SimulationResult result = simulationService.simulate("GLOBAL", candidate, "LAST_1_HOUR");

        assertNotNull(result);
        assertTrue(result.isHasResults());
        assertEquals(0, result.getEventsReplayed());
        assertEquals(0, result.getDecisionsChanged());
        assertEquals(0.0, result.getChangeRate());
        assertTrue(result.getTransitionMatrix().isEmpty());
    }
}
