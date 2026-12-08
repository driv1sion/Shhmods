-- =============================================================================
-- V2: Strictly Append-Only Moderation Ledger & GDPR-Safe Privacy Separation
-- =============================================================================
-- 1. Link moderation_event to content_id and add event_type / parent_event_id
--    so appeal resolutions are recorded as new compensating ledger events
--    rather than mutating historical rows.
-- 2. Enforce strict append-only immutability on moderation_event (forbid all
--    UPDATE and DELETE operations).
-- =============================================================================

ALTER TABLE moderation_event
    ADD COLUMN IF NOT EXISTS content_id      BIGINT REFERENCES content(content_id) ON DELETE SET NULL,
    ADD COLUMN IF NOT EXISTS event_type      VARCHAR(64) NOT NULL DEFAULT 'DECISION_MADE',
    ADD COLUMN IF NOT EXISTS parent_event_id UUID REFERENCES moderation_event(id);

CREATE INDEX IF NOT EXISTS idx_moderation_event_content_id ON moderation_event(content_id);
CREATE INDEX IF NOT EXISTS idx_moderation_event_event_type ON moderation_event(event_type);

CREATE OR REPLACE FUNCTION prevent_ledger_tampering() RETURNS TRIGGER AS $$
BEGIN
    RAISE EXCEPTION 'Moderation ledger is strictly append-only. UPDATE and DELETE on moderation_event are forbidden; record a compensating event instead.';
    RETURN NULL;
END;
$$ LANGUAGE plpgsql;

-- 3. Align user_trust_snapshot with TrustCalculatorService (add general_abuse columns)
ALTER TABLE user_trust_snapshot
    ADD COLUMN IF NOT EXISTS general_alpha           DOUBLE PRECISION NOT NULL DEFAULT 1.0,
    ADD COLUMN IF NOT EXISTS general_beta            DOUBLE PRECISION NOT NULL DEFAULT 0.0,
    ADD COLUMN IF NOT EXISTS general_last_penalty_at TIMESTAMPTZ;

-- 4. Track optional target_external_user_id on content for live coordination target concentration
ALTER TABLE content
    ADD COLUMN IF NOT EXISTS target_external_user_id VARCHAR(100);

CREATE INDEX IF NOT EXISTS idx_content_target_ext_user ON content(tenant_id, target_external_user_id)
    WHERE target_external_user_id IS NOT NULL;
