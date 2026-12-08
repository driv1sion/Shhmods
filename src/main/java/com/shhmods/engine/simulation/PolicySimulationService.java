package com.shhmods.engine.simulation;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;

/**
 * Deterministic policy replay engine for counterfactual simulation.
 *
 * <h2>Design Principles</h2>
 * <ul>
 *   <li><strong>Signal extraction ≠ policy evaluation:</strong> The engine reads
 *       pre-recorded {@code moderation_event.signals} (a self-contained JSONB snapshot)
 *       rather than re-running ML inference or making live trust queries.</li>
 *   <li><strong>Zero database mutation:</strong> No rows are written to the production
 *       ledger during a simulation. Results are summarised in-memory and then written
 *       to {@code policy_simulation_run} as an audit record only.</li>
 *   <li><strong>Deterministic:</strong> Given the same set of historical signals and the
 *       same candidate policy, the replay always produces the same decision. This makes
 *       the simulation auditable and reproducible.</li>
 *   <li><strong>Streamed evaluation:</strong> Events are fetched in pages of 500 to
 *       avoid loading millions of rows into memory at once.</li>
 * </ul>
 *
 * <h2>Supported Timeframe Labels</h2>
 * <ul>
 *   <li>{@code LAST_1_HOUR}</li>
 *   <li>{@code LAST_24_HOURS}</li>
 *   <li>{@code LAST_7_DAYS}</li>
 *   <li>{@code LAST_30_DAYS}</li>
 * </ul>
 */
@Service
public class PolicySimulationService {

    private static final Logger logger = LoggerFactory.getLogger(PolicySimulationService.class);

    /** Maximum events replayed per simulation to prevent memory/time blowout. */
    static final int MAX_EVENTS = 10_000;

    /** Maximum sample changed events returned in the result payload. */
    static final int MAX_SAMPLE_EVENTS = 10;

    /** Page size for streaming historical events. */
    static final int PAGE_SIZE = 500;

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public PolicySimulationService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    // ══════════════════════════════════════════════════════════════════════════════
    // PUBLIC: Run simulation
    // ══════════════════════════════════════════════════════════════════════════════

