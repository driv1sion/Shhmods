package com.shhmods.engine.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shhmods.engine.dto.ContentRequest;
import com.shhmods.engine.dto.DecisionResult;
import com.shhmods.engine.dto.ModerationDecision;
import com.shhmods.engine.service.DecisionEngine;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
public class DecisionEngineTest {

    @Mock
    private JdbcTemplate jdbcTemplate;

    @Mock
    private com.shhmods.engine.trust.TrustCalculatorService trustCalculatorService;

    @Mock
    private com.shhmods.engine.coordination.CoordinationEngine coordinationEngine;

    private DecisionEngine decisionEngine;
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        decisionEngine = new DecisionEngine(jdbcTemplate, objectMapper,
            new com.shhmods.engine.service.TextNormalizationService(), trustCalculatorService, coordinationEngine);
    }

    private void mockCleanBase() {
        com.shhmods.engine.trust.UserTrustProfile cleanProfile = new com.shhmods.engine.trust.UserTrustProfile(
            1L, "tenant1",
            new com.shhmods.engine.trust.TrustDimension("SPAM", 20.0, 0.0),
            new com.shhmods.engine.trust.TrustDimension("HARASSMENT", 20.0, 0.0),
            new com.shhmods.engine.trust.TrustDimension("COORDINATION", 20.0, 0.0),
            new com.shhmods.engine.trust.TrustDimension("GENERAL_ABUSE", 20.0, 0.0),
            java.time.Instant.now(), java.time.Instant.now()
        );
        lenient().when(trustCalculatorService.getProfile(anyLong(), anyString())).thenReturn(cleanProfile);
        lenient().when(coordinationEngine.getScore(anyLong(), anyString()))
            .thenReturn(com.shhmods.engine.coordination.CoordinationScore.safeDefault(0L));
        lenient().when(jdbcTemplate.queryForObject(contains("burst_limit"), eq(Integer.class), any(String.class))).thenReturn(5);
        lenient().when(jdbcTemplate.queryForObject(contains("account_created_at"), eq(Double.class), any(Long.class))).thenReturn(50.0);
        lenient().when(jdbcTemplate.queryForList(contains("tenant_policy"), any(String.class))).thenReturn(Collections.emptyList());
    }

    @Test
    void testAllowCleanContent() {
        ContentRequest req = new ContentRequest();
        req.setTenantId("tenant1");
        req.setContentText("Hello world!");

        mockCleanBase();
        when(jdbcTemplate.queryForObject(contains("INTERVAL '1 minute'"), eq(Integer.class), eq(1L))).thenReturn(0);
        when(jdbcTemplate.queryForObject(contains("INTERVAL '24 hours'"), eq(Integer.class), anyLong(), eq("hash1"))).thenReturn(0);
        when(jdbcTemplate.queryForObject(contains("EXISTS"), eq(Boolean.class), eq("tenant1"), any(String.class), any(String.class), any(String.class), eq("tenant1"))).thenReturn(false);

        DecisionResult result = decisionEngine.evaluate(req, 1L, "hash1", false);

        assertEquals(ModerationDecision.ALLOW, result.getDecision());
    }

    @Test
    void testBlockOnLowTrustScore() {
        ContentRequest req = new ContentRequest();
        req.setTenantId("tenant1");
        req.setContentText("Hello world!");

        mockCleanBase();
        // Mock low spam trust score (< 25.0) with calibrated confidence
        com.shhmods.engine.trust.UserTrustProfile lowTrust = new com.shhmods.engine.trust.UserTrustProfile(
            1L, "tenant1",
            new com.shhmods.engine.trust.TrustDimension("SPAM", 2.0, 20.0),
            new com.shhmods.engine.trust.TrustDimension("HARASSMENT", 20.0, 0.0),
            new com.shhmods.engine.trust.TrustDimension("COORDINATION", 20.0, 0.0),
            new com.shhmods.engine.trust.TrustDimension("GENERAL_ABUSE", 20.0, 0.0),
            java.time.Instant.now(), java.time.Instant.now()
        );
        when(trustCalculatorService.getProfile(eq(1L), anyString())).thenReturn(lowTrust);

        DecisionResult result = decisionEngine.evaluate(req, 1L, "hash1", false);

        assertEquals(ModerationDecision.BLOCK, result.getDecision());
        assertEquals("User behavioral trust score too low", result.getReason());
    }

    @Test
    void testThrottleOnBurstRateExceeded() {
        ContentRequest req = new ContentRequest();
        req.setTenantId("tenant1");
        req.setContentText("Spam!");

        mockCleanBase();
        // 6 messages in last minute, limit is 5
        when(jdbcTemplate.queryForObject(contains("INTERVAL '1 minute'"), eq(Integer.class), eq(1L))).thenReturn(6);

        DecisionResult result = decisionEngine.evaluate(req, 1L, "hash2", false);

        assertEquals(ModerationDecision.THROTTLE, result.getDecision());
        assertEquals("Burst rate limit exceeded", result.getReason());
    }

    @Test
    void testBlockOnDuplicateContent() {
        ContentRequest req = new ContentRequest();
        req.setTenantId("tenant1");
        req.setContentText("Buy my crypto");

        mockCleanBase();
        when(jdbcTemplate.queryForObject(contains("INTERVAL '1 minute'"), eq(Integer.class), eq(1L))).thenReturn(0);
        // Duplicate found
        when(jdbcTemplate.queryForObject(contains("INTERVAL '24 hours'"), eq(Integer.class), anyLong(), eq("hash3"))).thenReturn(1);

        DecisionResult result = decisionEngine.evaluate(req, 1L, "hash3", false);

        assertEquals(ModerationDecision.BLOCK, result.getDecision());
        assertEquals("Duplicate content detected", result.getReason());
    }

    @Test
    void testReviewOnCoordinatedPosting() {
        ContentRequest req = new ContentRequest();
        req.setTenantId("tenant1");
        req.setContentText("Let's brigade them");

        mockCleanBase();
        when(jdbcTemplate.queryForObject(contains("INTERVAL '1 minute'"), eq(Integer.class), eq(1L))).thenReturn(0);
        when(jdbcTemplate.queryForObject(contains("INTERVAL '24 hours'"), eq(Integer.class), anyLong(), eq("hash_coord"))).thenReturn(0);
        
        // Coordination detected via CoordinationEngine
        com.shhmods.engine.coordination.CoordinationScore coordScore =
            com.shhmods.engine.coordination.CoordinationScore.of(
                0.85, true, 30L, 2L, java.time.Instant.now(), "inc-coord-1", "SUSPECTED_COORDINATION"
            );
        when(coordinationEngine.getScore(eq(1L), eq("tenant1"))).thenReturn(coordScore);

        DecisionResult result = decisionEngine.evaluate(req, 1L, "hash_coord", false);

        assertEquals(ModerationDecision.REVIEW, result.getDecision());
        assertTrue(result.getReason().contains("Multi-signal coordination detected"));
    }

    @Test
    void testReviewOnLiveTargetConcentration() {
        ContentRequest req = new ContentRequest();
        req.setTenantId("tenant1");
        req.setContentText("Everyone report this user right now");
        req.setTargetUserId("victim_99");

        mockCleanBase();
        when(jdbcTemplate.queryForObject(contains("INTERVAL '1 minute'"), eq(Integer.class), eq(1L))).thenReturn(0);
        when(jdbcTemplate.queryForObject(contains("INTERVAL '24 hours'"), eq(Integer.class), anyLong(), eq("hash_target"))).thenReturn(0);
        when(jdbcTemplate.queryForObject(contains("EXISTS"), eq(Boolean.class), eq("tenant1"), any(String.class), any(String.class), any(String.class), eq("tenant1"))).thenReturn(false);

        // Three other distinct accounts already targeted the same victim in the last 10 minutes.
        when(jdbcTemplate.queryForObject(contains("target_external_user_id"), eq(Integer.class),
                eq("tenant1"), eq("victim_99"), eq(1L))).thenReturn(3);

        DecisionResult result = decisionEngine.evaluate(req, 1L, "hash_target", false);

        assertEquals(ModerationDecision.REVIEW, result.getDecision());
        assertTrue(result.getReason().contains("Live target concentration"));
        assertTrue(result.getTriggeredRules().contains("LIVE_TARGET_CONCENTRATION"));
        assertEquals(3, result.getSignals().get("target_distinct_actors_10m"));
    }

    @Test
    void testReviewOnBannedWord() {
        ContentRequest req = new ContentRequest();
        req.setTenantId("tenant1");
        req.setContentText("You are badword");

        mockCleanBase();
        when(jdbcTemplate.queryForObject(contains("INTERVAL '1 minute'"), eq(Integer.class), eq(1L))).thenReturn(0);
        when(jdbcTemplate.queryForObject(contains("INTERVAL '24 hours'"), eq(Integer.class), anyLong(), eq("hash4"))).thenReturn(0);
        
        // Banned word match
        when(jdbcTemplate.queryForObject(contains("EXISTS"), eq(Boolean.class), eq("tenant1"), eq("you are badword"), eq("you are badword"), eq("you are badword"), eq("tenant1"))).thenReturn(true);

        DecisionResult result = decisionEngine.evaluate(req, 1L, "hash4", false);

        assertEquals(ModerationDecision.REVIEW, result.getDecision());
        assertEquals("Banned keyword or fuzzy match detected", result.getReason());
    }
    
    @Test
    void testReviewOnToxicAI() {
        ContentRequest req = new ContentRequest();
        req.setTenantId("tenant1");
        req.setContentText("Something toxic");

        mockCleanBase();
        when(jdbcTemplate.queryForObject(contains("INTERVAL '1 minute'"), eq(Integer.class), eq(1L))).thenReturn(0);
        when(jdbcTemplate.queryForObject(contains("INTERVAL '24 hours'"), eq(Integer.class), anyLong(), eq("hash5"))).thenReturn(0);
        when(jdbcTemplate.queryForObject(contains("EXISTS"), eq(Boolean.class), eq("tenant1"), eq("something toxic"), eq("something toxic"), eq("something toxic"), eq("tenant1"))).thenReturn(false);

        // isToxic = true
        DecisionResult result = decisionEngine.evaluate(req, 1L, "hash5", true);

        assertEquals(ModerationDecision.REVIEW, result.getDecision());
        assertEquals("AI flagged as toxic", result.getReason());
    }

    @Test
    void testBypassUrlFilterForTrustedOlderUser() {
        ContentRequest req = new ContentRequest();
        req.setTenantId("tenant1");
        req.setContentText("Check this out http://example.com");

        mockCleanBase();
        when(jdbcTemplate.queryForObject(contains("INTERVAL '1 minute'"), eq(Integer.class), eq(1L))).thenReturn(0);
        when(jdbcTemplate.queryForObject(contains("INTERVAL '24 hours'"), eq(Integer.class), anyLong(), eq("hash_url"))).thenReturn(0);
        when(jdbcTemplate.queryForObject(contains("EXISTS"), eq(Boolean.class), eq("tenant1"), any(String.class), any(String.class), any(String.class), eq("tenant1"))).thenReturn(false);

        // The user has a slightly low spam trust (70% < 80%) which triggers URL review gating without policy
        com.shhmods.engine.trust.UserTrustProfile urlUser = new com.shhmods.engine.trust.UserTrustProfile(
            1L, "tenant1",
            new com.shhmods.engine.trust.TrustDimension("SPAM", 7.0, 3.0),
            new com.shhmods.engine.trust.TrustDimension("HARASSMENT", 20.0, 0.0),
            new com.shhmods.engine.trust.TrustDimension("COORDINATION", 20.0, 0.0),
            new com.shhmods.engine.trust.TrustDimension("GENERAL_ABUSE", 20.0, 0.0),
            java.time.Instant.now(), java.time.Instant.now()
        );
        when(trustCalculatorService.getProfile(eq(1L), anyString())).thenReturn(urlUser);

        // But we inject a policy to bypass it if account age > 30 and spam trust > 50
        Map<String, Object> policyRow = new HashMap<>();
        policyRow.put("rule_name", "URL_FILTER");
        policyRow.put("override_action", "BYPASS");
        policyRow.put("condition_json", "{\"min_spam_trust\": 50, \"min_account_age_days\": 30}");
        when(jdbcTemplate.queryForList(contains("tenant_policy"), eq("tenant1"))).thenReturn(List.of(policyRow));

        DecisionResult result = decisionEngine.evaluate(req, 1L, "hash_url", false);

        // Policy allows the bypass
        assertEquals(ModerationDecision.ALLOW, result.getDecision());
    }

    @Test
    void testBlockOnSevereAiThreat() {
        ContentRequest req = new ContentRequest();
        req.setTenantId("tenant1");
        req.setContentText("I will kill you");

        mockCleanBase();
        when(jdbcTemplate.queryForObject(contains("INTERVAL '1 minute'"), eq(Integer.class), eq(1L))).thenReturn(0);
        when(jdbcTemplate.queryForObject(contains("INTERVAL '24 hours'"), eq(Integer.class), anyLong(), eq("hash_threat"))).thenReturn(0);
        when(jdbcTemplate.queryForObject(contains("EXISTS"), eq(Boolean.class), eq("tenant1"), any(String.class), any(String.class), any(String.class), eq("tenant1"))).thenReturn(false);

        com.shhmods.engine.ml.ToxicityResult toxicity = new com.shhmods.engine.ml.ToxicityResult(
                true,
                0.95,
                Map.of("threat", 0.95, "toxic", 0.98),
                List.of("threat", "toxic"),
                14L
        );

        DecisionResult result = decisionEngine.evaluate(req, 1L, "hash_threat", toxicity);

        // Severe threats result in BLOCK
        assertEquals(ModerationDecision.BLOCK, result.getDecision());
        assertEquals("HARASSMENT", result.getCompartment());
        assertEquals(25.0, result.getPenalty());
        assertTrue(result.getReason().contains("threat"));
    }

    @Test
    void testReviewOnElevatedCoordinationRisk() {
        ContentRequest req = new ContentRequest();
        req.setTenantId("tenant1");
        req.setContentText("Normal looking comment in a targeted wave");

        mockCleanBase();
        when(jdbcTemplate.queryForObject(contains("INTERVAL '1 minute'"), eq(Integer.class), eq(1L))).thenReturn(0);
        when(jdbcTemplate.queryForObject(contains("INTERVAL '24 hours'"), eq(Integer.class), anyLong(), anyString())).thenReturn(0);

        // CoordinationEngine detects active campaign cluster
        com.shhmods.engine.coordination.CoordinationScore elevatedScore =
            com.shhmods.engine.coordination.CoordinationScore.of(
                0.82, true, 45L, 3L, java.time.Instant.now(), "inc-101", "SUSPECTED_COORDINATED_HARASSMENT"
            );
        when(coordinationEngine.getScore(eq(1L), eq("tenant1"))).thenReturn(elevatedScore);

        DecisionResult result = decisionEngine.evaluate(req, 1L, "hash_coord", false);

        assertEquals(ModerationDecision.REVIEW, result.getDecision());
        assertTrue(result.getReason().contains("Multi-signal coordination detected"));
        assertEquals("COORDINATION", result.getCompartment());
        assertEquals(25.0, result.getPenalty());
    }

    @Test
    void testSignalSnapshotCompleteness() {
        ContentRequest req = new ContentRequest();
        req.setTenantId("tenant1");
        req.setContentText("Check out https://example.com");

        mockCleanBase();
        when(jdbcTemplate.queryForObject(contains("INTERVAL '1 minute'"), eq(Integer.class), eq(1L))).thenReturn(0);
        when(jdbcTemplate.queryForObject(contains("INTERVAL '24 hours'"), eq(Integer.class), anyLong(), anyString())).thenReturn(0);
        when(jdbcTemplate.queryForObject(contains("EXISTS"), eq(Boolean.class), any(), any(), any(), any(), any())).thenReturn(false);

        DecisionResult result = decisionEngine.evaluate(req, 1L, "hash_snap", false);

        Map<String, Object> signals = result.getSignals();
        assertEquals("toxic-bert-v1.0", signals.get("model_version"));
        assertEquals("bert-base-uncased", signals.get("tokenizer_version"));
        assertFalse(signals.containsKey("normalized_text"), "Raw normalized_text must not be persisted in ledger signals");
        assertTrue(signals.containsKey("normalized_length"));
        assertTrue(signals.containsKey("coord_risk_score"));
        assertTrue(signals.containsKey("coord_in_cluster"));
        assertTrue(signals.containsKey("coord_freshness_seconds"));
        assertTrue(signals.containsKey("coord_snapshot_version"));
        assertTrue(signals.containsKey("coord_is_fresh"));
        assertTrue(signals.containsKey("burst_1m"));
        assertTrue(signals.containsKey("trust_spam_score"));
        assertFalse(signals.containsKey("spam_trust"), "Duplicate 0-100 scale key should not be emitted");
        assertTrue(signals.containsKey("triggered_rules"));
        assertTrue(signals.containsKey("reversible"));
        assertTrue(signals.containsKey("appeal_eligible"));
    }

    // ── Calibrated Hierarchy & Model Abstention Tests ────────────────────────────

    @Test
    void testModelAbstentionOnAmbiguousToxicityScore() {
        ContentRequest req = new ContentRequest();
        req.setTenantId("tenant1");
        req.setContentText("This is a questionable statement");

        mockCleanBase();
        when(jdbcTemplate.queryForObject(contains("INTERVAL '1 minute'"), eq(Integer.class), eq(1L))).thenReturn(0);
        when(jdbcTemplate.queryForObject(contains("INTERVAL '24 hours'"), eq(Integer.class), anyLong(), anyString())).thenReturn(0);
        when(jdbcTemplate.queryForObject(contains("EXISTS"), eq(Boolean.class), any(), any(), any(), any(), any())).thenReturn(false);

        // Ambiguous toxicity score in band [0.50, 0.80) with non-severe category
        com.shhmods.engine.ml.ToxicityResult ambiguousToxicity = new com.shhmods.engine.ml.ToxicityResult(
            true, 0.65, Map.of("toxic", 0.65), List.of("toxic"), 12L
        );

        DecisionResult result = decisionEngine.evaluate(req, 1L, "hash_ambig", ambiguousToxicity);

        assertEquals(ModerationDecision.REVIEW, result.getDecision());
        assertEquals(Boolean.TRUE, result.getSignals().get("model_abstained"));
        assertTrue(((String) result.getSignals().get("abstention_reason")).contains("ambiguous band"));
        assertEquals(5.0, result.getPenalty());
    }

    @Test
    void testEscalateOnSevereThreatWithElevatedCoordinationRisk() {
        ContentRequest req = new ContentRequest();
        req.setTenantId("tenant1");
        req.setContentText("I will hunt you down");

        mockCleanBase();
        when(jdbcTemplate.queryForObject(contains("INTERVAL '1 minute'"), eq(Integer.class), eq(1L))).thenReturn(0);
        when(jdbcTemplate.queryForObject(contains("INTERVAL '24 hours'"), eq(Integer.class), anyLong(), anyString())).thenReturn(0);

        // Elevated coordination risk
        com.shhmods.engine.coordination.CoordinationScore elevatedScore =
            com.shhmods.engine.coordination.CoordinationScore.of(
                0.90, true, 50L, 5L, java.time.Instant.now(), "inc-99", "COORDINATED_THREAT_CAMPAIGN"
            );
        when(coordinationEngine.getScore(eq(1L), eq("tenant1"))).thenReturn(elevatedScore);

        com.shhmods.engine.ml.ToxicityResult threatResult = new com.shhmods.engine.ml.ToxicityResult(
            true, 0.95, Map.of("threat", 0.95), List.of("threat"), 15L
        );

        DecisionResult result = decisionEngine.evaluate(req, 1L, "hash_threat_coord", threatResult);

        assertEquals(ModerationDecision.ESCALATE, result.getDecision());
        assertEquals("HARASSMENT", result.getCompartment());
        assertEquals(30.0, result.getPenalty());
    }

    @Test
    void testTemporaryHideForModerateToxicityOnOrdinaryUser() {
        ContentRequest req = new ContentRequest();
        req.setTenantId("tenant1");
        req.setContentText("You are an idiot");

        mockCleanBase();
        when(jdbcTemplate.queryForObject(contains("INTERVAL '1 minute'"), eq(Integer.class), eq(1L))).thenReturn(0);
        when(jdbcTemplate.queryForObject(contains("INTERVAL '24 hours'"), eq(Integer.class), anyLong(), anyString())).thenReturn(0);
        when(jdbcTemplate.queryForObject(contains("EXISTS"), eq(Boolean.class), any(), any(), any(), any(), any())).thenReturn(false);

        // Ordinary user (not an established positive contributor, but not low-standing repeat harasser)
        com.shhmods.engine.trust.UserTrustProfile ordinaryUser = new com.shhmods.engine.trust.UserTrustProfile(
            1L, "tenant1",
            new com.shhmods.engine.trust.TrustDimension("SPAM", 5.0, 1.0),
            new com.shhmods.engine.trust.TrustDimension("HARASSMENT", 5.0, 2.0),
            new com.shhmods.engine.trust.TrustDimension("COORDINATION", 5.0, 0.0),
            new com.shhmods.engine.trust.TrustDimension("GENERAL_ABUSE", 5.0, 0.0),
            java.time.Instant.now(), java.time.Instant.now()
        );
        when(trustCalculatorService.getProfile(eq(1L), anyString())).thenReturn(ordinaryUser);

        // Definite toxicity >= 0.80 without severe categories
        com.shhmods.engine.ml.ToxicityResult toxicResult = new com.shhmods.engine.ml.ToxicityResult(
            true, 0.85, Map.of("toxic", 0.85), List.of("toxic"), 10L
        );

        DecisionResult result = decisionEngine.evaluate(req, 1L, "hash_temp_hide", toxicResult);

        assertEquals(ModerationDecision.TEMPORARY_HIDE, result.getDecision());
        assertEquals(Boolean.TRUE, result.getSignals().get("appeal_prompt_eligible"));
        assertEquals(10.0, result.getPenalty());
    }

    @Test
    void testAllowWithMonitoringForProvisionalNewUser() {
        ContentRequest req = new ContentRequest();
        req.setTenantId("tenant1");
        req.setContentText("Hello, this is my very first comment.");

        mockCleanBase();
        when(jdbcTemplate.queryForObject(contains("INTERVAL '1 minute'"), eq(Integer.class), eq(1L))).thenReturn(0);
        when(jdbcTemplate.queryForObject(contains("INTERVAL '24 hours'"), eq(Integer.class), anyLong(), anyString())).thenReturn(0);
        when(jdbcTemplate.queryForObject(contains("EXISTS"), eq(Boolean.class), any(), any(), any(), any(), any())).thenReturn(false);

        // Brand new account (age 0.1 days = 2.4 hours)
        when(jdbcTemplate.queryForObject(contains("account_created_at"), eq(Double.class), eq(1L))).thenReturn(0.1);

        // High uncertainty trust profile (confidence < 0.25, unpenalized beta=0.0)
        com.shhmods.engine.trust.UserTrustProfile provisionalUser = new com.shhmods.engine.trust.UserTrustProfile(
            1L, "tenant1",
            new com.shhmods.engine.trust.TrustDimension("SPAM", 1.0, 0.0),
            new com.shhmods.engine.trust.TrustDimension("HARASSMENT", 1.0, 0.0),
            new com.shhmods.engine.trust.TrustDimension("COORDINATION", 1.0, 0.0),
            new com.shhmods.engine.trust.TrustDimension("GENERAL_ABUSE", 1.0, 0.0),
            java.time.Instant.now(), java.time.Instant.now()
        );
        when(trustCalculatorService.getProfile(eq(1L), anyString())).thenReturn(provisionalUser);

        DecisionResult result = decisionEngine.evaluate(req, 1L, "hash_provisional", false);

        assertEquals(ModerationDecision.ALLOW_WITH_MONITORING, result.getDecision());
        assertEquals(Boolean.TRUE, result.getSignals().get("monitoring_recommended"));
        assertEquals(1.0, result.getRewardWeight());
    }

    @Test
    void testStaleCoordinationScoreFallsBackGracefully() {
        ContentRequest req = new ContentRequest();
        req.setTenantId("tenant1");
        req.setContentText("Checking stale coordination fallback behavior.");

        mockCleanBase();
        when(jdbcTemplate.queryForObject(contains("INTERVAL '1 minute'"), eq(Integer.class), eq(1L))).thenReturn(0);
        when(jdbcTemplate.queryForObject(contains("INTERVAL '24 hours'"), eq(Integer.class), anyLong(), anyString())).thenReturn(0);
        when(jdbcTemplate.queryForObject(contains("EXISTS"), eq(Boolean.class), any(), any(), any(), any(), any())).thenReturn(false);

        // Stale snapshot (900s > 600s freshness threshold) even with high risk score
        com.shhmods.engine.coordination.CoordinationScore staleScore =
            com.shhmods.engine.coordination.CoordinationScore.of(
                0.92, true, 900L, 42L, java.time.Instant.now().minusSeconds(900),
                "inc-stale", "SUSPECTED_COORDINATED_HARASSMENT");
        when(coordinationEngine.getScore(eq(1L), eq("tenant1"))).thenReturn(staleScore);

        DecisionResult result = decisionEngine.evaluate(req, 1L, "hash_stale", false);

        assertFalse(staleScore.isFresh());
        assertFalse(staleScore.isElevatedRisk(), "Stale coordination scores must not trigger elevated risk");
        assertEquals(ModerationDecision.ALLOW, result.getDecision());
        assertEquals(Boolean.FALSE, result.getSignals().get("coord_is_fresh"));
        assertEquals(Boolean.TRUE, result.getSignals().get("coord_stale_fallback"));
    }

    @Test
    void testOperationalExplainabilityFieldsOnReviewAndAllow() {
        ContentRequest req = new ContentRequest();
        req.setTenantId("tenant1");
        req.setContentText("Ambiguous borderline comment");

        mockCleanBase();
        when(jdbcTemplate.queryForObject(contains("INTERVAL '1 minute'"), eq(Integer.class), eq(1L))).thenReturn(0);
        when(jdbcTemplate.queryForObject(contains("INTERVAL '24 hours'"), eq(Integer.class), anyLong(), anyString())).thenReturn(0);
        when(jdbcTemplate.queryForObject(contains("EXISTS"), eq(Boolean.class), any(), any(), any(), any(), any())).thenReturn(false);

        com.shhmods.engine.ml.ToxicityResult ambiguous = new com.shhmods.engine.ml.ToxicityResult(
            true, 0.65, Map.of("toxic", 0.65), List.of("toxic"), 11L);
        DecisionResult reviewResult = decisionEngine.evaluate(req, 1L, "hash_explain", ambiguous);

        assertEquals(ModerationDecision.REVIEW, reviewResult.getDecision());
        assertTrue(reviewResult.isReversible());
        assertFalse(reviewResult.isAppealEligible());
        assertEquals(List.of("ONNX_ABSTENTION_REVIEW"), reviewResult.getTriggeredRules());
        assertNotNull(reviewResult.getConfidenceReason());
        assertEquals(1, reviewResult.getPolicyVersion());
    }
}

