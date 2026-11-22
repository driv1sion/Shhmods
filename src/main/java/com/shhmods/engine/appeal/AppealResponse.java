package com.shhmods.engine.appeal;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.UUID;

/**
 * Standard response object representing an appeal record and its current state.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public class AppealResponse {

    private UUID appealId;
    private String tenantId;
    private Long contentId;
    private UUID moderationEventId;
    private Long userId;
    private String status; // PENDING, APPROVED, REJECTED, ESCALATED
    private String userExplanation;
    private Instant submittedAt;
    private Instant resolvedAt;
    private String resolvedBy;
    private String resolutionAction; // OVERTURN, UPHOLD
    private String resolutionNotes;
    private Double compensatingTrustWeight;

    public AppealResponse() {}

    public static AppealResponse of(UUID appealId, String tenantId, Long contentId,
                                    UUID moderationEventId, Long userId, String status,
                                    String userExplanation, Instant submittedAt) {
        AppealResponse resp = new AppealResponse();
        resp.appealId = appealId;
        resp.tenantId = tenantId;
        resp.contentId = contentId;
        resp.moderationEventId = moderationEventId;
        resp.userId = userId;
        resp.status = status;
        resp.userExplanation = userExplanation;
        resp.submittedAt = submittedAt;
        return resp;
    }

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

    public UUID getModerationEventId() {
        return moderationEventId;
    }

    public void setModerationEventId(UUID moderationEventId) {
        this.moderationEventId = moderationEventId;
    }

    public Long getUserId() {
        return userId;
    }

    public void setUserId(Long userId) {
        this.userId = userId;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getUserExplanation() {
        return userExplanation;
    }

    public void setUserExplanation(String userExplanation) {
        this.userExplanation = userExplanation;
    }

    public Instant getSubmittedAt() {
        return submittedAt;
    }

    public void setSubmittedAt(Instant submittedAt) {
        this.submittedAt = submittedAt;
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
