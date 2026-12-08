package com.shhmods.engine.coordination;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;

/**
 * Multi-signal coordination detection engine.
 *
 * <h2>Design Principles</h2>
 * <ul>
 *   <li><strong>Modular signals:</strong> Each signal (temporal, semantic, target, cohort)
 *       is computed independently and combined via configurable weights.</li>
 *   <li><strong>Time-decayed edge weights:</strong> {@code W_ij(t) = Σ s_k · e^(-λ(t-t_k))}
 *       so that old coordination evidence naturally fades without manual cleanup.</li>
 *   <li><strong>False-positive safeguards:</strong> Legitimate synchronised events
 *       (live sports, announcements) have high actor counts but diverse targets.
 *       The {@code targetConcentration} signal distinguishes them from genuine attacks.</li>
 *   <li><strong>Graceful degradation:</strong> All DB calls are guarded with try-catch;
 *       if the engine is unavailable the caller receives a safe default score.</li>
 * </ul>
 *
 * <h2>Signal Weights</h2>
 * <pre>
 *   temporal_signal   × 0.30  (burst surge of distinct actors)
 *   target_signal     × 0.35  (concentration on a single target)
 *   semantic_signal   × 0.20  (paraphrased message similarity)
 *   cohort_signal     × 0.15  (new-account co-creation window)
 * </pre>
 */
@Service
public class CoordinationEngine {

    private static final Logger logger = LoggerFactory.getLogger(CoordinationEngine.class);

    // ── Configurable thresholds ───────────────────────────────────────────────────
    /** Burst window evaluated for temporal coordination (seconds). */
    static final int BURST_WINDOW_SECONDS = 60;

    /** Minimum distinct actors in a burst to trigger analysis. */
    static final int MIN_BURST_ACTORS = 3;

    /** Composite score threshold above which an incident is recorded. */
    static final double INCIDENT_THRESHOLD = 0.65;

    /** Target concentration above which the false-positive safeguard is bypassed. */
    static final double HIGH_CONCENTRATION_THRESHOLD = 0.75;

    /** Semantic similarity above which paraphrased coordination is suspected. */
    static final double SEMANTIC_SIMILARITY_THRESHOLD = 0.60;

    /** Cohort window for account creation clustering (seconds = 24 h). */
    static final long COHORT_WINDOW_SECONDS = 86_400;

    /** Signal weights — must sum to 1.0. */
    static final double W_TEMPORAL = 0.30;
    static final double W_TARGET   = 0.35;
    static final double W_SEMANTIC = 0.20;
    static final double W_COHORT   = 0.15;

    /** Edge decay constant (λ). With λ=0.000002, a signal halves in ~96 hours. */
    static final double DECAY_LAMBDA = 0.000002;

    // ─────────────────────────────────────────────────────────────────────────────

