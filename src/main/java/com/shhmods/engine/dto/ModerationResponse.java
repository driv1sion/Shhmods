package com.shhmods.engine.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import java.util.Map;

@JsonInclude(JsonInclude.Include.NON_NULL)
public class ModerationResponse {

    private Long contentId;
    private ModerationDecision decision;
    private String reason;
    private Map<String, Object> signals;
    private String eventId;
    private boolean cached;
    private String timestamp;
    private Integer policyVersion;
    private List<String> triggeredRules;
    private Boolean reversible;
    private Boolean appealEligible;
    private String confidenceReason;

    public ModerationResponse() {}

    public ModerationResponse(Long contentId, ModerationDecision decision, String reason,
                              Map<String, Object> signals, String eventId, boolean cached, String timestamp) {
        this.contentId = contentId;
        this.decision = decision;
        this.reason = reason;
        this.signals = signals;
        this.eventId = eventId;
        this.cached = cached;
        this.timestamp = timestamp;
    }

    public ModerationResponse(Long contentId, ModerationDecision decision, String reason,
                              Map<String, Object> signals, String eventId, boolean cached, String timestamp,
                              Integer policyVersion, List<String> triggeredRules,
                              Boolean reversible, Boolean appealEligible, String confidenceReason) {
        this(contentId, decision, reason, signals, eventId, cached, timestamp);
        this.policyVersion = policyVersion;
        this.triggeredRules = triggeredRules;
        this.reversible = reversible;
        this.appealEligible = appealEligible;
        this.confidenceReason = confidenceReason;
    }

    public Long getContentId() { return contentId; }
    public void setContentId(Long contentId) { this.contentId = contentId; }

    public ModerationDecision getDecision() { return decision; }
    public void setDecision(ModerationDecision decision) { this.decision = decision; }

    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }

    public Map<String, Object> getSignals() { return signals; }
    public void setSignals(Map<String, Object> signals) { this.signals = signals; }

    public String getEventId() { return eventId; }
    public void setEventId(String eventId) { this.eventId = eventId; }

    public boolean isCached() { return cached; }
    public void setCached(boolean cached) { this.cached = cached; }

    public String getTimestamp() { return timestamp; }
    public void setTimestamp(String timestamp) { this.timestamp = timestamp; }

    public Integer getPolicyVersion() { return policyVersion; }
    public void setPolicyVersion(Integer policyVersion) { this.policyVersion = policyVersion; }

    public List<String> getTriggeredRules() { return triggeredRules; }
    public void setTriggeredRules(List<String> triggeredRules) { this.triggeredRules = triggeredRules; }

    public Boolean getReversible() { return reversible; }
    public void setReversible(Boolean reversible) { this.reversible = reversible; }

    public Boolean getAppealEligible() { return appealEligible; }
    public void setAppealEligible(Boolean appealEligible) { this.appealEligible = appealEligible; }

    public String getConfidenceReason() { return confidenceReason; }
    public void setConfidenceReason(String confidenceReason) { this.confidenceReason = confidenceReason; }
}
