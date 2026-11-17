package com.shhmods.engine.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shhmods.engine.coordination.CoordinationEngine;
import com.shhmods.engine.ml.OnnxClassifierService;
import com.shhmods.engine.service.ContentService;
import com.shhmods.engine.simulation.PolicyConfig;
import com.shhmods.engine.simulation.PolicySimulationService;
import com.shhmods.engine.simulation.SimulationResult;
import com.shhmods.engine.trust.TrustDimension;
import com.shhmods.engine.trust.UserTrustProfile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
public class AdminControllerTest {

    @Mock
    private JdbcTemplate jdbcTemplate;

    @Mock
    private OnnxClassifierService onnxClassifierService;

    @Mock
    private ContentService contentService;

    @Mock
    private PolicySimulationService policySimulationService;

    @Mock
    private CoordinationEngine coordinationEngine;

    private ObjectMapper objectMapper;
    private AdminController adminController;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        adminController = new AdminController(jdbcTemplate, objectMapper, onnxClassifierService,
            contentService, policySimulationService, coordinationEngine);
    }

    @Test
    void testGetUserTrust_ReturnsProfile() {
        UserTrustProfile profile = new UserTrustProfile(
            42L, "tenant_a",
            new TrustDimension("SPAM", 12.0, 1.0),
            new TrustDimension("HARASSMENT", 15.0, 0.0),
            new TrustDimension("COORDINATION", 8.0, 0.0),
            new TrustDimension("GENERAL_ABUSE", 10.0, 0.0),
            Instant.now(), Instant.now()
        );

        when(contentService.getUserTrustProfile(42L, "tenant_a")).thenReturn(profile);

        ResponseEntity<?> response = adminController.getUserTrust(42L, "tenant_a");

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertSame(profile, response.getBody());
        verify(contentService).getUserTrustProfile(42L, "tenant_a");
    }

    @Test
    void testGetTrustSummary_QueriesView() {
        Map<String, Object> row = Map.of(
            "user_id", 42L,
            "username", "test_user",
            "spam_score", 0.92,
            "spam_confidence", 0.72
        );
        when(jdbcTemplate.queryForList(contains("vw_user_trust_summary"))).thenReturn(List.of(row));

        List<Map<String, Object>> summary = adminController.getTrustSummary();

        assertNotNull(summary);
        assertEquals(1, summary.size());
        assertEquals(42L, summary.get(0).get("user_id"));
        verify(jdbcTemplate).queryForList(contains("vw_user_trust_summary"));
    }

    @Test
    void testRedactContent_Success() {
        when(contentService.redactContent(eq(100L), eq("GDPR erasure"))).thenReturn(true);

        ResponseEntity<?> response = adminController.redactContent(100L, Map.of("reason", "GDPR erasure"));

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertTrue(response.getBody().toString().contains("SUCCESS"));
        verify(contentService).redactContent(100L, "GDPR erasure");
    }

    @Test
    void testRedactContent_NotFound() {
        when(contentService.redactContent(eq(999L), anyString())).thenReturn(false);

        ResponseEntity<?> response = adminController.redactContent(999L, Map.of("reason", "Missing"));

        assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
    }

    // ── Phase 4: Simulation tests ─────────────────────────────────────────────────

    @Test
    void testSimulatePolicy_ReturnsSimulationResult() {
        PolicyConfig policy = new PolicyConfig();
        policy.setBurstLimit(5);
        policy.setToxicityFlagThreshold(0.60);

        SimulationResult mockResult = SimulationResult.success(
            "run-uuid-1", "GLOBAL", "LAST_24_HOURS",
            100, 12,
            Map.of("BLOCK->REVIEW", 8, "REVIEW->ALLOW", 4),
            0.08, -2.5,
            List.of(Map.of("event_id", "evt-1", "original_decision", "BLOCK", "candidate_decision", "REVIEW")),
            350L
        );

        when(policySimulationService.simulate(eq("GLOBAL"), eq(policy), eq("LAST_24_HOURS")))
            .thenReturn(mockResult);

        ResponseEntity<?> response = adminController.simulatePolicy(policy, "GLOBAL", "LAST_24_HOURS");

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertSame(mockResult, response.getBody());
        verify(policySimulationService).simulate("GLOBAL", policy, "LAST_24_HOURS");
    }

    @Test
    void testSimulatePolicy_ReturnsErrorOnFailure() {
        PolicyConfig policy = new PolicyConfig();
        SimulationResult failed = SimulationResult.failure("GLOBAL", "DB connection refused");

        when(policySimulationService.simulate(anyString(), any(), anyString())).thenReturn(failed);

        ResponseEntity<?> response = adminController.simulatePolicy(policy, "GLOBAL", "LAST_24_HOURS");

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
    }

    // ── Phase 3: Coordination incident tests ──────────────────────────────────────

    @Test
    void testGetCoordinationIncidents_QuerysView() {
        Map<String, Object> incident = Map.of(
            "incident_id", "inc-uuid-1",
            "distinct_actors", 15,
            "composite_score", 0.78,
            "inferred_risk_label", "SUSPECTED_COORDINATED_HARASSMENT"
        );
        when(jdbcTemplate.queryForList(org.mockito.ArgumentMatchers.contains("coordination_incident"),
            org.mockito.ArgumentMatchers.eq("GLOBAL")))
            .thenReturn(List.of(incident));

        List<Map<String, Object>> incidents = adminController.getCoordinationIncidents("GLOBAL", false);

        assertNotNull(incidents);
        assertEquals(1, incidents.size());
        assertEquals("SUSPECTED_COORDINATED_HARASSMENT", incidents.get(0).get("inferred_risk_label"));
    }

    @Test
    void testGetSimulationHistory_ReturnsRecentRuns() {
        Map<String, Object> run = Map.of(
            "run_id", "run-123",
            "timeframe_label", "LAST_24_HOURS",
            "events_replayed", 50,
            "decisions_changed", 3
        );
        when(jdbcTemplate.queryForList(contains("policy_simulation_run"), eq("GLOBAL")))
            .thenReturn(List.of(run));

        List<Map<String, Object>> history = adminController.getSimulationHistory("GLOBAL");

        assertNotNull(history);
        assertEquals(1, history.size());
        assertEquals("run-123", history.get(0).get("run_id"));
    }

    @Test
    void testGetCoordinationEdges_ReturnsSignificantEdges() {
        Map<String, Object> edge = Map.of(
            "edge_id", "edge-1",
            "actor_a", 101L,
            "actor_b", 102L,
            "composite_weight", 0.65
        );
        when(jdbcTemplate.queryForList(contains("coordination_edge"), eq("GLOBAL"), eq(0.3)))
            .thenReturn(List.of(edge));

        List<Map<String, Object>> edges = adminController.getCoordinationEdges("GLOBAL", 0.3);

        assertNotNull(edges);
        assertEquals(1, edges.size());
        assertEquals(0.65, edges.get(0).get("composite_weight"));
    }

    @Test
    void testTriggerCoordinationAnalysis_CallsEngine() {
        ResponseEntity<?> response = adminController.triggerCoordinationAnalysis("GLOBAL");

        assertEquals(HttpStatus.OK, response.getStatusCode());
        verify(coordinationEngine).runAnalysis();
    }
}

