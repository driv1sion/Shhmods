package com.shhmods.engine.dto;

import java.util.List;
import java.util.Map;

public class DecisionResult {
    private ModerationDecision decision;
    private String reason;
    private Map<String, Object> signals;
    private int policyVersion;
    private String normalizedText;
    private List<String> triggeredRules;
    private String confidenceReason;

    // Trust fields
    private String compartment;
    private Double penalty;
    private Double decayRate;
    private Double rewardWeight;

    public DecisionResult(ModerationDecision decision, String reason, Map<String, Object> signals, int policyVersion, String normalizedText) {
        this(decision, reason, signals, policyVersion, normalizedText, List.of(), null);
    }

    public DecisionResult(ModerationDecision decision, String reason, Map<String, Object> signals, int policyVersion,
                          String normalizedText, List<String> triggeredRules, String confidenceReason) {
        this.decision = decision;
        this.reason = reason;
        this.signals = signals;
        this.policyVersion = policyVersion;
        this.normalizedText = normalizedText;
        this.triggeredRules = triggeredRules != null ? triggeredRules : List.of();
        this.confidenceReason = confidenceReason;
    }

    public DecisionResult withTrustPenalty(String compartment, Double penalty, Double decayRate) {
        this.compartment = compartment;
        this.penalty = penalty;
        this.decayRate = decayRate;
        return this;
    }

    public DecisionResult withPositiveObservation(Double rewardWeight) {
        this.rewardWeight = rewardWeight;
        return this;
    }

    public DecisionResult withExplainability(List<String> triggeredRules, String confidenceReason) {
        this.triggeredRules = triggeredRules != null ? triggeredRules : List.of();
        this.confidenceReason = confidenceReason;
        return this;
    }

    public boolean isReversible() {
        return decision == ModerationDecision.REVIEW
            || decision == ModerationDecision.TEMPORARY_HIDE
            || decision == ModerationDecision.BLOCK
            || decision == ModerationDecision.ESCALATE;
    }

    public boolean isAppealEligible() {
        return decision == ModerationDecision.TEMPORARY_HIDE
            || decision == ModerationDecision.BLOCK
            || decision == ModerationDecision.ESCALATE;
    }

    public ModerationDecision getDecision() { return decision; }
    public String getReason() { return reason; }
    public Map<String, Object> getSignals() { return signals; }
    public int getPolicyVersion() { return policyVersion; }
    public String getNormalizedText() { return normalizedText; }
    public List<String> getTriggeredRules() { return triggeredRules; }
    public String getConfidenceReason() { return confidenceReason; }
    public String getCompartment() { return compartment; }
    public Double getPenalty() { return penalty; }
    public Double getDecayRate() { return decayRate; }
    public Double getRewardWeight() { return rewardWeight; }
}
