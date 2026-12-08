package com.shhmods.engine.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shhmods.engine.coordination.CoordinationEngine;
import com.shhmods.engine.coordination.CoordinationScore;
import com.shhmods.engine.dto.ContentRequest;
import com.shhmods.engine.dto.DecisionResult;
import com.shhmods.engine.dto.ModerationDecision;
import com.shhmods.engine.dto.TenantPolicyDto;
import com.shhmods.engine.trust.TrustCalculatorService;
import com.shhmods.engine.trust.UserTrustProfile;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.regex.Pattern;

@Service
public class DecisionEngine {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final TextNormalizationService normalizer;
    private final TrustCalculatorService trustCalculatorService;
    private final CoordinationEngine coordinationEngine;

    @Autowired
    public DecisionEngine(JdbcTemplate jdbcTemplate,
                          ObjectMapper objectMapper,
                          TextNormalizationService normalizer,
                          TrustCalculatorService trustCalculatorService,
                          CoordinationEngine coordinationEngine) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.normalizer = normalizer;
        this.trustCalculatorService = trustCalculatorService;
        this.coordinationEngine = coordinationEngine;
    }

    /** Backward-compatible 4-arg constructor for tests that do not need coordination. */
    public DecisionEngine(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper,
                          TextNormalizationService normalizer,
                          TrustCalculatorService trustCalculatorService) {
        this(jdbcTemplate, objectMapper, normalizer, trustCalculatorService,
             new CoordinationEngine(jdbcTemplate, objectMapper));
    }

    /** Backward-compatible 3-arg constructor for tests. */
    public DecisionEngine(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper, TextNormalizationService normalizer) {
        this(jdbcTemplate, objectMapper, normalizer, new TrustCalculatorService(jdbcTemplate));
    }

    private Map<String, TenantPolicyDto> loadPolicies(String tenantId) {
        Map<String, TenantPolicyDto> policyMap = new HashMap<>();
        String sql = """
            SELECT rule_name, override_action, condition_json 
            FROM tenant_policy 
            WHERE (tenant_id = ? OR tenant_id = 'GLOBAL') AND is_active = TRUE
            """;
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql, tenantId);
        for (Map<String, Object> row : rows) {
            String ruleName = (String) row.get("rule_name");
            String action = (String) row.get("override_action");
            String json = row.get("condition_json") != null ? row.get("condition_json").toString() : "{}";
            
            try {
                TenantPolicyDto dto = objectMapper.readValue(json, TenantPolicyDto.class);
                dto.setRuleName(ruleName);
                dto.setOverrideAction(action);
                policyMap.put(ruleName, dto);
            } catch (JsonProcessingException e) {
                // Skip invalid JSON policies
            }
        }
        return policyMap;
    }

    private boolean canBypass(String ruleName, Map<String, TenantPolicyDto> policies, Double spamTrust, Double accountAgeDays) {
        TenantPolicyDto policy = policies.get(ruleName);
        if (policy == null || !"BYPASS".equals(policy.getOverrideAction())) return false;
        
        if (policy.getMinSpamTrust() != null && spamTrust < policy.getMinSpamTrust()) return false;
        if (policy.getMinAccountAgeDays() != null && accountAgeDays < policy.getMinAccountAgeDays()) return false;
        
        return true;
    }

    public DecisionResult evaluate(ContentRequest request, Long userId, String contentHash, boolean isToxic) {
        return evaluate(request, userId, contentHash, new com.shhmods.engine.ml.ToxicityResult(isToxic, isToxic ? 1.0 : 0.0, Map.of(), isToxic ? List.of("toxic") : List.of(), 0L));
    }

    public DecisionResult evaluate(ContentRequest request, Long userId, String contentHash, com.shhmods.engine.ml.ToxicityResult toxicity) {
        return evaluate(request, userId, contentHash, () -> toxicity);
    }

    public DecisionResult evaluate(ContentRequest request, Long userId, String contentHash,
                                   Supplier<com.shhmods.engine.ml.ToxicityResult> toxicitySupplier) {
        Map<String, Object> signals = new HashMap<>();
        signals.put("model_version", "toxic-bert-v1.0");
        signals.put("tokenizer_version", "bert-base-uncased");

        // 1. Multidimensional Behavioral Trust & Uncertainty
        UserTrustProfile profile = trustCalculatorService.getProfile(userId, request.getTenantId());
        signals.putAll(profile.toSignalsMap());

        double spamTrust = profile.getSpam().getScore() * 100.0;
        double coordTrust = profile.getCoordination().getScore() * 100.0;
        double harassTrust = profile.getHarassment().getScore() * 100.0;
        List<String> triggeredRules = new ArrayList<>();

        Double accountAgeDays = 0.0;
        try {
            accountAgeDays = jdbcTemplate.queryForObject(
                "SELECT EXTRACT(EPOCH FROM (now() - account_created_at))/86400 FROM users WHERE user_id = ?", 
                Double.class, userId);
            accountAgeDays = accountAgeDays != null ? accountAgeDays : 0.0;
        } catch (Exception e) {}
        signals.put("account_age_days", accountAgeDays);

        Map<String, TenantPolicyDto> policies = loadPolicies(request.getTenantId());

        // Low trust check: only apply harsh block if confidence is calibrated, protecting uncertain new users
        boolean isLowTrust = (spamTrust < 25.0 && profile.getSpam().getConfidence() > 0.45)
                          || (coordTrust < 25.0 && profile.getCoordination().getConfidence() > 0.45)
                          || (harassTrust < 25.0 && profile.getHarassment().getConfidence() > 0.45);

        if (isLowTrust) {
            if (!canBypass("TRUST_SCORE", policies, spamTrust, accountAgeDays)) {
                triggeredRules.add("TRUST_LOW_BLOCK");
                signals.put("onnx_skipped", true);
                return buildResult(ModerationDecision.BLOCK, "User behavioral trust score too low",
                    signals, "", triggeredRules, "Behavioral trust below 0.25 with confidence > 0.45");
            }
        }

        String normalizedText = normalizer.normalize(request.getContentText());
        signals.put("normalized_length", normalizedText.length());

        String burstSql = "SELECT COUNT(*) FROM content WHERE user_id = ? AND created_at > NOW() - INTERVAL '1 minute'";
        Integer burstCount = jdbcTemplate.queryForObject(burstSql, Integer.class, userId);
        burstCount = (burstCount == null) ? 0 : burstCount;
        signals.put("burst_1m", burstCount);

        String limitSql = "SELECT burst_limit FROM tenant_config WHERE tenant_id = ? UNION ALL SELECT burst_limit FROM tenant_config WHERE tenant_id = 'GLOBAL' LIMIT 1";
        Integer burstLimit = jdbcTemplate.queryForObject(limitSql, Integer.class, request.getTenantId());
        
        if (burstLimit != null) {
            int effectiveLimit = spamTrust < 50.0 ? Math.max(1, burstLimit / 2) : burstLimit;
            if (burstCount >= effectiveLimit) {
                if (!canBypass("BURST_RATE", policies, spamTrust, accountAgeDays)) {
                    triggeredRules.add("BURST_RATE_LIMIT");
                    signals.put("onnx_skipped", true);
                    return buildResult(ModerationDecision.THROTTLE, "Burst rate limit exceeded",
                        signals, normalizedText, triggeredRules, "1-minute velocity exceeded effective burst limit");
                }
            }
        }

        String dupSql = "SELECT COUNT(*) FROM content WHERE user_id = ? AND content_hash = ? AND created_at > NOW() - INTERVAL '24 hours'";
        Integer dupCount = jdbcTemplate.queryForObject(dupSql, Integer.class, userId, contentHash);
        dupCount = (dupCount == null) ? 0 : dupCount;
        signals.put("duplicate_24h_count", dupCount);

        if (dupCount > 0) {
            if (!canBypass("DUPLICATE_CONTENT", policies, spamTrust, accountAgeDays)) {
                triggeredRules.add("DUPLICATE_CONTENT");
                signals.put("onnx_skipped", true);
                return buildResult(ModerationDecision.BLOCK, "Duplicate content detected",
                    signals, normalizedText, triggeredRules, "Exact normalized content hash seen within 24h")
                    .withTrustPenalty("SPAM", 10.0, 0.000001);
            }
        }

        // Banned keyword / fuzzy trigram check (cheap SQL before ONNX)
        String matchSql = """
            SELECT EXISTS (
                SELECT 1 FROM banned_word 
                WHERE (tenant_id = ? OR tenant_id = 'GLOBAL')
                  AND word_status = 'ACTIVE'
                  AND (
                      (match_type = 'EXACT_WORD_ONLY' AND ? ~* ('\\y' || keyword || '\\y')) OR
                      (match_type = 'SUBSTRING_ALLOWED' AND (
                          ? ILIKE '%' || keyword || '%' OR 
                          similarity(?, keyword) > (SELECT COALESCE((SELECT trgm_similarity_threshold FROM tenant_config WHERE tenant_id = ?), 0.35))
                      ))
                  )
            )
            """;
        
        Boolean isMatch = jdbcTemplate.queryForObject(matchSql, Boolean.class, 
            request.getTenantId(), normalizedText, normalizedText, normalizedText, request.getTenantId());
            
        signals.put("banned_word_match", isMatch);
        if (Boolean.TRUE.equals(isMatch)) {
            if (!canBypass("BANNED_WORD", policies, spamTrust, accountAgeDays)) {
                triggeredRules.add("BANNED_WORD_MATCH");
                signals.put("onnx_skipped", true);
                return buildResult(ModerationDecision.REVIEW, "Banned keyword or fuzzy match detected",
                    signals, normalizedText, triggeredRules, "Matched active tenant or global banned-word rule")
                    .withTrustPenalty("HARASSMENT", 15.0, 0.000001);
            }
        }

        // Privilege Gating: External URLs require sustained positive interactions, preventing idle recovery loopholes
        if (Pattern.compile("https?://[a-zA-Z0-9\\\\.\\\\-]+").matcher(normalizedText).find()) {
            signals.put("contains_url", true);
            if (!profile.canBypassUrlReview()) {
                if (!canBypass("URL_FILTER", policies, spamTrust, accountAgeDays)) {
                    triggeredRules.add("URL_PRIVILEGE_GATE");
                    signals.put("onnx_skipped", true);
                    return buildResult(ModerationDecision.REVIEW, "Suspicious URL from unverified or low-trust user",
                        signals, normalizedText, triggeredRules, "External URL requires sustained positive interactions (alpha >= 8)")
                        .withTrustPenalty("SPAM", 5.0, 0.000002);
                }
            }
        }

        // Live target concentration: targetUserId lets the synchronous path detect a
        // brigade against a specific user before the async worker's next snapshot.
        // This catches one-shot brigade accounts that never appear in a prior actor sample.
        boolean liveTargetConcentration = false;
        int targetDistinctActors = 0;
        String targetExternalUserId = request.getTargetUserId();
        if (targetExternalUserId != null && !targetExternalUserId.isBlank()) {
            try {
                String targetSql = """
                    SELECT COUNT(DISTINCT user_id) FROM content
                    WHERE tenant_id = ?
                      AND target_external_user_id = ?
                      AND created_at > NOW() - INTERVAL '10 minutes'
                      AND user_id <> ?
                    """;
                Integer cnt = jdbcTemplate.queryForObject(targetSql, Integer.class,
                    request.getTenantId(), targetExternalUserId, userId);
                targetDistinctActors = cnt == null ? 0 : cnt;
            } catch (Exception e) {
                // Fail open: a target-concentration lookup outage must not block legitimate traffic.
                targetDistinctActors = 0;
            }
            signals.put("target_distinct_actors_10m", targetDistinctActors);
            liveTargetConcentration = targetDistinctActors >= 3;
            signals.put("target_concentration_live", liveTargetConcentration);
        }

        // Multi-signal coordination risk (async pre-computed)
        CoordinationScore coordScore = coordinationEngine.getScore(userId, request.getTenantId());
        signals.put("coord_risk_score",        coordScore.getRiskScore());
        signals.put("coord_in_cluster",         coordScore.isInActiveCluster());
        signals.put("coord_freshness_seconds",  coordScore.getFreshnessSeconds());
        signals.put("coord_snapshot_version",   coordScore.getSnapshotVersion());
        signals.put("coord_is_fallback",         coordScore.isDefaultFallback());
        signals.put("coord_is_fresh",            coordScore.isFresh());
        if (!coordScore.isFresh() && !coordScore.isDefaultFallback()) {
            signals.put("coord_stale_fallback", true);
        }
        if (coordScore.getActiveIncidentId() != null) {
            signals.put("coord_incident_id",    coordScore.getActiveIncidentId());
            signals.put("coord_risk_label",     coordScore.getRiskLabel());
        }
        signals.put("coordination_hash_cluster", 0);

        // Evaluate ONNX classifier only after cheap deterministic rules have passed
        com.shhmods.engine.ml.ToxicityResult toxicity = toxicitySupplier != null ? toxicitySupplier.get() : null;
        boolean isToxic = toxicity != null && toxicity.isToxic();
        signals.put("onnx_toxic", isToxic);
        if (toxicity != null) {
            signals.put("onnx_toxicity_score", toxicity.toxicityScore());
            signals.put("onnx_categories", toxicity.categoryScores());
            signals.put("onnx_flagged_categories", toxicity.flaggedCategories());
            signals.put("onnx_inference_time_ms", toxicity.inferenceTimeMs());
        }

        boolean hasCoordinationRisk = coordScore.isElevatedRisk()
            || profile.hasCoordinationRisk()
            || liveTargetConcentration;

        if (hasCoordinationRisk) {
            if (!canBypass("COORDINATION", policies, spamTrust, accountAgeDays)) {
                @SuppressWarnings("unchecked")
                List<String> flagged = (List<String>) signals.get("onnx_flagged_categories");
                boolean isSevere = isToxic && flagged != null && (flagged.contains("threat") || flagged.contains("severe_toxic"));
                String riskLabel = coordScore.getRiskLabel() != null
                    ? coordScore.getRiskLabel() : "TARGETED_BRIGADE";
                if (isSevere) {
                    triggeredRules.add("COORDINATION_SEVERE_ESCALATE");
                    return buildResult(ModerationDecision.ESCALATE,
                        "Coordinated severe threat campaign: " + riskLabel,
                        signals, normalizedText, triggeredRules, "Active fresh coordination cluster + severe ONNX threat")
                        .withTrustPenalty("HARASSMENT", 30.0, 0.0000005);
                }
                String coordReason;
                String confidenceReason;
                if (liveTargetConcentration && !coordScore.isInActiveCluster()) {
                    triggeredRules.add("LIVE_TARGET_CONCENTRATION");
                    coordReason = "Live target concentration: " + targetDistinctActors
                        + " distinct accounts targeting the same user within 10 minutes";
                    confidenceReason = "Synchronous targetUserId concentration threshold (>= 3 actors / 10 min)";
                } else {
                    triggeredRules.add("COORDINATION_REVIEW");
                    coordReason = coordScore.isInActiveCluster()
                        ? "Multi-signal coordination detected: " + riskLabel
                        : "Coordinated posting behavior detected";
                    confidenceReason = "Coordination risk elevated within freshness window";
                }
                return buildResult(ModerationDecision.REVIEW, coordReason,
                    signals, normalizedText, triggeredRules, confidenceReason)
                    .withTrustPenalty("COORDINATION", 25.0, 0.0000005);
            }
        }

        if (isToxic) {
            if (!canBypass("AI_TOXICITY", policies, spamTrust, accountAgeDays)) {
                @SuppressWarnings("unchecked")
                List<String> flagged = (List<String>) signals.get("onnx_flagged_categories");
                String reason = (flagged != null && !flagged.isEmpty() && !(flagged.size() == 1 && flagged.contains("toxic")))
                        ? "AI flagged as toxic (" + String.join(", ", flagged) + ")"
                        : "AI flagged as toxic";

                boolean isSevere = flagged != null && (flagged.contains("threat") || flagged.contains("severe_toxic"));
                Double toxicityScore = (Double) signals.getOrDefault("onnx_toxicity_score", 0.0);

                ModerationDecision decision;
                double penalty;

                // Model abstention: scores in [0.50, 0.80) route to human review instead of hard block
                // If classifier probability is in ambiguous band [0.50, 0.80) and not severe threat:
                // Engine abstains from automated BLOCK and routes to least-restrictive REVIEW
                String confidenceReason;
                if (toxicityScore < 0.80 && !isSevere) {
                    signals.put("model_abstained", true);
                    confidenceReason = "Classifier probability in ambiguous band [0.50, 0.80); routed to human review";
                    signals.put("abstention_reason", confidenceReason);
                    triggeredRules.add("ONNX_ABSTENTION_REVIEW");
                    decision = ModerationDecision.REVIEW;
                    penalty = 5.0;
                } else if (isSevere) {
                    if (coordScore.isElevatedRisk()) {
                        triggeredRules.add("ONNX_SEVERE_COORD_ESCALATE");
                        confidenceReason = "Severe ONNX category with fresh coordination cluster";
                        decision = ModerationDecision.ESCALATE;
                        penalty = 30.0;
                    } else {
                        triggeredRules.add("ONNX_SEVERE_BLOCK");
                        confidenceReason = "Severe ONNX category (threat / severe_toxic) above threshold";
                        decision = ModerationDecision.BLOCK;
                        penalty = 25.0;
                    }
                } else if (profile.isEstablishedPositiveContributor()) {
                    // Established contributors involved in heated arguments receive REVIEW
                    triggeredRules.add("ONNX_CONTRIBUTOR_REVIEW");
                    confidenceReason = "Definite toxicity mitigated to REVIEW for established contributor";
                    decision = ModerationDecision.REVIEW;
                    penalty = 5.0;
                } else if (profile.getHarassment().getScore() < 0.50) {
                    // Repeat harasser with low standing
                    triggeredRules.add("ONNX_REPEAT_HARASSER_BLOCK");
                    confidenceReason = "Definite toxicity from user with depleted harassment trust (< 0.50)";
                    decision = ModerationDecision.BLOCK;
                    penalty = 20.0;
                } else {
                    // Soft-hidden with user appeal prompt for ordinary users
                    signals.put("appeal_prompt_eligible", true);
                    triggeredRules.add("ONNX_TEMPORARY_HIDE");
                    confidenceReason = "Definite toxicity (>= 0.80) soft-hidden with appeal eligibility";
                    decision = ModerationDecision.TEMPORARY_HIDE;
                    penalty = 10.0;
                }

                return buildResult(decision, reason, signals, normalizedText, triggeredRules, confidenceReason)
                    .withTrustPenalty("HARASSMENT", penalty, 0.000001);
            }
        }

        // Provisional monitoring for brand new accounts with high uncertainty
        if (accountAgeDays < 1.0 && profile.getSpam().getConfidence() < 0.35) {
            signals.put("monitoring_recommended", true);
            triggeredRules.add("PROVISIONAL_NEW_USER_MONITOR");
            return buildResult(ModerationDecision.ALLOW_WITH_MONITORING,
                "Passed checks (provisional new user monitoring)", signals, normalizedText, triggeredRules,
                "New account (< 1 day) with low evidence confidence (< 0.35)")
                .withPositiveObservation(1.0);
        }

        // Reward clean, legitimate participation to build sustained trust
        triggeredRules.add("CLEAN_ALLOW");
        return buildResult(ModerationDecision.ALLOW, "Passed all checks", signals, normalizedText, triggeredRules,
            "No policy, toxicity, or coordination triggers")
            .withPositiveObservation(1.0);
    }

    private DecisionResult buildResult(ModerationDecision decision, String reason, Map<String, Object> signals,
                                       String normalizedText, List<String> triggeredRules, String confidenceReason) {
        DecisionResult result = new DecisionResult(decision, reason, signals, 1, normalizedText, triggeredRules, confidenceReason);
        signals.put("policy_version", 1);
        signals.put("triggered_rules", triggeredRules);
        signals.put("reversible", result.isReversible());
        signals.put("appeal_eligible", result.isAppealEligible());
        if (confidenceReason != null) {
            signals.put("confidence_reason", confidenceReason);
        }
        return result;
    }
}

