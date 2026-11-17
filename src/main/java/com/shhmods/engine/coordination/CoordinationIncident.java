package com.shhmods.engine.coordination;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;

/**
 * Structured, explainable evidence record for a detected coordination incident.
 *
 * <p>The design deliberately separates <em>observed facts</em> (measurable signals like burst
 * size and target concentration) from <em>inferred risk labels</em> (e.g. "SUSPECTED_COORDINATION").
 * This distinction is critical for auditability: administrators see what the system measured,
 * not just what it concluded.</p>
 *
 * <p>False-positive safeguards are built in: a synchronised burst during a live sporting event
 * will show high {@code distinctActors} and {@code burstWindowSeconds} but low
 * {@code targetConcentration} (diverse targets), which prevents it from being mislabelled.</p>
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public class CoordinationIncident {

    // ── Observed Facts ──────────────────────────────────────────────────────────

    /** Tenant scope for multi-tenant isolation. */
    private String tenantId;

    /** Number of seconds the burst window was evaluated over (e.g., 30s, 60s). */
    private int burstWindowSeconds;

    /** Number of distinct accounts that acted within the burst window. */
    private int distinctActors;

    /**
     * Fraction of burst actors that converged on a single target user or resource.
     * Range: [0.0, 1.0]. Values above 0.75 are strong coordination signals.
     */
    private double targetConcentration;

    /** User ID of the most targeted account, if applicable. */
    private Long targetUserId;

    /**
     * Maximum pairwise character-trigram similarity between burst messages.
     * Range: [0.0, 1.0]. Detects paraphrased coordination without identical hashes.
     */
    private double maxSemanticSimilarity;

    /**
     * Fraction of burst actors whose accounts were created within a 24-hour cohort window.
     * Range: [0.0, 1.0]. High values suggest synthetically created bot rings.
     */
    private double cohortOverlapRatio;

    /** Sample of up to 10 actor user IDs from the burst (truncated to protect privacy). */
    private List<Long> actorSample;

    // ── Inferred Risk ────────────────────────────────────────────────────────────

    /**
     * Composite coordination risk score, calculated as a weighted sum of signals.
     * Range: [0.0, 1.0]. Scores above 0.65 trigger incident logging.
     */
    private double compositeScore;

    /**
     * Human-readable inferred risk label. Never treated as ground truth.
     * Example: "SUSPECTED_COORDINATED_HARASSMENT", "SUSPECTED_SPAM_RING"
     */
    private String inferredRiskLabel;

    /**
     * Recommended calibrated enforcement action for the cluster.
     * Uses the least-restrictive principle (e.g., QUEUE_REVIEW before RATE_LIMIT_CLUSTER).
     */
    private String recommendedAction;

    /** Whether this incident is a false-positive candidate (e.g., live event burst). */
    private boolean isFalsePositiveCandidate;

    // ── Metadata ─────────────────────────────────────────────────────────────────

    private Instant detectedAt;
    private Instant expiresAt;
    private String incidentId;

    public CoordinationIncident() {}

    // ── Builder-style factory ────────────────────────────────────────────────────

    public static Builder builder(String tenantId) {
        return new Builder(tenantId);
    }

    public static final class Builder {
        private final CoordinationIncident incident = new CoordinationIncident();

        private Builder(String tenantId) {
            incident.tenantId = tenantId;
            incident.detectedAt = Instant.now();
            incident.expiresAt = Instant.now().plusSeconds(1800); // 30 min TTL
        }

        public Builder burstWindowSeconds(int v)         { incident.burstWindowSeconds = v;      return this; }
        public Builder distinctActors(int v)             { incident.distinctActors = v;           return this; }
        public Builder targetConcentration(double v)     { incident.targetConcentration = v;      return this; }
        public Builder targetUserId(Long v)              { incident.targetUserId = v;              return this; }
        public Builder maxSemanticSimilarity(double v)   { incident.maxSemanticSimilarity = v;    return this; }
        public Builder cohortOverlapRatio(double v)      { incident.cohortOverlapRatio = v;        return this; }
        public Builder actorSample(List<Long> v)         { incident.actorSample = v;              return this; }
        public Builder compositeScore(double v)          { incident.compositeScore = v;            return this; }
        public Builder inferredRiskLabel(String v)       { incident.inferredRiskLabel = v;         return this; }
        public Builder recommendedAction(String v)       { incident.recommendedAction = v;         return this; }
        public Builder falsePositiveCandidate(boolean v) { incident.isFalsePositiveCandidate = v; return this; }
        public Builder incidentId(String v)              { incident.incidentId = v;               return this; }

        public CoordinationIncident build() { return incident; }
    }

    // ── Getters ──────────────────────────────────────────────────────────────────

    public String getTenantId()              { return tenantId; }
    public int getBurstWindowSeconds()       { return burstWindowSeconds; }
    public int getDistinctActors()           { return distinctActors; }
    public double getTargetConcentration()   { return targetConcentration; }
    public Long getTargetUserId()            { return targetUserId; }
    public double getMaxSemanticSimilarity() { return maxSemanticSimilarity; }
    public double getCohortOverlapRatio()    { return cohortOverlapRatio; }
    public List<Long> getActorSample()       { return actorSample; }
    public double getCompositeScore()        { return compositeScore; }
    public String getInferredRiskLabel()     { return inferredRiskLabel; }
    public String getRecommendedAction()     { return recommendedAction; }
    public boolean isFalsePositiveCandidate(){ return isFalsePositiveCandidate; }
    public Instant getDetectedAt()           { return detectedAt; }
    public Instant getExpiresAt()            { return expiresAt; }
    public String getIncidentId()            { return incidentId; }
}
