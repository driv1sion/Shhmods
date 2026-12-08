package com.shhmods.engine.coordination;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;

/**
 * Freshness-aware coordination risk snapshot for a specific user, surfaced in
 * the synchronous decision path.
 *
 * <p>The snapshot is derived from the most recent asynchronous {@link CoordinationEngine}
 * run. If the engine is lagging or unavailable, a stale-but-safe fallback is returned
 * rather than blocking the synchronous request path.</p>
 *
 * <p>Both {@code freshnessSeconds} and {@code snapshotVersion} are stamped into
 * {@code moderation_event.signals} so that counterfactual policy simulations can faithfully
 * reconstruct the information available at decision time.</p>
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public class CoordinationScore {

    /**
     * Composite risk score for this user, derived from the most recent incident window.
     * Range: [0.0, 1.0]. Scores above 0.65 are considered elevated.
     */
    private double riskScore;

    /** Whether the user was identified as part of an active coordination cluster. */
    private boolean inActiveCluster;

    /**
     * How many seconds have elapsed since the coordination snapshot was computed.
     * Values above 600s (10 min) indicate the worker may be lagging.
     */
    private long freshnessSeconds;

    /** Monotonically increasing version number of the snapshot for deterministic replay. */
    private long snapshotVersion;

    /**
     * Whether this score is a safe default (returned when the engine is unavailable).
     * Defaults assume no coordination risk — erring on the side of access.
     */
    private boolean isDefaultFallback;

    /** Timestamp of when the underlying snapshot was computed. */
    private Instant computedAt;

    /** Optional: ID of the most relevant active incident linked to this user. */
    private String activeIncidentId;

    /** Optional: inferred risk label from the linked incident. */
    private String riskLabel;

    private CoordinationScore() {}

    // ── Static factory methods ────────────────────────────────────────────────────

    /**
     * Creates a score from a live, fresh computation.
     */
    public static CoordinationScore of(double riskScore, boolean inActiveCluster,
                                       long freshnessSeconds, long snapshotVersion,
                                       Instant computedAt, String activeIncidentId, String riskLabel) {
        CoordinationScore s = new CoordinationScore();
        s.riskScore = clamp(riskScore);
        s.inActiveCluster = inActiveCluster;
        s.freshnessSeconds = freshnessSeconds;
        s.snapshotVersion = snapshotVersion;
        s.isDefaultFallback = false;
        s.computedAt = computedAt;
        s.activeIncidentId = activeIncidentId;
        s.riskLabel = riskLabel;
        return s;
    }

    /**
     * Returns a safe default fallback score used when the coordination engine is
     * unavailable or the snapshot is too stale to trust. Errs on the side of access
     * rather than blocking legitimate users.
     */
    public static CoordinationScore safeDefault(long snapshotVersion) {
        CoordinationScore s = new CoordinationScore();
        s.riskScore = 0.0;
        s.inActiveCluster = false;
        s.freshnessSeconds = -1; // signals unavailability
        s.snapshotVersion = snapshotVersion;
        s.isDefaultFallback = true;
        s.computedAt = Instant.now();
        return s;
    }

    /** Whether the snapshot is considered fresh (computed within the last 10 minutes). */
    public boolean isFresh() {
        return !isDefaultFallback && freshnessSeconds >= 0 && freshnessSeconds < 600;
    }

    /** Whether the risk is elevated enough (and fresh enough) to warrant synchronous enforcement. */
    public boolean isElevatedRisk() {
        return riskScore >= 0.65 && inActiveCluster && !isDefaultFallback && isFresh();
    }

    private static double clamp(double v) {
        return Math.max(0.0, Math.min(1.0, v));
    }

    // ── Getters ───────────────────────────────────────────────────────────────────
    public double getRiskScore()          { return riskScore; }
    public boolean isInActiveCluster()    { return inActiveCluster; }
    public long getFreshnessSeconds()     { return freshnessSeconds; }
    public long getSnapshotVersion()      { return snapshotVersion; }
    public boolean isDefaultFallback()    { return isDefaultFallback; }
    public Instant getComputedAt()        { return computedAt; }
    public String getActiveIncidentId()   { return activeIncidentId; }
    public String getRiskLabel()          { return riskLabel; }
}