    /**
     * Replays historical events against a candidate policy and returns a full simulation
     * result with transition matrix, workload delta, and sample changed events.
     *
     * @param tenantId       tenant scope for event lookup
     * @param candidatePolicy policy configuration to evaluate
     * @param timeframeLabel  one of LAST_1_HOUR, LAST_24_HOURS, LAST_7_DAYS, LAST_30_DAYS
     * @return {@link SimulationResult} — never null
     */
    public SimulationResult simulate(String tenantId, PolicyConfig candidatePolicy, String timeframeLabel) {
        long startMs = System.currentTimeMillis();
        logger.info("PolicySimulationService [{}]: starting simulation over {}", tenantId, timeframeLabel);

        String interval = resolveInterval(timeframeLabel);

        // Counters
        int eventsReplayed = 0;
        int decisionsChanged = 0;
        Map<String, Integer> transitionMatrix = new LinkedHashMap<>();
        List<Map<String, Object>> sampleChangedEvents = new ArrayList<>();

        // Track original REVIEW/BLOCK decisions for workload delta calculation
        int originalReviewCount = 0;
        int candidateReviewCount = 0;
        int originalBlockCount = 0;
        int candidateBlockCount = 0;

        try {
            // ── Stream historical events in pages ─────────────────────────────────
            int offset = 0;
            while (eventsReplayed < MAX_EVENTS) {
                String sql = """
                    SELECT id::text AS event_id,
                           decision AS original_decision,
                           signals,
                           normalized_text,
                           created_at
                    FROM moderation_event
                    WHERE tenant_id = ?
                      AND created_at > NOW() - INTERVAL '%s'
                    ORDER BY created_at DESC
                    LIMIT ? OFFSET ?
                    """.formatted(interval);

                List<Map<String, Object>> page = jdbcTemplate.queryForList(
                    sql, tenantId, PAGE_SIZE, offset);

                if (page.isEmpty()) break;

                for (Map<String, Object> row : page) {
                    if (eventsReplayed >= MAX_EVENTS) break;
                    eventsReplayed++;

                    String originalDecision = (String) row.get("original_decision");
                    String signalsJson = row.get("signals") != null ? row.get("signals").toString() : "{}";

                    Map<String, Object> signals = parseSignals(signalsJson);
                    String candidateDecision = replayDecision(signals, candidatePolicy);

                    // Count for workload delta
                    if ("REVIEW".equals(originalDecision))   originalReviewCount++;
                    if ("BLOCK".equals(originalDecision))    originalBlockCount++;
                    if ("REVIEW".equals(candidateDecision))  candidateReviewCount++;
                    if ("BLOCK".equals(candidateDecision))   candidateBlockCount++;

                    // Record transition if decision changed
                    if (!originalDecision.equals(candidateDecision)) {
                        decisionsChanged++;
                        String key = originalDecision + "->" + candidateDecision;
                        transitionMatrix.merge(key, 1, Integer::sum);

                        // Collect representative samples
                        if (sampleChangedEvents.size() < MAX_SAMPLE_EVENTS) {
                            sampleChangedEvents.add(buildSampleEvent(row, originalDecision,
                                candidateDecision, signals));
                        }
                    }
                }

                offset += page.size();
                if (page.size() < PAGE_SIZE) break; // last page
            }

            // ── Derive aggregate metrics ───────────────────────────────────────────
            double estimatedFpReduction = computeFpReduction(
                originalBlockCount, candidateBlockCount, eventsReplayed);

            // Queue workload delta per hour: scale to 1-hour rate
            double hoursInWindow = resolveHours(timeframeLabel);
            double reviewDelta = (candidateReviewCount - originalReviewCount) / Math.max(hoursInWindow, 1.0);

            long durationMs = System.currentTimeMillis() - startMs;

            // ── Persist simulation run as audit record ─────────────────────────────
            String runId = persistSimulationRun(tenantId, candidatePolicy, timeframeLabel,
                eventsReplayed, decisionsChanged, estimatedFpReduction, reviewDelta,
                transitionMatrix, sampleChangedEvents, (int) durationMs);

            logger.info("PolicySimulationService [{}]: {} events replayed, {} changed ({:.1f}%) in {}ms",
                tenantId, eventsReplayed, decisionsChanged,
                eventsReplayed > 0 ? 100.0 * decisionsChanged / eventsReplayed : 0.0, durationMs);

            return SimulationResult.success(runId, tenantId, timeframeLabel,
                eventsReplayed, decisionsChanged, transitionMatrix,
                estimatedFpReduction, reviewDelta, sampleChangedEvents, durationMs);

        } catch (Exception e) {
            logger.error("PolicySimulationService [{}]: simulation failed", tenantId, e);
            return SimulationResult.failure(tenantId, e.getMessage());
        }
    }

    // ══════════════════════════════════════════════════════════════════════════════
    // PRIVATE: Deterministic replay
    // ══════════════════════════════════════════════════════════════════════════════

