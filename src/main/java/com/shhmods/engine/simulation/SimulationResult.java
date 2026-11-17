package com.shhmods.engine.simulation;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Output of a counterfactual policy simulation run.
 *
 * <p>Contains the full decision transition matrix, estimated workload delta,
 * false-positive reduction estimate, and representative sample events whose
 * outcomes changed under the candidate policy.</p>
 *
 * <h2>Transition Matrix Structure</h2>
 * <pre>
 * {
 *   "BLOCK->REVIEW":  12,
 *   "BLOCK->ALLOW":    3,
 *   "REVIEW->ALLOW":   8,
 *   "ALLOW->REVIEW":   2,
 *   ...
 * }
 * </pre>
 *
 * <h2>Workload Delta</h2>
 * <p>Positive delta = more items entering the review queue per hour.
 * Negative delta = fewer items (e.g., fewer false positives routed to moderators).</p>
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public class SimulationResult {

    private String runId;
    private String tenantId;
    private String timeframeLabel;

    /** Total number of historical events replayed. */
    private int eventsReplayed;

    /** Number of events whose decision changed under the candidate policy. */
    private int decisionsChanged;

    /**
     * Decision transition matrix. Keys are "OLD->NEW" strings.
     * Example: {@code {"BLOCK->REVIEW": 5, "REVIEW->ALLOW": 3}}
     */
    private Map<String, Integer> transitionMatrix;

    /**
     * Estimated false-positive reduction as a fraction [0, 1].
     * Positive = fewer innocent users blocked.
     * Negative = more innocent users would be blocked.
     */
    private double estimatedFpReduction;

    /**
     * Estimated change in moderator review queue size per hour.
     * Positive = more work for moderators.
     * Negative = less work.
     */
    private double queueWorkloadDeltaPerHour;

    /** Fraction of changed events (decisionsChanged / eventsReplayed). */
    private double changeRate;

    /**
     * Up to 10 representative events whose outcomes changed, with enough context
     * for administrators to judge whether the change is desirable.
     */
    private List<Map<String, Object>> sampleChangedEvents;

    /** Whether the simulation produced any results. */
    private boolean hasResults;

    /** Error message if the simulation failed. */
    private String errorMessage;

    private Instant simulatedAt;
    private long durationMs;

    private SimulationResult() {}

    // ── Static factory ────────────────────────────────────────────────────────────

    public static SimulationResult success(String runId, String tenantId, String timeframeLabel,
                                           int eventsReplayed, int decisionsChanged,
                                           Map<String, Integer> transitionMatrix,
                                           double estimatedFpReduction,
                                           double queueWorkloadDeltaPerHour,
                                           List<Map<String, Object>> sampleChangedEvents,
                                           long durationMs) {
        SimulationResult r = new SimulationResult();
        r.runId = runId;
        r.tenantId = tenantId;
        r.timeframeLabel = timeframeLabel;
        r.eventsReplayed = eventsReplayed;
        r.decisionsChanged = decisionsChanged;
        r.transitionMatrix = transitionMatrix;
        r.estimatedFpReduction = estimatedFpReduction;
        r.queueWorkloadDeltaPerHour = queueWorkloadDeltaPerHour;
        r.sampleChangedEvents = sampleChangedEvents;
        r.changeRate = eventsReplayed > 0 ? (double) decisionsChanged / eventsReplayed : 0.0;
        r.hasResults = true;
        r.simulatedAt = Instant.now();
        r.durationMs = durationMs;
        return r;
    }

    public static SimulationResult failure(String tenantId, String errorMessage) {
        SimulationResult r = new SimulationResult();
        r.tenantId = tenantId;
        r.hasResults = false;
        r.errorMessage = errorMessage;
        r.simulatedAt = Instant.now();
        return r;
    }

    // ── Getters ───────────────────────────────────────────────────────────────────

    public String getRunId()                          { return runId; }
    public String getTenantId()                       { return tenantId; }
    public String getTimeframeLabel()                 { return timeframeLabel; }
    public int getEventsReplayed()                    { return eventsReplayed; }
    public int getDecisionsChanged()                  { return decisionsChanged; }
    public Map<String, Integer> getTransitionMatrix() { return transitionMatrix; }
    public double getEstimatedFpReduction()           { return estimatedFpReduction; }
    public double getQueueWorkloadDeltaPerHour()      { return queueWorkloadDeltaPerHour; }
    public double getChangeRate()                     { return changeRate; }
    public List<Map<String, Object>> getSampleChangedEvents() { return sampleChangedEvents; }
    public boolean isHasResults()                     { return hasResults; }
    public String getErrorMessage()                   { return errorMessage; }
    public Instant getSimulatedAt()                   { return simulatedAt; }
    public long getDurationMs()                       { return durationMs; }
}
