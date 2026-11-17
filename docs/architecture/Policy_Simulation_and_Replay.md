# Deterministic Policy Replay & Counterfactual Simulation (Phase 4)

In conventional content moderation platforms, changing a threshold (e.g. lowering toxicity tolerance or increasing burst limits) is a blind leap into production: administrators have no reliable way to know whether the change will accidentally block hundreds of innocent community members or double moderator review queues.

Shhmods 2.0 provides **Deterministic Counterfactual Policy Simulation** (`PolicySimulationService`), allowing platform administrators to test candidate rule changes against historical event data prior to deployment.

---

## 1. Core Principle: Signal Extraction $\ne$ Policy Evaluation

Traditional moderation engines tightly couple signal extraction (tokenization, neural network inference, database lookups) with decision logic. 

Shhmods decouples this into two distinct phases:

$$\text{DecisionResult} = \text{evaluate}(\text{Policy } P, \text{SignalSnapshot } S)$$

When content is originally evaluated, a complete, self-contained JSONB snapshot of all features is immutably recorded in `moderation_event.signals`. Replaying policies requires **zero re-inference** through ONNX and **zero database mutation**.

```
[ Historical Event ] ───> [ Signal Snapshot (JSONB) ] ──┐
                                                         ├──> [ Deterministic Replay Engine ] ───> [ Transition Matrix ]
[ Candidate Policy ] ───────────────────────────────────┘     (Zero DB Mutation, Pure Logic)
```

---

## 2. Immutable Signal Snapshot Schema

The `moderation_event.signals` JSONB column stores:
- **Text Normalization:** `normalized_text`, `normalized_length`
- **Multi-Label Transformer Scores:** `onnx_toxic`, `onnx_toxicity_score`, `onnx_categories` (`severe_toxic`, `threat`, `insult`, etc.), `onnx_flagged_categories`, `onnx_inference_time_ms`
- **Model & Tokenizer Provenance:** `model_version` (`toxic-bert-v1.0`), `tokenizer_version` (`bert-base-uncased`)
- **Multidimensional Trust Vector:** Bayesian Beta-binomial distributions for `spam`, `harassment`, `coordination`, `general_abuse` ($\alpha, \beta, \text{score}, \text{confidence}$)
- **Behavioral Context:** `burst_1m`, `duplicate_24h_count`, `account_age_days`, `contains_url`
- **Coordination Snapshot State:** `coord_risk_score`, `coord_in_cluster`, `coord_freshness_seconds`, `coord_snapshot_version`

---

## 3. Simulation Workflow & API

### API Specification
`POST /api/v1/admin/policy/simulate?tenant_id=GLOBAL&timeframe=LAST_24_HOURS`

#### Request Payload (`PolicyConfig`)
```json
{
  "toxicity_block_threshold": 0.85,
  "toxicity_flag_threshold": 0.50,
  "burst_limit": 5,
  "min_spam_trust_to_allow": 25.0,
  "coordination_risk_threshold": 0.65,
  "enable_url_privilege_gating": true,
  "min_account_age_days_for_url": 3.0,
  "block_on_severe_toxicity": true,
  "apply_least_restrictive_for_contributors": true
}
```

#### Response Payload (`SimulationResult`)
```json
{
  "runId": "a7e6c350-0eb5-4309-8809-548c2794df05",
  "tenantId": "GLOBAL",
  "timeframeLabel": "LAST_24_HOURS",
  "eventsReplayed": 1420,
  "decisionsChanged": 84,
  "changeRate": 0.0591,
  "transitionMatrix": {
    "BLOCK->REVIEW": 52,
    "BLOCK->ALLOW": 14,
    "REVIEW->ALLOW": 18
  },
  "estimatedFpReduction": 0.0465,
  "queueWorkloadDeltaPerHour": 1.42,
  "sampleChangedEvents": [
    {
      "event_id": "evt-8192",
      "original_decision": "BLOCK",
      "candidate_decision": "REVIEW",
      "normalized_text": "i vehemently disagree with this proposal, it makes no sense…",
      "onnx_toxicity_score": 0.814,
      "spam_trust": 88.5,
      "coord_risk_score": 0.0,
      "created_at": "2026-11-17T03:15:00Z"
    }
  ],
  "hasResults": true,
  "simulatedAt": "2026-11-17T09:15:00Z",
  "durationMs": 48
}
```

---

## 4. Key Metrics Explained

1. **Decision Transition Matrix:** Maps exact shifts in verdicts (e.g. `BLOCK->REVIEW`, `REVIEW->ALLOW`), demonstrating the behavioral impact of proposed threshold shifts.
2. **Estimated False-Positive Reduction:**
   $$\Delta_{\text{FPR}} = \text{Original Block Rate} - \text{Candidate Block Rate}$$
   Reflects the reduction in severe blocks, aiding in tuning false positive vs true positive tradeoffs.
3. **Queue Workload Delta:**
   $$\Delta_{\text{Workload}} = \frac{N_{\text{candidate review}} - N_{\text{original review}}}{\text{Timeframe Hours}}$$
   Estimates the change in human review queue volume ($\pm \text{items/hour}$), preventing staff burnout.
4. **Sample Contextual Inspection:** Up to 10 sample items whose verdicts flipped, allowing administrators to qualitative verify whether changes align with community guidelines.