    /**
     * Re-evaluates a historical signal snapshot against the candidate policy.
     *
     * <p>This method is <em>pure</em> (no DB calls, no side effects). Given the same
     * signals and policy it always returns the same decision.</p>
     *
     * @param signals         the self-contained signal snapshot from {@code moderation_event.signals}
     * @param policy          the candidate policy to evaluate
     * @return the decision string (e.g., "ALLOW", "REVIEW", "BLOCK", "THROTTLE")
     */
    public static String replayDecision(Map<String, Object> signals, PolicyConfig policy) {

        // ── 1. Trust gate ─────────────────────────────────────────────────────────
        double spamTrust = signals.containsKey("trust_spam_score")
            ? getDouble(signals, "trust_spam_score", 1.0) * 100.0
            : getDouble(signals, "spam_trust", 100.0);
        double spamTrustNorm = getDouble(signals, "trust_spam_score", 1.0) * 100.0;
        // Use whichever representation is present
        double effectiveSpamTrust = spamTrust > 0 ? spamTrust : spamTrustNorm;
        double spamConfidence = getDouble(signals, "trust_spam_confidence", 0.0);

        boolean lowTrust = effectiveSpamTrust < policy.getMinSpamTrustToAllow()
            && spamConfidence > 0.45;
        if (lowTrust) return "BLOCK";

        // ── 2. Burst rate ─────────────────────────────────────────────────────────
        int burst = getInt(signals, "burst_1m", 0);
        if (burst >= policy.getBurstLimit()) return "THROTTLE";

        // ── 3. Duplicate content ───────────────────────────────────────────────────
        int dupCount = getInt(signals, "duplicate_24h_count", 0);
        if (dupCount > 0) return "BLOCK";

        // ── 4. Coordination risk ───────────────────────────────────────────────────
        double coordRisk = getDouble(signals, "coord_risk_score", 0.0);
        boolean inCluster = getBool(signals, "coord_in_cluster", false);
        int hashCluster = getInt(signals, "coordination_hash_cluster", 0);
        boolean coordRisky = (inCluster && coordRisk >= policy.getCoordinationRiskThreshold())
            || hashCluster >= 2;
        if (coordRisky) return "REVIEW";

        // ── 5. Banned word ────────────────────────────────────────────────────────
        boolean bannedWord = getBool(signals, "banned_word_match", false);
        if (bannedWord) return "REVIEW";

        // ── 6. URL privilege gating ───────────────────────────────────────────────
        boolean containsUrl = getBool(signals, "contains_url", false);
        if (containsUrl && policy.isEnableUrlPrivilegeGating()) {
            double accountAgeDays = getDouble(signals, "account_age_days", 0.0);
            boolean hasUrlPrivilege = effectiveSpamTrust >= 80.0 && spamConfidence >= 0.55;
            if (!hasUrlPrivilege && accountAgeDays < policy.getMinAccountAgeDaysForUrl()) {
                return "REVIEW";
            }
        }

        // ── 7. AI toxicity ────────────────────────────────────────────────────────
        boolean isToxic = getBool(signals, "onnx_toxic", false);
        if (isToxic) {
            double toxicityScore = getDouble(signals, "onnx_toxicity_score", 0.0);
            @SuppressWarnings("unchecked")
            List<String> flagged = (List<String>) signals.getOrDefault("onnx_flagged_categories", List.of());
            boolean isSevere = flagged.contains("threat") || flagged.contains("severe_toxic");

            if (isSevere && policy.isBlockOnSevereToxicity()) return "BLOCK";

            // Established contributor gate
            double harassScore = getDouble(signals, "trust_harassment_score", 1.0);
            double harassConf = getDouble(signals, "trust_harassment_confidence", 0.0);
            boolean isEstablished = harassScore >= 0.75 && harassConf >= 0.60;

            if (toxicityScore >= policy.getToxicityBlockThreshold()) {
                if (isEstablished && policy.isApplyLeastRestrictiveForContributors()) {
                    return "REVIEW";
                }
                return harassScore < 0.50 ? "BLOCK" : "REVIEW";
            }
            if (toxicityScore >= policy.getToxicityFlagThreshold()) {
                return "REVIEW";
            }
        }

        return "ALLOW";
    }

    // ══════════════════════════════════════════════════════════════════════════════
    // PRIVATE: Helpers
    // ══════════════════════════════════════════════════════════════════════════════

