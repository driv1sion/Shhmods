package com.shhmods.engine.appeal;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * Request payload for submitting an appeal against an automated moderation decision.
 */
public class AppealSubmissionRequest {

    @NotNull(message = "contentId is required")
    private Long contentId;

    private String tenantId = "GLOBAL";

    @NotBlank(message = "userExplanation is required")
    private String userExplanation;

    /** Optional pseudonymous external user identifier. */
    private String externalUserId;

    public AppealSubmissionRequest() {}

    public AppealSubmissionRequest(Long contentId, String tenantId, String userExplanation) {
        this.contentId = contentId;
        this.tenantId = tenantId != null ? tenantId : "GLOBAL";
        this.userExplanation = userExplanation;
    }

    public Long getContentId() {
        return contentId;
    }

    public void setContentId(Long contentId) {
        this.contentId = contentId;
    }

    public String getTenantId() {
        return tenantId;
    }

    public void setTenantId(String tenantId) {
        this.tenantId = tenantId;
    }

    public String getUserExplanation() {
        return userExplanation;
    }

    public void setUserExplanation(String userExplanation) {
        this.userExplanation = userExplanation;
    }

    public String getExternalUserId() {
        return externalUserId;
    }

    public void setExternalUserId(String externalUserId) {
        this.externalUserId = externalUserId;
    }
}
