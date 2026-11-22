package com.shhmods.engine.dto;

public enum ModerationDecision {
    ALLOW,
    ALLOW_WITH_MONITORING,
    RATE_LIMIT,
    THROTTLE,
    REVIEW,
    TEMPORARY_HIDE,
    BLOCK,
    ESCALATE
}
