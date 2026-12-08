# Reversible Enforcement, Model Abstention & Appeal Lifecycle

Modern content moderation often fails because it treats algorithmic classifications as definitive, irreversible verdicts. When an automated classifier erroneously flags benign sarcasm or quoted text, traditional platforms permanently ban the content, silently decrement user reputation, and offer no structured recourse. This creates user resentment, moderator burnout, and untrustworthy reputation metrics.

Shhmods solves this fundamental flaw by treating classifier probabilities strictly as **Bayesian evidence** and implementing **Reversible Enforcement with an End-to-End Appeal Lifecycle**.

---

## 1. Core Philosophy: Progressive Friction & Reversibility

1. **Classifier Scores are Evidence, Not Verdicts:** A high neural network probability indicates pattern similarity, not intentional malice. Ambiguous outputs trigger model abstention rather than automated blocks.
2. **Proportional & Least-Restrictive Enforcement:** Actions are calibrated progressively. Soft-hiding with transparent appeal prompts is preferred over hard permanent blocks for standard users.
3. **Cryptographically Safe Reversibility:** When an appeal is upheld or overturned, historical moderation records remain cryptographically tamper-evident, while trust penalties are neutralized through compensating observations.

---

## 2. Calibrated Action Hierarchy

Rather than a crude binary choice (`ALLOW` vs `BLOCK`), Shhmods implements a calibrated seven-tier action hierarchy:

| Action | HTTP / UI Behavior | Trigger Scenario | Trust Impact | Appeal Workflow |
| :--- | :--- | :--- | :--- | :--- |
| **`ALLOW`** | 200 OK. Visible immediately. | All checks passed cleanly. | $+1.0$ positive observation | N/A |
| **`ALLOW_WITH_MONITORING`** | 200 OK. Visible; marked for sampling. | Brand new accounts ($< 1$ day) with high epistemic uncertainty ($\text{confidence} < 0.35$). | $+1.0$ positive observation | N/A |
| **`RATE_LIMIT` / `THROTTLE`** | 429 Too Many Requests. Content rejected. | Burst velocity exceeding tenant threshold (effective limit halved for low trust). | 0 (Velocity friction only) | N/A |
| **`REVIEW`** | 200 OK. Content placed in human moderator queue. | Model abstention band $[0.50, 0.80)$, banned keyword match, or URL from low-trust user. | Minor provisional friction ($\beta = 5.0$) | Auto-queued for review |
| **`TEMPORARY_HIDE`** | 200 OK. Content saved as `is_visible = false`. User receives appeal prompt. | Definite toxicity ($\ge 0.80$) on ordinary users without prior repeat harassment. | Moderate friction ($\beta = 10.0$) | Eligible for immediate one-click user appeal |
| **`BLOCK`** | 403 Forbidden. Content blocked permanently. | Severe unprovoked threats or repeat harassers with depleted standing ($\text{score} < 0.50$). | Severe penalty ($\beta = 20.0 - 25.0$) | Standard appeal queue |
| **`ESCALATE`** | 403 Forbidden. Priority alerting to safety leads. | Coordinated swarming or multi-account campaigns combined with violent threats. | Maximum penalty ($\beta = 30.0$) | Fast-track executive review |

---

## 3. Model Abstention & Evidence Decoupling

When an ONNX transformer classifies content, the confidence score $P(\text{toxic})$ is inspected against calibration bands:

```
0.00 ───────────── 0.50 ──────────────────────────── 0.80 ────────────────────────── 1.00
      ALLOW                 MODEL ABSTENTION                  DEFINITE TOXICITY
  (Clean Content)         (Human Review Queue)            (Calibrated by Standing)
                      signals.model_abstained = true     - Contributor -> REVIEW
                                                         - Ordinary    -> TEMPORARY_HIDE
                                                         - Repeat Offender -> BLOCK
                                                         - Coordinated Threat -> ESCALATE
```