    private Map<String, Object> parseSignals(String json) {
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception e) {
            return Map.of();
        }
    }

    private Map<String, Object> buildSampleEvent(Map<String, Object> row, String originalDecision,
                                                  String candidateDecision, Map<String, Object> signals) {
        Map<String, Object> sample = new LinkedHashMap<>();
        sample.put("event_id",           row.get("event_id"));
        sample.put("original_decision",  originalDecision);
        sample.put("candidate_decision", candidateDecision);
        sample.put("normalized_text",    truncate((String) row.get("normalized_text"), 120));
        sample.put("onnx_toxicity_score", signals.getOrDefault("onnx_toxicity_score", 0.0));
        sample.put("spam_trust",          signals.getOrDefault("spam_trust", 0.0));
        sample.put("coord_risk_score",    signals.getOrDefault("coord_risk_score", 0.0));
        sample.put("created_at",          row.get("created_at") != null ? row.get("created_at").toString() : null);
        return sample;
    }

    /**
     * Estimates false-positive reduction: compares original block rate vs. candidate block rate.
     * A lower block rate under the candidate policy suggests fewer false positives (but also
     * potentially fewer true positives — administrators must review the transition matrix).
     */
    private double computeFpReduction(int originalBlocks, int candidateBlocks, int total) {
        if (total == 0) return 0.0;
        double originalBlockRate = (double) originalBlocks / total;
        double candidateBlockRate = (double) candidateBlocks / total;
        // Positive reduction means fewer blocks (potentially fewer false positives)
        return Math.max(-1.0, Math.min(1.0, originalBlockRate - candidateBlockRate));
    }

    private String persistSimulationRun(String tenantId, PolicyConfig policy, String timeframeLabel,
                                        int eventsReplayed, int decisionsChanged,
                                        double fpReduction, double queueDelta,
                                        Map<String, Integer> matrix,
                                        List<Map<String, Object>> samples, int durationMs) {
        try {
            String policyJson    = objectMapper.writeValueAsString(policy);
            String matrixJson    = objectMapper.writeValueAsString(matrix);
            String samplesJson   = objectMapper.writeValueAsString(samples);

            String sql = """
                INSERT INTO policy_simulation_run
                  (tenant_id, candidate_policy, timeframe_label, events_replayed, decisions_changed,
                   estimated_fp_reduction, queue_workload_delta, transition_matrix,
                   sample_changed_events, duration_ms)
                VALUES (?, ?::jsonb, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?)
                RETURNING run_id::text
                """;

            String runId = jdbcTemplate.queryForObject(sql, String.class,
                tenantId, policyJson, timeframeLabel, eventsReplayed, decisionsChanged,
                fpReduction, queueDelta, matrixJson, samplesJson, durationMs);
            return runId != null ? runId : UUID.randomUUID().toString();
        } catch (Exception e) {
            logger.warn("Could not persist simulation run: {}", e.getMessage());
            return UUID.randomUUID().toString();
        }
    }

    private static String resolveInterval(String timeframeLabel) {
        return switch (timeframeLabel != null ? timeframeLabel.toUpperCase() : "") {
            case "LAST_1_HOUR"   -> "1 hour";
            case "LAST_7_DAYS"   -> "7 days";
            case "LAST_30_DAYS"  -> "30 days";
            default              -> "24 hours";  // LAST_24_HOURS
        };
    }

    private static double resolveHours(String timeframeLabel) {
        return switch (timeframeLabel != null ? timeframeLabel.toUpperCase() : "") {
            case "LAST_1_HOUR"   -> 1.0;
            case "LAST_7_DAYS"   -> 168.0;
            case "LAST_30_DAYS"  -> 720.0;
            default              -> 24.0;
        };
    }

    static double getDouble(Map<String, Object> m, String key, double defaultVal) {
        Object v = m.get(key);
        if (v == null) return defaultVal;
        try { return ((Number) v).doubleValue(); } catch (ClassCastException e) { return defaultVal; }
    }

    static int getInt(Map<String, Object> m, String key, int defaultVal) {
        Object v = m.get(key);
        if (v == null) return defaultVal;
        try { return ((Number) v).intValue(); } catch (ClassCastException e) { return defaultVal; }
    }

    static boolean getBool(Map<String, Object> m, String key, boolean defaultVal) {
        Object v = m.get(key);
        if (v == null) return defaultVal;
        if (v instanceof Boolean b) return b;
        return Boolean.parseBoolean(v.toString());
    }

    private static String truncate(String s, int maxLen) {
        if (s == null) return null;
        return s.length() <= maxLen ? s : s.substring(0, maxLen) + "…";
    }
}
