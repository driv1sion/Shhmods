-- V6__signal_snapshot_schema.sql
-- Phase 4: Deterministic Policy Replay & Counterfactual Simulation

-- ============================================================
-- 1. Extend moderation_event with hash-chained signal columns
-- These columns were added in phase 1/3 migrations; guard with
-- IF NOT EXISTS so the migration is idempotent.
-- ============================================================
ALTER TABLE moderation_event ADD COLUMN IF NOT EXISTS prev_event_hash VARCHAR(64);
ALTER TABLE moderation_event ADD COLUMN IF NOT EXISTS event_hash      VARCHAR(64);

-- model_version: identifies which tokenizer + ONNX model version produced the signals
ALTER TABLE moderation_event ADD COLUMN IF NOT EXISTS model_version  VARCHAR(64)  DEFAULT 'toxic-bert-v1.0';

-- snapshot_version: links back to the coordination_snapshot_meta row that was active at decision time
ALTER TABLE moderation_event ADD COLUMN IF NOT EXISTS coord_snapshot_version BIGINT DEFAULT 0;

-- freshness_seconds: how stale the coordination risk snapshot was at decision time
ALTER TABLE moderation_event ADD COLUMN IF NOT EXISTS coord_freshness_seconds INT DEFAULT 0;

CREATE INDEX IF NOT EXISTS idx_moderation_event_tenant_created ON moderation_event(tenant_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_moderation_event_decision ON moderation_event(decision);

-- ============================================================
-- 2. POLICY_SIMULATION_RUN
-- Records metadata for each counterfactual simulation execution.
-- The actual per-event results are streamed in-memory and
-- summarised here; no per-event rows are persisted (avoids
-- polluting the immutable ledger).
-- ============================================================
CREATE TABLE IF NOT EXISTS policy_simulation_run (
    run_id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id           VARCHAR(100) NOT NULL,
    initiated_by        VARCHAR(255) NOT NULL DEFAULT 'ADMIN',
    candidate_policy    JSONB NOT NULL,
    timeframe_label     VARCHAR(50) NOT NULL,
    events_replayed     INT NOT NULL DEFAULT 0,
    decisions_changed   INT NOT NULL DEFAULT 0,
    estimated_fp_reduction DECIMAL(5,4) NOT NULL DEFAULT 0.0,
    queue_workload_delta   DECIMAL(10,2) NOT NULL DEFAULT 0.0,
    transition_matrix   JSONB NOT NULL DEFAULT '{}'::jsonb,
    sample_changed_events JSONB NOT NULL DEFAULT '[]'::jsonb,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    duration_ms         INT NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_simulation_run_tenant ON policy_simulation_run(tenant_id, created_at DESC);