### Abstention Mechanism
If $P(\text{toxic}) \in [0.50, 0.80)$ and the content does not contain severe categories (`threat`, `severe_toxic`):
1. The engine explicitly abstains:
   ```json
   "signals": {
     "onnx_toxicity_score": 0.65,
     "model_abstained": true,
     "abstention_reason": "Classifier probability in ambiguous band [0.50, 0.80); routed to human review"
   }
   ```
2. The decision routes to `REVIEW` instead of an automated `BLOCK`.
3. Trust penalty is restricted to a minor provisional friction ($\beta = 5.0$) rather than a full penalty.

---

## 4. End-to-End Appeal Lifecycle

```
[ User Content Blocked/Hidden ]
              │
              ▼
   POST /api/v1/appeals
   (User Explanation)
              │
              ▼
[ appeal Table (PENDING) ] ───────> GET /api/v1/admin/appeals
                                    (Moderator Queue with Full JSONB Signals Snapshot)
                                                  │
                                                  ▼
                                    POST /api/v1/admin/appeals/{id}/resolve
                                                  │
                       ┌──────────────────────────┴──────────────────────────┐
                       ▼                                                     ▼
                  [ OVERTURN ]                                          [ UPHOLD ]
     1. content.is_visible = TRUE                          1. content.appeal_status = 'UPHELD'
     2. content.appeal_status = 'OVERTURNED'               2. moderation_event.lifecycle_status
     3. content_flag.status = 'RESOLVED'                      = 'UPHELD_ON_APPEAL'
     4. trust_event.is_contested = TRUE                    3. appeal.status = 'REJECTED'
     5. Compensating Trust Event (REVERSAL)                4. Audit log recorded
     6. moderation_event.lifecycle_status
        = 'OVERTURNED_ON_APPEAL'
     7. appeal.status = 'APPROVED'
     8. Outbox Event Dispatched
```

### 1. User Submission
A user submits an appeal via `POST /api/v1/appeals` with `content_id` and their `user_explanation`.
- Active duplicate appeals for the same content are rejected with `409 Conflict`.
- The corresponding `moderation_event` is resolved and linked.
- The `content.appeal_status` is updated to `PENDING_APPEAL`.

### 2. Moderator Inspection Queue
Moderators access pending appeals via `GET /api/v1/admin/appeals`. Each appeal includes the **immutable recorded signal snapshot** (`moderation_event.signals`):
- Exact raw input and normalized text.
- ONNX category breakdown and inference latency.
- Model and tokenizer versions.
- User trust vector at the time of the event.
- Coordination cluster membership and risk score.

### 3. Resolution & Non-Destructive Ledger Update
When an administrator resolves an appeal (`POST /api/v1/admin/appeals/{id}/resolve`):
- **Overturn:**
  - Content visibility is restored (`is_visible = TRUE`, `appeal_status = 'OVERTURNED'`).
  - Active flags in `content_flag` are set to `RESOLVED`.
  - The original infraction event in `trust_event` is marked `is_contested = TRUE`, removing it from behavioral penalty computations.
  - A compensating trust observation (`REVERSAL`) is inserted via `trustCalculatorService.compensateFalsePositive()`, mathematically offsetting the decayed $\beta$ penalty.
  - `moderation_event.lifecycle_status` is updated to `'OVERTURNED_ON_APPEAL'`.
- **Uphold:**
  - Content remains hidden (`appeal_status = 'UPHELD'`).
  - `moderation_event.lifecycle_status` is updated to `'UPHELD_ON_APPEAL'`.
  - `appeal.status` is set to `'REJECTED'`.

### 4. Preserving the Strictly Append-Only Ledger
The `moderation_event` table is protected by a cryptographic hash chain and the PL/pgSQL trigger `prevent_ledger_tampering()` (migration `V2`). All `UPDATE` and `DELETE` operations on `moderation_event` are forbidden:
- Appeal submissions and resolutions (`APPEAL_SUBMITTED`, `APPEAL_OVERTURNED`, `APPEAL_UPHELD`) are recorded as **new compensating ledger events** linked via `parent_event_id` and `appeal_id`.
- Raw text is stored only in `content` (and redacted in-place for GDPR requests), while `moderation_event` stores `content_id`, `content_hash`, and non-PII signal snapshots.

