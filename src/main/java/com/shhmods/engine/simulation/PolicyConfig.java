package com.shhmods.engine.simulation;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Candidate policy configuration submitted by an administrator for counterfactual simulation.
 *
 * <p>All fields mirror the thresholds used by {@link com.shhmods.engine.service.DecisionEngine}
 * but are independent of the live {@code tenant_config} and {@code tenant_policy} tables.
 * Changes made here are <em>never persisted</em> unless the administrator explicitly
 * calls the publish endpoint.</p>
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public class PolicyConfig {

    /** Confidence threshold below which classifier output routes to REVIEW (not BLOCK). */
    @JsonProperty("toxicity_block_threshold")
    private Double toxicityBlockThreshold = 0.80;

    /** Minimum ONNX toxicity score to flag content as toxic. */
    @JsonProperty("toxicity_flag_threshold")
    private Double toxicityFlagThreshold = 0.50;

    /** Maximum burst messages per minute before THROTTLE is applied. */
    @JsonProperty("burst_limit")
    private Integer burstLimit = 3;

    /** Minimum spam trust score (0–100) below which content is BLOCKED. */
    @JsonProperty("min_spam_trust_to_allow")
    private Double minSpamTrustToAllow = 25.0;

    /** Coordination risk score threshold for REVIEW routing. */
    @JsonProperty("coordination_risk_threshold")
    private Double coordinationRiskThreshold = 0.65;

    /** Whether URL-posting privilege gating is enabled. */
    @JsonProperty("enable_url_privilege_gating")
    private boolean enableUrlPrivilegeGating = true;

    /** Minimum account age (days) to post external URLs without review. */
    @JsonProperty("min_account_age_days_for_url")
    private Double minAccountAgeDaysForUrl = 0.0;

    /** Whether severe toxicity (threat / severe_toxic) triggers BLOCK. */
    @JsonProperty("block_on_severe_toxicity")
    private boolean blockOnSevereToxicity = true;

    /** Whether established contributors receive REVIEW instead of BLOCK for borderline content. */
    @JsonProperty("apply_least_restrictive_for_contributors")
    private boolean applyLeastRestrictiveForContributors = true;

    // ── Getters & Setters ─────────────────────────────────────────────────────────

    public Double getToxicityBlockThreshold()   { return toxicityBlockThreshold; }
    public void   setToxicityBlockThreshold(Double v)  { this.toxicityBlockThreshold = v; }

    public Double getToxicityFlagThreshold()    { return toxicityFlagThreshold; }
    public void   setToxicityFlagThreshold(Double v)   { this.toxicityFlagThreshold = v; }

    public Integer getBurstLimit()              { return burstLimit; }
    public void    setBurstLimit(Integer v)             { this.burstLimit = v; }

    public Double getMinSpamTrustToAllow()      { return minSpamTrustToAllow; }
    public void   setMinSpamTrustToAllow(Double v)     { this.minSpamTrustToAllow = v; }

    public Double getCoordinationRiskThreshold(){ return coordinationRiskThreshold; }
    public void   setCoordinationRiskThreshold(Double v){ this.coordinationRiskThreshold = v; }

    public boolean isEnableUrlPrivilegeGating() { return enableUrlPrivilegeGating; }
    public void    setEnableUrlPrivilegeGating(boolean v){ this.enableUrlPrivilegeGating = v; }

    public Double getMinAccountAgeDaysForUrl()  { return minAccountAgeDaysForUrl; }
    public void   setMinAccountAgeDaysForUrl(Double v) { this.minAccountAgeDaysForUrl = v; }

    public boolean isBlockOnSevereToxicity()    { return blockOnSevereToxicity; }
    public void    setBlockOnSevereToxicity(boolean v) { this.blockOnSevereToxicity = v; }

    public boolean isApplyLeastRestrictiveForContributors() { return applyLeastRestrictiveForContributors; }
    public void    setApplyLeastRestrictiveForContributors(boolean v) { this.applyLeastRestrictiveForContributors = v; }
}