    private final java.util.concurrent.atomic.AtomicLong lastAnalysisEpoch = new java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis());
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public CoordinationEngine(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    public long getLastAnalysisEpoch() {
        return lastAnalysisEpoch.get();
    }

    // ══════════════════════════════════════════════════════════════════════════════
    // PUBLIC: Synchronous path — used by DecisionEngine for real-time gating
    // ══════════════════════════════════════════════════════════════════════════════

    /**
     * Returns the most recent coordination risk score for a user.
     *
     * <p>Queries the pre-computed {@code coordination_incident} table so the
     * synchronous request path is never blocked by expensive graph computation.</p>
     *
     * @param userId   the internal user ID to look up
     * @param tenantId tenant scope
     * @return a {@link CoordinationScore} — never null; falls back to a safe default
     */
    public CoordinationScore getScore(Long userId, String tenantId) {
        try {
            // 1. Fetch freshness metadata
            String metaSql = """
                SELECT last_computed_at, snapshot_version
                FROM coordination_snapshot_meta
                WHERE tenant_id = ?
                """;
            List<Map<String, Object>> metaRows = jdbcTemplate.queryForList(metaSql, tenantId);
            if (metaRows.isEmpty()) {
                return CoordinationScore.safeDefault(0L);
            }
            Map<String, Object> meta = metaRows.get(0);
            java.sql.Timestamp lastComputed = (java.sql.Timestamp) meta.get("last_computed_at");
            long snapshotVersion = ((Number) meta.get("snapshot_version")).longValue();
            long freshnessSeconds = lastComputed == null ? -1 :
                Instant.now().getEpochSecond() - lastComputed.toInstant().getEpochSecond();

            // 2. Find most recent non-expired incident involving this user (as actor or target)
            String incidentSql = """
                SELECT incident_id::text, composite_score, inferred_risk_label, target_user_id,
                       actor_sample, is_false_positive_candidate
                FROM coordination_incident
                WHERE tenant_id = ?
                  AND expires_at > NOW()
                  AND is_false_positive_candidate = FALSE
                  AND (target_user_id = ? OR actor_sample @> ?::jsonb)
                ORDER BY composite_score DESC, detected_at DESC
                LIMIT 1
                """;

            String actorJson = "[" + userId + "]";
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                incidentSql, tenantId, userId, actorJson);

            if (rows.isEmpty()) {
                return CoordinationScore.of(0.0, false, freshnessSeconds, snapshotVersion,
                    lastComputed != null ? lastComputed.toInstant() : Instant.now(), null, null);
            }

            Map<String, Object> row = rows.get(0);
            double score = ((Number) row.get("composite_score")).doubleValue();
            String incidentId = (String) row.get("incident_id");
            String riskLabel = (String) row.get("inferred_risk_label");

            return CoordinationScore.of(score, true, freshnessSeconds, snapshotVersion,
                lastComputed != null ? lastComputed.toInstant() : Instant.now(), incidentId, riskLabel);

        } catch (DataAccessException e) {
            logger.warn("Could not fetch coordination score for user {}: {}", userId, e.getMessage());
            return CoordinationScore.safeDefault(0L);
        }
    }

    // ══════════════════════════════════════════════════════════════════════════════
    // PUBLIC: Async batch path — called by CoordinationWorker on a schedule
    // ══════════════════════════════════════════════════════════════════════════════

    /**
     * Runs the full multi-signal coordination analysis for all tenants.
     *
     * <p>Steps:</p>
     * <ol>
     *   <li>Identify burst windows: groups of ≥3 distinct accounts acting within 60s.</li>
     *   <li>For each burst window, compute signal components.</li>
     *   <li>Calculate composite score via weighted sum.</li>
     *   <li>Persist incidents that exceed the threshold.</li>
     *   <li>Update time-decayed pairwise edge weights.</li>
     *   <li>Update {@code coordination_snapshot_meta} with freshness metadata.</li>
     * </ol>
     */
    public void runAnalysis() {
        logger.info("CoordinationEngine: starting multi-signal analysis run");
        List<String> tenants = getActiveTenants();

        int totalIncidents = 0;
        for (String tenantId : tenants) {
            try {
                int incidents = analyseForTenant(tenantId);
                totalIncidents += incidents;
                updateSnapshotMeta(tenantId, incidents);
            } catch (Exception e) {
                logger.error("CoordinationEngine: analysis failed for tenant {}", tenantId, e);
            }
        }
        lastAnalysisEpoch.set(System.currentTimeMillis());
        logger.info("CoordinationEngine: analysis complete — {} incident(s) recorded", totalIncidents);
    }

    /**
     * Runs the coordination analysis for a single tenant on demand.
     *
     * <p>Unlike {@link #runAnalysis()}, this does not require the tenant to be
     * present in {@code tenant_config}. Used by the admin refresh endpoint and by
     * live adversarial benchmarks that provision isolated tenants.</p>
     *
     * @param tenantId tenant scope to analyse
     */
    public void runAnalysisForTenant(String tenantId) {
        logger.info("CoordinationEngine: starting single-tenant analysis for {}", tenantId);
        int incidents = analyseForTenant(tenantId);
        updateSnapshotMeta(tenantId, incidents);
        lastAnalysisEpoch.set(System.currentTimeMillis());
        logger.info("CoordinationEngine: analysis complete for {} — {} incident(s) recorded", tenantId, incidents);
    }

    // ══════════════════════════════════════════════════════════════════════════════
    // PRIVATE: Signal computation
    // ══════════════════════════════════════════════════════════════════════════════

    private int analyseForTenant(String tenantId) {
        // ── Step 1: Identify burst windows ────────────────────────────────────────
        String burstSql = """
            WITH recent_content AS (
                SELECT user_id,
                       content_text,
                       created_at,
                       date_trunc('minute', created_at) AS window_minute
                FROM content
                WHERE tenant_id = ?
                  AND created_at > NOW() - INTERVAL '10 minutes'
            ),
            burst_windows AS (
                SELECT window_minute,
                       COUNT(DISTINCT user_id) AS distinct_actors,
                       COUNT(*) AS total_messages,
                       array_agg(DISTINCT user_id ORDER BY user_id) AS actor_ids,
                       array_agg(content_text ORDER BY created_at) AS texts
                FROM recent_content
                GROUP BY window_minute
                HAVING COUNT(DISTINCT user_id) >= ?
            )
            SELECT window_minute, distinct_actors, total_messages, actor_ids, texts
            FROM burst_windows
            ORDER BY distinct_actors DESC
            LIMIT 20
            """;

        List<Map<String, Object>> burstWindows;
        try {
            burstWindows = jdbcTemplate.queryForList(burstSql, tenantId, MIN_BURST_ACTORS);
        } catch (DataAccessException e) {
            logger.warn("CoordinationEngine: burst query failed for tenant {}: {}", tenantId, e.getMessage());
            return 0;
        }

        int incidentsCreated = 0;
        for (Map<String, Object> window : burstWindows) {
            try {
                incidentsCreated += evaluateBurstWindow(tenantId, window);
            } catch (Exception e) {
                logger.warn("CoordinationEngine: burst window evaluation failed", e);
            }
        }

        // ── Step 2: Targeted-burst evaluation (isolates brigading actors from benign traffic) ──
        String targetedSql = """
            SELECT target_external_user_id,
                   COUNT(DISTINCT user_id) AS distinct_actors,
                   array_agg(DISTINCT user_id ORDER BY user_id) AS actor_ids,
                   array_agg(content_text ORDER BY created_at) AS texts
            FROM content
            WHERE tenant_id = ?
              AND target_external_user_id IS NOT NULL
              AND created_at > NOW() - INTERVAL '10 minutes'
            GROUP BY target_external_user_id
            HAVING COUNT(DISTINCT user_id) >= ?
            ORDER BY distinct_actors DESC
            LIMIT 10
            """;
        try {
            List<Map<String, Object>> targetedClusters = jdbcTemplate.queryForList(targetedSql, tenantId, MIN_BURST_ACTORS);
            for (Map<String, Object> cluster : targetedClusters) {
                incidentsCreated += evaluateTargetedCluster(tenantId, cluster);
            }
        } catch (DataAccessException e) {
            logger.warn("CoordinationEngine: targeted cluster query failed for tenant {}: {}", tenantId, e.getMessage());
        }

        return incidentsCreated;
    }

    private int evaluateTargetedCluster(String tenantId, Map<String, Object> cluster) {
        int distinctActors = ((Number) cluster.get("distinct_actors")).intValue();
        List<Long> actorIds = extractLongArray(cluster.get("actor_ids"));
        if (actorIds.isEmpty()) return 0;
        List<String> texts = extractStringArray(cluster.get("texts"));

        double temporalSignal = Math.min(distinctActors / 20.0, 1.0);
        double targetConcentration = 1.0;
        double maxSemanticSimilarity = computeMaxSemanticSimilarity(texts);
        double cohortOverlapRatio = computeCohortOverlapRatio(actorIds);

        double compositeScore = (W_TEMPORAL * temporalSignal)
                              + (W_TARGET   * targetConcentration)
                              + (W_SEMANTIC * maxSemanticSimilarity)
                              + (W_COHORT   * cohortOverlapRatio);

        if (compositeScore < INCIDENT_THRESHOLD) {
            return 0;
        }

        String riskLabel = inferRiskLabel(targetConcentration, maxSemanticSimilarity, cohortOverlapRatio);
        String recommendedAction = compositeScore >= 0.85 ? "RATE_LIMIT_CLUSTER" : "QUEUE_REVIEW";
        List<Long> actorSample = actorIds.size() > 100 ? actorIds.subList(0, 100) : actorIds;
        String actorSampleJson;
        try {
            actorSampleJson = objectMapper.writeValueAsString(actorSample);
        } catch (JsonProcessingException e) {
            actorSampleJson = "[]";
        }

        jdbcTemplate.update("""
            INSERT INTO coordination_incident
              (tenant_id, burst_window_seconds, distinct_actors, target_user_id,
               target_concentration, max_semantic_similarity, cohort_overlap_ratio,
               inferred_risk_label, composite_score, recommended_action,
               actor_sample, is_false_positive_candidate)
            VALUES (?, ?, ?, NULL, ?, ?, ?, ?, ?, ?, ?::jsonb, FALSE)
            """,
            tenantId, BURST_WINDOW_SECONDS, distinctActors,
            round4(targetConcentration), round4(maxSemanticSimilarity), round4(cohortOverlapRatio),
            riskLabel, round4(compositeScore), recommendedAction, actorSampleJson);

        updateEdgeWeights(tenantId, actorIds, temporalSignal, maxSemanticSimilarity,
            targetConcentration, cohortOverlapRatio);
        return 1;
    }

    private List<Long> extractLongArray(Object rawArray) {
        List<Long> list = new ArrayList<>();
        try {
            if (rawArray instanceof java.sql.Array sqlArray) {
                Object[] arr = (Object[]) sqlArray.getArray();
                for (Object o : arr) list.add(((Number) o).longValue());
            }
        } catch (Exception ignored) {}
        return list;
    }

    private List<String> extractStringArray(Object rawArray) {
        List<String> list = new ArrayList<>();
        try {
            if (rawArray instanceof java.sql.Array sqlArray) {
                Object[] arr = (Object[]) sqlArray.getArray();
                for (Object o : arr) if (o != null) list.add(o.toString());
            }
        } catch (Exception ignored) {}
        return list;
    }

    @SuppressWarnings("unchecked")
    private int evaluateBurstWindow(String tenantId, Map<String, Object> window) {
        int distinctActors = ((Number) window.get("distinct_actors")).intValue();

        // actor_ids comes back as a java.sql.Array from JDBC
        List<Long> actorIds = new ArrayList<>();
        try {
            Object rawArray = window.get("actor_ids");
            if (rawArray instanceof java.sql.Array sqlArray) {
                Object[] arr = (Object[]) sqlArray.getArray();
                for (Object o : arr) actorIds.add(((Number) o).longValue());
            }
        } catch (Exception e) {
            logger.debug("Could not parse actor_ids array: {}", e.getMessage());
            return 0;
        }

        List<String> texts = new ArrayList<>();
        try {
            Object rawTexts = window.get("texts");
            if (rawTexts instanceof java.sql.Array sqlArray) {
                Object[] arr = (Object[]) sqlArray.getArray();
                for (Object o : arr) if (o != null) texts.add(o.toString());
            }
        } catch (Exception e) {
            logger.debug("Could not parse texts array: {}", e.getMessage());
        }

        // ── Signal 1: Temporal burst (normalized by burst capacity) ───────────────
        // Score = min(distinctActors / 20, 1.0) — 20 actors = full temporal signal
        double temporalSignal = Math.min(distinctActors / 20.0, 1.0);

        // ── Signal 2: Target concentration ───────────────────────────────────────
        double targetConcentration = computeTargetConcentration(tenantId, actorIds);

        // ── Signal 3: Semantic similarity (pairwise character-trigram) ────────────
        double maxSemanticSimilarity = computeMaxSemanticSimilarity(texts);

        // ── Signal 4: Account creation cohort overlap ─────────────────────────────
        double cohortOverlapRatio = computeCohortOverlapRatio(actorIds);

        // ── Composite score ────────────────────────────────────────────────────────
        double compositeScore = (W_TEMPORAL * temporalSignal)
                              + (W_TARGET   * targetConcentration)
                              + (W_SEMANTIC * maxSemanticSimilarity)
                              + (W_COHORT   * cohortOverlapRatio);

        // ── False-positive safeguard: legitimate events have diverse targets ───────
        boolean isFalsePositiveCandidate = targetConcentration < 0.30 && distinctActors >= 10;

        logger.debug("Burst: actors={}, temporal={:.3f}, target={:.3f}, semantic={:.3f}, cohort={:.3f}, composite={:.3f}, fp={}",
            distinctActors, temporalSignal, targetConcentration, maxSemanticSimilarity, cohortOverlapRatio,
            compositeScore, isFalsePositiveCandidate);

        if (compositeScore < INCIDENT_THRESHOLD && !isFalsePositiveCandidate) {
            // Update edges even if no incident is created
            updateEdgeWeights(tenantId, actorIds, temporalSignal, maxSemanticSimilarity,
                targetConcentration, cohortOverlapRatio);
            return 0;
        }

        // ── Determine inferred risk label ─────────────────────────────────────────
        String riskLabel = inferRiskLabel(targetConcentration, maxSemanticSimilarity, cohortOverlapRatio);
        String recommendedAction = compositeScore >= 0.85 ? "RATE_LIMIT_CLUSTER" : "QUEUE_REVIEW";

        // ── Find most targeted user ───────────────────────────────────────────────
        Long targetUserId = findMostTargetedUser(tenantId, actorIds);

        // ── Persist incident ──────────────────────────────────────────────────────
        List<Long> actorSample = actorIds.size() > 10 ? actorIds.subList(0, 10) : actorIds;
        String actorSampleJson;
        try {
            actorSampleJson = objectMapper.writeValueAsString(actorSample);
        } catch (JsonProcessingException e) {
            actorSampleJson = "[]";
        }

        String insertSql = """
            INSERT INTO coordination_incident
              (tenant_id, burst_window_seconds, distinct_actors, target_user_id,
               target_concentration, max_semantic_similarity, cohort_overlap_ratio,
               inferred_risk_label, composite_score, recommended_action,
               actor_sample, is_false_positive_candidate)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?)
            """;

        jdbcTemplate.update(insertSql,
            tenantId, BURST_WINDOW_SECONDS, distinctActors, targetUserId,
            round4(targetConcentration), round4(maxSemanticSimilarity), round4(cohortOverlapRatio),
            riskLabel, round4(compositeScore), recommendedAction,
            actorSampleJson, isFalsePositiveCandidate);

        // ── Update pairwise edge weights ──────────────────────────────────────────
        updateEdgeWeights(tenantId, actorIds, temporalSignal, maxSemanticSimilarity,
            targetConcentration, cohortOverlapRatio);

        logger.info("CoordinationEngine [{}]: incident recorded — {} actors, score={:.3f}, label={}",
            tenantId, distinctActors, compositeScore, riskLabel);
        return 1;
    }

    /**
     * Target concentration: fraction of burst actors who all targeted the same user.
     * Query counts how many actors' recent content was flagged against a single target.
     */
    private double computeTargetConcentration(String tenantId, List<Long> actorIds) {
        if (actorIds.isEmpty()) return 0.0;
        try {
            // 1. Check explicit target_external_user_id convergence across recent content
            String contentTargetSql = """
                SELECT MAX(cnt) AS max_convergence
                FROM (
                    SELECT target_external_user_id, COUNT(DISTINCT user_id) AS cnt
                    FROM content
                    WHERE tenant_id = ?
                      AND target_external_user_id IS NOT NULL
                      AND created_at > NOW() - INTERVAL '5 minutes'
                    GROUP BY target_external_user_id
                ) t
                """;
            Integer targetConvergence = jdbcTemplate.queryForObject(contentTargetSql, Integer.class, tenantId);
            if (targetConvergence != null && targetConvergence > 0) {
                return Math.min(targetConvergence.doubleValue() / actorIds.size(), 1.0);
            }

            // 2. Fallback: Count flags raised by burst actors against any single target within the window
            String sql = """
                WITH burst_flags AS (
                    SELECT cf.content_id, c.user_id AS target_id, c.user_id AS poster
                    FROM content_flag cf
                    JOIN content c ON cf.content_id = c.content_id
                    WHERE c.tenant_id = ?
                      AND cf.flagged_at > NOW() - INTERVAL '5 minutes'
                )
                SELECT MAX(cnt) AS max_convergence
                FROM (
                    SELECT target_id, COUNT(DISTINCT poster) AS cnt
                    FROM burst_flags
                    GROUP BY target_id
                ) t
                """;
            Integer maxConvergence = jdbcTemplate.queryForObject(sql, Integer.class, tenantId);
            if (maxConvergence == null || maxConvergence == 0) return 0.0;
            return Math.min(maxConvergence.doubleValue() / actorIds.size(), 1.0);
        } catch (DataAccessException e) {
            return 0.0;
        }
    }

    /**
     * Semantic similarity: maximum pairwise character-trigram Jaccard similarity
     * across burst messages. Detects paraphrased coordination without identical hashes.
     *
     * <p>Uses a pure Java trigram implementation — no DB round-trip in the hot path.</p>
     */
    static double computeMaxSemanticSimilarity(List<String> texts) {
        if (texts == null || texts.size() < 2) return 0.0;
        double max = 0.0;
        // Limit to first 20 texts to bound O(n²) comparison
        List<String> sample = texts.size() > 20 ? texts.subList(0, 20) : texts;
        for (int i = 0; i < sample.size(); i++) {
            for (int j = i + 1; j < sample.size(); j++) {
                double sim = trigramJaccard(sample.get(i), sample.get(j));
                if (sim > max) max = sim;
            }
        }
        return max;
    }

    /**
     * Character-trigram Jaccard similarity between two strings.
     * Jaccard(A, B) = |A ∩ B| / |A ∪ B|
     */
    static double trigramJaccard(String a, String b) {
        Set<String> ta = trigrams(a.toLowerCase());
        Set<String> tb = trigrams(b.toLowerCase());
        if (ta.isEmpty() && tb.isEmpty()) return 1.0;
        if (ta.isEmpty() || tb.isEmpty()) return 0.0;

        int intersection = 0;
        for (String t : ta) if (tb.contains(t)) intersection++;
        int union = ta.size() + tb.size() - intersection;
        return union == 0 ? 0.0 : (double) intersection / union;
    }

    static Set<String> trigrams(String s) {
        Set<String> result = new LinkedHashSet<>();
        if (s.length() < 3) {
            if (!s.isEmpty()) result.add(s);
            return result;
        }
        for (int i = 0; i <= s.length() - 3; i++) {
            result.add(s.substring(i, i + 3));
        }
        return result;
    }

    /**
     * Account creation cohort overlap: fraction of burst actors whose accounts were
     * created within a 24-hour window of each other.
     */
    private double computeCohortOverlapRatio(List<Long> actorIds) {
        if (actorIds.size() < 2) return 0.0;
        try {
            String inClause = String.join(",", Collections.nCopies(actorIds.size(), "?"));
            String sql = String.format("""
                WITH actor_ages AS (
                    SELECT user_id, account_created_at
                    FROM users WHERE user_id IN (%s)
                ),
                cohort_counts AS (
                    SELECT a1.user_id,
                           COUNT(a2.user_id) - 1 AS cohort_peers
                    FROM actor_ages a1
                    JOIN actor_ages a2
                      ON ABS(EXTRACT(EPOCH FROM (a1.account_created_at - a2.account_created_at))) < ?
                     AND a1.user_id != a2.user_id
                    GROUP BY a1.user_id
                )
                SELECT COALESCE(AVG(cohort_peers) / NULLIF(?, 0), 0.0) AS overlap_ratio
                FROM cohort_counts
                """, inClause);

            Object[] params = new Object[actorIds.size() + 2];
            for (int i = 0; i < actorIds.size(); i++) params[i] = actorIds.get(i);
            params[actorIds.size()] = (double) COHORT_WINDOW_SECONDS;
            params[actorIds.size() + 1] = (double) (actorIds.size() - 1);

            Double ratio = jdbcTemplate.queryForObject(sql, Double.class, params);
            return ratio == null ? 0.0 : Math.min(ratio, 1.0);
        } catch (DataAccessException e) {
            return 0.0;
        }
    }

    /**
     * Finds the user ID most targeted by the burst actors in recent flags.
     */
    private Long findMostTargetedUser(String tenantId, List<Long> actorIds) {
        if (actorIds.isEmpty()) return null;
        try {
            String sql = """
                SELECT c.user_id AS target_id, COUNT(*) AS flag_count
                FROM content_flag cf
                JOIN content c ON cf.content_id = c.content_id
                WHERE c.tenant_id = ?
                  AND cf.flagged_at > NOW() - INTERVAL '5 minutes'
                GROUP BY c.user_id
                ORDER BY flag_count DESC
                LIMIT 1
                """;
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql, tenantId);
            if (rows.isEmpty()) return null;
            Object rawId = rows.get(0).get("target_id");
            return rawId != null ? ((Number) rawId).longValue() : null;
        } catch (DataAccessException e) {
            return null;
        }
    }

    /**
     * Upserts time-decayed pairwise edge weights between all actor pairs in the burst.
     * Uses the formula: W_new = W_old × e^(-λ·Δt) + composite_signal
     */
    private void updateEdgeWeights(String tenantId, List<Long> actorIds,
                                   double temporalSignal, double semanticSignal,
                                   double targetSignal, double cohortSignal) {
        double compositeSignal = (W_TEMPORAL * temporalSignal) + (W_TARGET * targetSignal)
                               + (W_SEMANTIC * semanticSignal) + (W_COHORT * cohortSignal);

        for (int i = 0; i < actorIds.size(); i++) {
            for (int j = i + 1; j < actorIds.size(); j++) {
                Long a = actorIds.get(i);
                Long b = actorIds.get(j);
                try {
                    String upsertSql = """
                        INSERT INTO coordination_edge
                          (tenant_id, actor_a, actor_b, temporal_signal, semantic_signal,
                           target_signal, cohort_signal, composite_weight, decay_lambda, last_signal_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, NOW())
                        ON CONFLICT (tenant_id, actor_a, actor_b) DO UPDATE SET
                          temporal_signal  = coordination_edge.temporal_signal  *
                              EXP(-coordination_edge.decay_lambda *
                                  EXTRACT(EPOCH FROM (NOW() - coordination_edge.last_signal_at)))
                              + EXCLUDED.temporal_signal,
                          semantic_signal  = EXCLUDED.semantic_signal,
                          target_signal    = EXCLUDED.target_signal,
                          cohort_signal    = EXCLUDED.cohort_signal,
                          composite_weight = LEAST(1.0,
                              coordination_edge.composite_weight *
                              EXP(-coordination_edge.decay_lambda *
                                  EXTRACT(EPOCH FROM (NOW() - coordination_edge.last_signal_at)))
                              + EXCLUDED.composite_weight),
                          last_signal_at   = NOW(),
                          updated_at       = NOW()
                        """;
                    jdbcTemplate.update(upsertSql,
                        tenantId, a, b,
                        round4(temporalSignal), round4(semanticSignal),
                        round4(targetSignal), round4(cohortSignal),
                        round4(compositeSignal), DECAY_LAMBDA);
                } catch (DataAccessException e) {
                    logger.debug("Edge upsert failed for ({},{}): {}", a, b, e.getMessage());
                }
            }
        }
    }

    private String inferRiskLabel(double targetConcentration, double semanticSim, double cohortRatio) {
        if (targetConcentration >= 0.75) {
            return semanticSim >= 0.60 ? "SUSPECTED_COORDINATED_HARASSMENT" : "SUSPECTED_MASS_REPORTING";
        }
        if (cohortRatio >= 0.70) {
            return "SUSPECTED_BOT_RING";
        }
        if (semanticSim >= 0.60) {
            return "SUSPECTED_SPAM_RING";
        }
        return "SUSPECTED_COORDINATION";
    }

    private void updateSnapshotMeta(String tenantId, int incidentsDetected) {
        String sql = """
            INSERT INTO coordination_snapshot_meta (tenant_id, last_computed_at, snapshot_version, incidents_detected)
            VALUES (?, NOW(), 1, ?)
            ON CONFLICT (tenant_id) DO UPDATE SET
              last_computed_at   = NOW(),
              snapshot_version   = coordination_snapshot_meta.snapshot_version + 1,
              incidents_detected = EXCLUDED.incidents_detected
            """;
        try {
            jdbcTemplate.update(sql, tenantId, incidentsDetected);
        } catch (DataAccessException e) {
            logger.warn("Could not update snapshot meta for tenant {}: {}", tenantId, e.getMessage());
        }
    }

    private List<String> getActiveTenants() {
        try {
            return jdbcTemplate.queryForList(
                "SELECT DISTINCT tenant_id FROM tenant_config", String.class);
        } catch (DataAccessException e) {
            logger.warn("Could not fetch active tenants: {}", e.getMessage());
            return List.of("GLOBAL");
        }
    }

    private static double round4(double v) {
        return Math.round(v * 10_000.0) / 10_000.0;
    }
}