---

## 5. API Reference

### User Endpoints

#### Submit Appeal
`POST /api/v1/appeals`
```json
{
  "content_id": 101,
  "tenant_id": "GLOBAL",
  "user_explanation": "I was quoting a historical debate excerpt, not insulting anyone."
}
```
**Response (201 Created):**
```json
{
  "appeal_id": "7f8b91a2-3c4d-5e6f-7a8b-9c0d1e2f3a4b",
  "tenant_id": "GLOBAL",
  "content_id": 101,
  "moderation_event_id": "4a1b2c3d-e4f5-6a7b-8c9d-0e1f2a3b4c5d",
  "user_id": 42,
  "status": "PENDING",
  "user_explanation": "I was quoting a historical debate excerpt, not insulting anyone.",
  "submitted_at": "2026-11-22T10:45:00Z"
}
```

#### Get Appeal Status
`GET /api/v1/appeals/{id}`
**Response (200 OK):**
```json
{
  "appeal_id": "7f8b91a2-3c4d-5e6f-7a8b-9c0d1e2f3a4b",
  "status": "APPROVED",
  "resolution_action": "OVERTURN",
  "resolution_notes": "Context verified as benign historical quote.",
  "resolved_by": "moderator_dan",
  "resolved_at": "2026-11-22T11:00:00Z",
  "compensating_trust_weight": 20.0
}
```

---

### Moderator / Admin Endpoints

#### List Appeals Queue
`GET /api/v1/admin/appeals?tenant_id=GLOBAL&status=PENDING&limit=50&offset=0`
**Response (200 OK):**
```json
[
  {
    "appeal_id": "7f8b91a2-3c4d-5e6f-7a8b-9c0d1e2f3a4b",
    "tenant_id": "GLOBAL",
    "content_id": 101,
    "user_id": 42,
    "username": "alice",
    "content_text": "Quoted historical excerpt...",
    "content_type": "POST",
    "is_visible": false,
    "user_explanation": "I was quoting a historical debate excerpt...",
    "status": "PENDING",
    "submitted_at": "2026-11-22T10:45:00Z",
    "moderation_event_id": "4a1b2c3d-e4f5-6a7b-8c9d-0e1f2a3b4c5d",
    "original_decision": "TEMPORARY_HIDE",
    "policy_version": 1,
    "signals": {
      "onnx_toxicity_score": 0.82,
      "onnx_flagged_categories": ["toxic"],
      "model_abstained": false,
      "spam_trust": 95.0,
      "coord_risk_score": 0.12
    }
  }
]
```

#### Resolve Appeal
`POST /api/v1/admin/appeals/{id}/resolve`
```json
{
  "action": "OVERTURN",
  "resolution_notes": "Benign context confirmed. Content restored and trust compensated.",
  "moderator_id": "moderator_dan",
  "restore_visibility": true
}
```
**Response (200 OK):**
```json
{
  "appeal_id": "7f8b91a2-3c4d-5e6f-7a8b-9c0d1e2f3a4b",
  "tenant_id": "GLOBAL",
  "content_id": 101,
  "moderation_event_id": "4a1b2c3d-e4f5-6a7b-8c9d-0e1f2a3b4c5d",
  "user_id": 42,
  "status": "APPROVED",
  "user_explanation": "I was quoting a historical debate excerpt...",
  "submitted_at": "2026-11-22T10:45:00Z",
  "resolved_at": "2026-11-22T11:00:00Z",
  "resolved_by": "moderator_dan",
  "resolution_action": "OVERTURN",
  "resolution_notes": "Benign context confirmed. Content restored and trust compensated.",
  "compensating_trust_weight": 20.0
}
```
