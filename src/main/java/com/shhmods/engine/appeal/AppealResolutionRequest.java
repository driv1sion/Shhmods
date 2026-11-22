package com.shhmods.engine.appeal;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/**
 * Request payload for moderators resolving an appeal.
 */
public class AppealResolutionRequest {

    @NotBlank(message = "action is required")
    @Pattern(regexp = "(?i)OVERTURN|UPHOLD", message = "action must be OVERTURN or UPHOLD")
    private String action;

    private String resolutionNotes;

    private String moderatorId = "ADMIN";

    private boolean restoreVisibility = true;

    public AppealResolutionRequest() {}

    public AppealResolutionRequest(String action, String resolutionNotes, String moderatorId) {
        this.action = action;
        this.resolutionNotes = resolutionNotes;
        this.moderatorId = moderatorId != null ? moderatorId : "ADMIN";
    }

    public String getAction() {
        return action;
    }

    public void setAction(String action) {
        this.action = action;
    }

    public String getResolutionNotes() {
        return resolutionNotes;
    }

    public void setResolutionNotes(String resolutionNotes) {
        this.resolutionNotes = resolutionNotes;
    }

    public String getModeratorId() {
        return moderatorId;
    }

    public void setModeratorId(String moderatorId) {
        this.moderatorId = moderatorId;
    }

    public boolean isRestoreVisibility() {
        return restoreVisibility;
    }

    public void setRestoreVisibility(boolean restoreVisibility) {
        this.restoreVisibility = restoreVisibility;
    }
}
