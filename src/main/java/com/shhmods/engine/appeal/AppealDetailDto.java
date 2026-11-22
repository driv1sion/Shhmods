package com.shhmods.engine.appeal;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * Enriched appeal representation for moderator inspection, containing full recorded
 * evidence snapshot, content details, and decision provenance.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public class AppealDetailDto {

    private UUID appealId;
    private String tenantId;
    private Long contentId;
    private String contentText;
    private String contentType;
    private boolean isVisible;
    private Long userId;
    private String username;
    private String userExplanation;
    private String status;
    private Instant submittedAt;

    // Original moderation event context
    private UUID moderationEventId;
    private String originalDecision;
    private String decisionReason;
    private Integer policyVersion;
    private Instant decisionCreatedAt;

    // Full immutable signal snapshot recorded at decision time
    private Map<String, Object> signals;

    // Resolution details
    private Instant resolvedAt;
    private String resolvedBy;
    private String resolutionAction;
    private String resolutionNotes;
    private Double compensatingTrustWeight;

    public AppealDetailDto() {}

    public UUID getAppealId() {
        return appealId;
    }

    public void setAppealId(UUID appealId) {
        this.appealId = appealId;
    }

    public String getTenantId() {
        return tenantId;
    }

    public void setTenantId(String tenantId) {
        this.tenantId = tenantId;
    }

    public Long getContentId() {
        return contentId;
    }

    public void setContentId(Long contentId) {
        this.contentId = contentId;
    }

    public String getContentText() {
        return contentText;
    }

    public void setContentText(String contentText) {
        this.contentText = contentText;
    }

    public String getContentType() {
        return contentType;
    }

    public void setContentType(String contentType) {
        this.contentType = contentType;
    }

    public boolean isVisible() {
        return isVisible;
    }

    public void setVisible(boolean visible) {
        isVisible = visible;
    }

    public Long getUserId() {
        return userId;
    }

    public void setUserId(Long userId) {
        this.userId = userId;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getUserExplanation() {
        return userExplanation;
    }

    public void setUserExplanation(String userExplanation) {
        this.userExplanation = userExplanation;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public Instant getSubmittedAt() {
        return submittedAt;
    }

    public void setSubmittedAt(Instant submittedAt) {
        this.submittedAt = submittedAt;
    }

    public UUID getModerationEventId() {
        return moderationEventId;
    }

    public void setModerationEventId(UUID moderationEventId) {
        this.moderationEventId = moderationEventId;
    }

    public String getOriginalDecision() {
        return originalDecision;
    }

    public void setOriginalDecision(String originalDecision) {
        this.originalDecision = originalDecision;
    }

    public String getDecisionReason() {
        return decisionReason;
    }

    public void setDecisionReason(String decisionReason) {
        this.decisionReason = decisionReason;
    }

    public Integer getPolicyVersion() {
        return policyVersion;
    }

    public void setPolicyVersion(Integer policyVersion) {
        this.policyVersion = policyVersion;
    }

    public Instant getDecisionCreatedAt() {
        return decisionCreatedAt;
    }

    public void setDecisionCreatedAt(Instant decisionCreatedAt) {
        this.decisionCreatedAt = decisionCreatedAt;
    }

    public Map<String, Object> getSignals() {
        return signals;
    }

    public void setSignals(Map<String, Object> signals) {
        this.signals = signals;
    }

    public Instant getResolvedAt() {
        return resolvedAt;
    }

    public void setResolvedAt(Instant resolvedAt) {
        this.resolvedAt = resolvedAt;
    }

    public String getResolvedBy() {
        return resolvedBy;
    }

    public void setResolvedBy(String resolvedBy) {
        this.resolvedBy = resolvedBy;
    }

    public String getResolutionAction() {
        return resolutionAction;
    }

    public void setResolutionAction(String resolutionAction) {
        this.resolutionAction = resolutionAction;
    }

    public String getResolutionNotes() {
        return resolutionNotes;
    }

    public void setResolutionNotes(String resolutionNotes) {
        this.resolutionNotes = resolutionNotes;
    }

    public Double getCompensatingTrustWeight() {
        return compensatingTrustWeight;
    }

    public void setCompensatingTrustWeight(Double compensatingTrustWeight) {
        this.compensatingTrustWeight = compensatingTrustWeight;
    }
}
