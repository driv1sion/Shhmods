-- V5__coordination_engine.sql
-- Phase 3: Multi-Signal Coordination Detection Engine Schema

-- ============================================================
-- 1. COORDINATION_INCIDENT
-- Stores structured, explainable evidence for detected campaigns.
-- Separates observed facts (burst size, target concentration) from
-- inferred risk labels, enabling transparent audit trails.
-- ============================================================
CREATE TABLE IF NOT EXISTS coordination_incident (
    incident_id     UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       VARCHAR(100) NOT NULL,

    -- Observed facts (what the system measured)
    burst_window_seconds  INT NOT NULL,
    distinct_actors       INT NOT NULL,
    target_user_id        BIGINT REFERENCES users(user_id) ON DELETE SET NULL,
    target_concentration  DECIMAL(5,4) NOT NULL DEFAULT 0.0, -- 0.0 to 1.0
    max_semantic_similarity DECIMAL(5,4) NOT NULL DEFAULT 0.0, -- max n-gram sim in burst
    cohort_overlap_ratio    DECIMAL(5,4) NOT NULL DEFAULT 0.0, -- fraction of same-day accounts

    -- Inferred risk (derived label, never stored as ground truth)
    inferred_risk_label   VARCHAR(64) NOT NULL DEFAULT 'SUSPECTED_COORDINATION',
    composite_score       DECIMAL(6,4) NOT NULL DEFAULT 0.0, -- 0 to 1

    -- Recommended calibrated action
    recommended_action    VARCHAR(64) NOT NULL DEFAULT 'QUEUE_REVIEW',

    -- Freshness
    detected_at    TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    expires_at     TIMESTAMPTZ NOT NULL DEFAULT NOW() + INTERVAL '30 minutes',

    -- Linked actor sample (up to 10 user_ids as a JSONB array)
    actor_sample   JSONB NOT NULL DEFAULT '[]'::jsonb,

    -- False-positive safeguard: legitimate events have high target diversity
    is_false_positive_candidate BOOLEAN NOT NULL DEFAULT FALSE
);

CREATE INDEX IF NOT EXISTS idx_incident_tenant ON coordination_incident(tenant_id, detected_at DESC);
CREATE INDEX IF NOT EXISTS idx_incident_target  ON coordination_incident(target_user_id);
CREATE INDEX IF NOT EXISTS idx_incident_expires ON coordination_incident(expires_at)
    WHERE expires_at > NOW();

-- ============================================================
-- 2. COORDINATION_EDGE
-- Tracks time-decayed pairwise edge weights between actors.
-- W_ij(t) = sum_k( signal_k * exp(-lambda * (t - t_k)) )
-- ============================================================
CREATE TABLE IF NOT EXISTS coordination_edge (
    edge_id         UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       VARCHAR(100) NOT NULL,
    actor_a         BIGINT NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    actor_b         BIGINT NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,

    -- Additive signal components (normalized 0–1)
    temporal_signal     DECIMAL(5,4) NOT NULL DEFAULT 0.0,
    semantic_signal     DECIMAL(5,4) NOT NULL DEFAULT 0.0,
    target_signal       DECIMAL(5,4) NOT NULL DEFAULT 0.0,
    cohort_signal       DECIMAL(5,4) NOT NULL DEFAULT 0.0,

    composite_weight    DECIMAL(6,4) NOT NULL DEFAULT 0.0,
    decay_lambda        DECIMAL(10,8) NOT NULL DEFAULT 0.0000020,
    last_signal_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),

    UNIQUE (tenant_id, actor_a, actor_b)
);

CREATE INDEX IF NOT EXISTS idx_edge_actor_a   ON coordination_edge(tenant_id, actor_a);
CREATE INDEX IF NOT EXISTS idx_edge_actor_b   ON coordination_edge(tenant_id, actor_b);
CREATE INDEX IF NOT EXISTS idx_edge_weight    ON coordination_edge(composite_weight DESC);

-- ============================================================
-- 3. COORDINATION_SNAPSHOT_META
-- Tracks the most recent risk computation per tenant for
-- freshness reporting in synchronous decision signals.
-- ============================================================
CREATE TABLE IF NOT EXISTS coordination_snapshot_meta (
    tenant_id           VARCHAR(100) PRIMARY KEY,
    last_computed_at    TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    snapshot_version    BIGINT NOT NULL DEFAULT 1,
    incidents_detected  INT NOT NULL DEFAULT 0
);

INSERT INTO coordination_snapshot_meta (tenant_id, last_computed_at, snapshot_version)
VALUES ('GLOBAL', NOW(), 0)
ON CONFLICT (tenant_id) DO NOTHING;

-- ============================================================
-- 4. Add account_created_at index for cohort detection
-- ============================================================
CREATE INDEX IF NOT EXISTS idx_users_account_created_at ON users(account_created_at);
