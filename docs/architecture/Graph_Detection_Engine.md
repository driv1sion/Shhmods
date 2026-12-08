# Multi-Signal Coordination Detection Engine

One of the hardest challenges in content moderation is defending against **adversarial coordination**—such as botnets using rotating proxies and account switching, or coordinated swarms deploying paraphrased messages that intentionally evade exact-match hash deduplication.

Shhmods addresses this with an **Asynchronous Multi-Signal Coordination Graph Engine** (`CoordinationEngine`).

---

## 1. Core Architecture: Decoupled Asynchronous Analysis

Synchronous content submission paths cannot perform full multi-hop graph traversals without introducing unacceptable p99 latency spikes.

Shhmods decouples graph intelligence into a scheduled background worker (`CoordinationWorker`) and an explainable incident snapshot store:

```
[ Incoming Request ] ───> [ DecisionEngine (Sync) ]
                                 │  reads pre-computed snapshot
                                 ▼
                    [ coordination_incident & snapshot_meta ]
                                 ▲
                                 │  writes incidents & decayed edges
[ Asynchronous Worker ] ───> [ CoordinationEngine ]
 (Runs every 2 mins)             ├── 1. Temporal Burst Analysis (60s window)
                                 ├── 2. Target Concentration Evaluator
                                 ├── 3. Pairwise Character-Trigram Similarity
                                 └── 4. Account Creation Cohort Detector
```

---

## 2. Multi-Signal Fusion

Rather than relying purely on identical content hashes, candidate coordination edges evaluate four independent signals:

| Signal Component | Weight ($\mathbf{w}$) | Description | Mathematical Evaluation |
|---|---|---|---|
| **Temporal Burst** | 0.30 | Surge of distinct accounts acting within a tight window | $\min\left(\frac{N_{\text{actors}}}{20}, 1.0\right)$ within 60s window |
| **Target Concentration** | 0.35 | Convergence on a single victim account or resource | $\frac{\max \text{flags targeting account } v}{\sum \text{burst actors}}$ |
| **Character-Trigram Similarity** | 0.20 | Paraphrased intent across burst messages | Pairwise character-trigram Jaccard: $\frac{\|T_A \cap T_B\|}{\|T_A \cup T_B\|}$ |
| **Cohort Overlap** | 0.15 | Fraction of accounts created in same 24h cohort | Fraction of actors with $\|t_{\text{created}, i} - t_{\text{created}, j}\| < 86,400\text{s}$ |

### Composite Incident Risk Score
$$\text{Composite Score} = (0.30 \cdot S_{\text{temporal}}) + (0.35 \cdot S_{\text{target}}) + (0.20 \cdot S_{\text{semantic}}) + (0.15 \cdot S_{\text{cohort}})$$

When $\text{Composite Score} \ge 0.65$, a structured incident is recorded.

---

## 3. Time-Decayed Pairwise Edge Weighting

Coordination relationships are not permanent; actors that coordinated once should not remain permanently penalized if the behavior ceases.

Edge weights between actors $i$ and $j$ decay exponentially over time:

$$W_{ij}(t) = \sum_{k} s_k \cdot e^{-\lambda (t - t_k)}$$

Where:
- $\lambda = 0.000002$ (signal weight halves in approximately 96 hours without reinforcement)
- $s_k$ is the composite signal injected during burst $k$
- Edges are updated using PostgreSQL `ON CONFLICT DO UPDATE` with exponential decay functions directly in SQL.

---

## 4. Explainable Evidence Output (`coordination_incident`)

Every recorded incident maintains a strict boundary between **observed facts** and **inferred risk**:

```json
{
  "incident_id": "9b1deb4d-3b7d-4bad-9bdd-2b0d7b3dcb6d",
  "burst_window_seconds": 60,
  "distinct_actors": 18,
  "target_user_id": 40182,
  "target_concentration": 0.8889,
  "max_semantic_similarity": 0.7240,
  "cohort_overlap_ratio": 0.4500,
  "inferred_risk_label": "SUSPECTED_COORDINATED_HARASSMENT",
  "composite_score": 0.8125,
  "recommended_action": "QUEUE_REVIEW",
  "is_false_positive_candidate": false,
  "detected_at": "2026-11-17T09:00:00Z",
  "expires_at": "2026-11-17T09:30:00Z"
}
```

### False-Positive Safeguards
Legitimate synchronised events (e.g. live sports match goals, breaking news announcements) feature massive actor bursts. However, genuine discussions exhibit high **target diversity** ($\text{targetConcentration} < 0.30$).

The engine flags bursts with high actor counts but low target concentration as `is_false_positive_candidate = true`, preventing wrongful mass-censorship during major cultural moments.

---

## 5. Analytical Freshness & Graceful Fallback

The synchronous `DecisionEngine` queries pre-computed coordination scores via `CoordinationEngine.getScore(userId, tenantId)`:
- Returns `freshnessSeconds`, `isFresh()` (`freshnessSeconds < 600`), and `snapshotVersion`.
- `CoordinationScore.isElevatedRisk()` requires `isFresh() == true`. If the background worker is delayed past 10 minutes or unavailable, it yields a safe fallback (`isElevatedRisk() = false`), erring on the side of user access rather than blocking legitimate traffic on stale data.

### Synchronous Target Concentration

Async incidents only contain the actors observed at snapshot time, so a one-shot brigade account that never posts again can otherwise evade a snapshot. When an incoming request carries `targetUserId`, `DecisionEngine` also runs a cheap indexed `COUNT(DISTINCT user_id)` over `content` for the same `(tenant_id, target_external_user_id)` within the last 10 minutes:

- `>= 3` distinct prior actors → the current message is routed to `REVIEW` with `LIVE_TARGET_CONCENTRATION`, even before the next worker cycle.
- The check is fail-open: any lookup error leaves the request to the normal content/trust path.
- This lifts live campaign recall from `0.0%` (snapshot-only one-shot actors) to `91.4%` in the controlled adversarial workload while keeping benign FPR at `0.0%`. See [docs/benchmarks.md](../benchmarks.md).

