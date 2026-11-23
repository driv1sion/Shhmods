# Shhmods: Adaptive & Explainable Content Moderation Engine

Shhmods is a self-hosted content moderation decision engine. It pairs local multi-label transformer classification with multi-signal coordination detection, multidimensional behavioral trust decay, and an append-only decision ledger.

The engine evaluates content against deterministic policy rules, applies tiered enforcement actions, and provides human appeal workflows and counterfactual policy simulation.

---

## Key Challenges Addressed

Traditional content moderation pipelines frequently face three operational problems:

1. **Context Blindness & Over-Enforcement:** Isolated toxicity classifiers evaluate text without behavioral history, often penalizing benign users for quotes, reclaimed slang, sarcasm, or heated but non-coordinated discussions.
2. **Evasion by Distributed Swarms:** Coordinated bad actors bypass keyword filters and per-account rate limits by rotating accounts, paraphrasing text, and coordinating bursts across multiple targets.
3. **Opaque & Irreversible Enforcement:** Black-box third-party APIs make decisions difficult to audit or appeal. Erroneous decisions permanently taint user standing, and policy changes cannot be tested against historical traffic before deployment.

---

## Core Principles

- **Moderate behavior in context:** An isolated offensive term from an established user requires different friction than a synchronized burst of new accounts targeting a single user.
- **Calibrated, least-restrictive enforcement:** Enforcement actions reflect risk and model certainty rather than binary permanent bans:
  - `ALLOW`: Passed all policy checks.
  - `ALLOW_WITH_MONITORING`: Passed checks, but flagged for provisional monitoring (e.g., brand-new accounts with low evidence).
  - `RATE_LIMIT` / `THROTTLE`: Velocity-based throttling when burst limits are exceeded (effective limits scaled by trust standing).
  - `REVIEW`: Held for human moderator evaluation (e.g., model abstention band, banned keyword matches, low-trust URLs, or suspected coordination).
  - `TEMPORARY_HIDE`: Soft-hidden with an immediate user appeal prompt.
  - `BLOCK`: Hard rejection for severe threats or repeat offenders with depleted standing.
  - `ESCALATE`: Priority routing for coordinated severe threat campaigns.
- **Explainable, auditable, and reversible:** Every decision records an immutable snapshot of all active signals at evaluation time into a SHA-256 chained ledger. Erroneous decisions can be reversed through an appeals workflow that restores content visibility and neutralizes trust penalties via compensating events.

---

## System Architecture

Shhmods decouples latency-critical synchronous decision evaluation from asynchronous background coordination analysis.

```mermaid
flowchart TD
    Client[Client / Webhook / Platform] -->|POST /api/v1/content with Idempotency-Key| API[Content Controller]

    subgraph SynchronousPath [Synchronous Decision Pipeline]
        API --> IdempotencyCheck{Idempotency Record?}
        IdempotencyCheck -->|Hit| CachedResp[Return Cached Response]
        IdempotencyCheck -->|Miss| FastRules[Text Normalization & Fast Rules]

        FastRules --> ONNX[Local ONNX Transformer Classifier]
        FastRules --> ReadState[Read User Trust Profile & Recent Burst Count]
        FastRules --> ReadCoord[Read Pre-computed Coordination Score]

        ONNX --> Evaluator[Deterministic Decision Engine]
        ReadState --> Evaluator
        ReadCoord --> Evaluator

        Evaluator --> Action[Moderation Decision & Explanation]
        Action --> DBTx[PostgreSQL Transaction]

        subgraph DBTransaction [Atomic Database Commit]
            DBTx --> SaveContent[Content Store]
            DBTx --> Ledger[Immutable Ledger with SHA-256 Chaining]
            DBTx --> TrustUpdate[Update User Trust & Record Trust Event]
            DBTx --> Outbox[Insert Outbox Event]
            DBTx --> FlagQueue[Content Flag Queue if Flagged]
            DBTx --> IdempotencyWrite[Save Idempotency Record]
        end
    end

    Action --> APIResponse[HTTP Moderation Response]

    subgraph AsynchronousPath [Asynchronous Background Pipeline]
        Schedule[Scheduled Worker: Every 2 Minutes] --> Worker[Coordination Worker]
        Worker --> Engine[Coordination Engine]

        SaveContent --> Engine
        FlagQueue --> Engine

        subgraph AnalysisPipeline [Multi-Signal Analysis Pipeline]
            Engine --> Burst[1. Temporal Burst Analysis: 60s Window]
            Engine --> Target[2. Target Concentration Evaluator]
            Engine --> Trigram[3. Pairwise Trigram Semantic Jaccard]
            Engine --> Cohort[4. Account Creation Cohort Detector]
        end

        AnalysisPipeline --> Incidents[(coordination_incident)]
        AnalysisPipeline --> Edges[(coordination_edge: Exponential Decay)]
        AnalysisPipeline --> SnapshotMeta[(coordination_snapshot_meta)]

        SnapshotMeta -.-> ReadCoord
        Incidents -.-> ReadCoord

        Outbox --> OutboxProc[Outbox Event Table]
    end
```

---

## Core Subsystems

### 1. Multidimensional Behavioral Trust with Bayesian Uncertainty
- **Compartmentalized Standing:** Tracks user standing independently across three dimensions: `SPAM`, `HARASSMENT`, and `COORDINATION`.
- **Beta-Binomial Confidence Model:** User trust is modeled using positive evidence ($\alpha$) and decayed penalties ($\beta$):
  $$\text{Score} = \frac{\alpha}{\alpha + \beta}, \quad \text{Confidence} = 1 - \frac{1}{\sqrt{\alpha + \beta + 1}}$$
  New accounts begin with high uncertainty ($\text{confidence} < 0.35$), allowing policies to distinguish low-information users from confirmed repeat offenders.
- **Asymmetric Decay & Privilege Gating:** Infraction penalties decay exponentially over time ($W(t) = \beta \cdot e^{-\lambda \Delta t}$). However, restoring sensitive privileges (e.g., posting external links without human review) requires demonstrating sustained legitimate activity ($\alpha \ge 8$), preventing abusive accounts from recovering privileges simply by idling.

### 2. Multi-Signal Coordination Detection
- **Decoupled Asynchronous Mining:** Full-graph traversals are executed asynchronously by `CoordinationWorker` every 2 minutes, preventing synchronous ingestion latency spikes.
- **Four-Signal Fusion:** Rather than relying exclusively on identical payload hashes, candidate bursts evaluate:
  1. *Temporal Burst ($w = 0.30$):* Surge of $\ge 3$ distinct accounts acting within a 60-second window.
  2. *Target Concentration ($w = 0.35$):* Convergence of burst actors targeting the same user.
  3. *Semantic Similarity ($w = 0.20$):* Pairwise character-trigram Jaccard similarity across burst texts ($\text{sim} > 0.60$).
  4. *Cohort Overlap ($w = 0.15$):* Fraction of accounts registered within the same 24-hour cohort window.
- **Time-Decayed Pairwise Graph Edges:** Relationships between coordinated actor pairs decay exponentially in the `coordination_edge` table:
  $$W_{ij}(t) = \sum_{k} s_k \cdot e^{-\lambda (t - t_k)}, \quad \lambda = 0.000002 \text{ (halves in } \approx 96 \text{ hours)}$$
- **False-Positive Safeguards:** Legitimate synchronized events (such as live sporting moments or breaking announcements) feature high actor counts but low target concentration ($\text{targetConcentration} < 0.30$). The engine marks these as false-positive candidates rather than applying coordinated swarm sanctions.

### 3. Deterministic Policy Replay & Counterfactual Simulation
- **Decoupled Feature Snapshots:** When content is evaluated, an immutable JSONB snapshot of all active signals is recorded in `moderation_event.signals`.
- **Zero-Reinference Simulation:** The `PolicySimulationService` replays historical snapshots against candidate `PolicyConfig` rules without running neural network inference or mutating production data.
- **Impact Metrics:** Generates a decision transition matrix (e.g., `BLOCK -> REVIEW`), estimated false-positive reduction rate, hourly review queue workload delta, and sample changed events.

### 4. Reversible Enforcement & Human Appeals Workflow
- **Progressive Recourse:** Flagged content can be held in `REVIEW` or soft-hidden (`TEMPORARY_HIDE`) with appeal eligibility.
- **Audit & Compensation Loop:** When a moderator overturns an enforcement action via `POST /api/v1/admin/appeals/{id}/resolve`:
  - Content visibility is restored (`is_visible = true`).
  - Active content flags are resolved (`status = 'RESOLVED'`).
  - A compensating reversal is applied to the user's trust profile and original infraction records are marked `is_contested = true`.
  - The immutable ledger status is updated non-destructively to `OVERTURNED_ON_APPEAL`.

### 5. Local Multi-Label Transformer Classification
- **In-Process Inference:** Powered by **Microsoft ONNX Runtime** in Java with a quantized transformer (`unitary/toxic-bert`, ~106 MB) and pure-Java WordPiece tokenization (30,522 vocabulary tokens).
- **Multi-Label Outputs:** Generates probabilities across 6 categories: `toxic`, `severe_toxic`, `obscene`, `threat`, `insult`, `identity_hate`.
- **Model Abstention:** Predictions in the ambiguous zone $[0.50, 0.80)$ without severe threats trigger model abstention (`signals.model_abstained = true`), routing content to human `REVIEW` with minor provisional friction rather than executing automated hard blocks.

---

## API Reference

### 1. Submit Content for Moderation
Evaluates text synchronously against deterministic rules, ML classifiers, and trust standing.

```http
POST /api/v1/content
Content-Type: application/json
Idempotency-Key: req_msg_98412491

{
  "tenantId": "gaming_forum",
  "externalUserId": "discord_84920194",
  "username": "community_member",
  "contentText": "Check out this link: https://example.com/item",
  "contentType": "FORUM_POST"
}
```

#### Response (`201 Created` or `200 OK` on idempotency hit)
```json
{
  "contentId": 1042,
  "decision": "REVIEW",
  "reason": "Suspicious URL from unverified or low-trust user",
  "signals": {
    "account_age_days": 1.2,
    "spam_trust": 45.0,
    "coord_risk_score": 0.68,
    "coord_in_cluster": false,
    "coord_freshness_seconds": 2,
    "coord_snapshot_version": 420,
    "coord_is_fallback": false,
    "onnx_toxic": false,
    "onnx_toxicity_score": 0.041,
    "contains_url": true,
    "model_version": "toxic-bert-v1.0",
    "tokenizer_version": "bert-base-uncased",
    "trust_spam_score": 0.45,
    "trust_spam_confidence": 0.52
  },
  "eventId": "3c842b58-e4b5-4b09-bc0b-6c4f0b65f12a",
  "cached": false,
  "timestamp": "2026-11-23T05:50:12.345Z"
}
```

*Note: If rate limits are exceeded, the API returns `429 Too Many Requests` with the moderation response payload.*

### 2. User Appeals API
- **Submit Appeal:** `POST /api/v1/appeals` (Header: `X-User-Id`, Body: `tenantId`, `contentId`, `userExplanation`)
- **Get Appeal Status:** `GET /api/v1/appeals/{id}`

### 3. Admin & Moderation Operations
- **Appeals Inspection Queue:** `GET /api/v1/admin/appeals?tenant_id=GLOBAL&status=PENDING`
- **Resolve Appeal:** `POST /api/v1/admin/appeals/{id}/resolve` (Body: `action` (`OVERTURN` or `UPHOLD`), `moderatorId`, `resolutionNotes`, `restoreVisibility`)
- **Policy Simulation:** `POST /api/v1/admin/policy/simulate?tenant_id=GLOBAL&timeframe=LAST_24_HOURS`
- **Active Coordination Incidents:** `GET /api/v1/admin/coordination/incidents?tenant_id=GLOBAL`
- **Coordination Graph Edges:** `GET /api/v1/admin/coordination/edges?tenant_id=GLOBAL&min_weight=0.3`
- **Trigger Coordination Analysis:** `POST /api/v1/admin/coordination/analyse?tenant_id=GLOBAL`
- **Audit Ledger:** `GET /api/v1/admin/audit`
- **Redact Content (Privacy/GDPR):** `POST /api/v1/admin/content/{id}/redact`

---

## Adversarial Evaluation Lab

Shhmods includes a benchmark harness to compare moderation architectures against synthetic adversarial and benign event streams:

### Evaluated Baselines
1. **Baseline A:** Static Keyword & Regex Filter
2. **Baseline B:** Keyword Filter + Per-Account Token Bucket Rate Limiting
3. **Baseline C:** Supervised Toxicity Classifier + Per-Account Rate Limiting
4. **Baseline D:** Shhmods Engine (Multidimensional Trust + Coordination Graph + Calibrated Policy)

### Workload Scenarios
- **Legitimate Synchronized Event:** Benign burst from 80 users commenting simultaneously on live events (evaluates false positive resistance).
- **Isolated Violations:** Single toxic comments from distinct accounts (evaluates classifier precision and least-restrictive enforcement).
- **Distributed Rotating Spam:** Multiple accounts alternating spam links to stay under per-account velocity caps (evaluates link cluster detection).
- **Paraphrased Swarm Attack:** Coordinated harassment with non-identical text targeting a specific user (evaluates target concentration and trigram semantic similarity).

### Running Benchmarks
Run the adversarial comparison suite:
```bash
python3 scripts/benchmark.py
```

Run in CI mode with regression threshold bounds:
```bash
python3 scripts/benchmark.py --ci
# or via Gradle:
./gradlew benchmark
```

Run against a live Spring Boot instance:
```bash
python3 scripts/benchmark.py --live-api http://localhost:8080
```

Run the concurrency and latency benchmark:
```bash
python3 scripts/latency_benchmark.py --quick
# or via Gradle:
./gradlew latencyBenchmark
```

---

## Quickstart & Local Setup

### Prerequisites
- **Java 21 (JDK)**
- **Docker & Docker Compose**
- Python 3.9+ (standard library `urllib` is sufficient for benchmarks; `requests` is optional for simulator)

### 1. Download Model Assets
The quantized ONNX model and tokenizer vocabulary can be downloaded using the provided script:
```bash
./scripts/download_models.sh
```
*(The repository already includes the model and vocabulary assets in `src/main/resources/models/`.)*

### 2. Build and Test
Run unit and integration tests:
```bash
./gradlew test
```

Build the application archive:
```bash
./gradlew build
```

### 3. Run Services

#### Option A: Docker Compose (All Services)
Starts PostgreSQL 15, the Spring Boot engine, and the Admin UI:
```bash
docker compose up -d --build
```
- **Backend API:** `http://localhost:8080`
- **Actuator Health:** `http://localhost:8080/actuator/health`
- **Admin UI:** `http://localhost:80`

#### Option B: Local Development
1. Start PostgreSQL (e.g., via Docker):
   ```bash
   docker run --name shhmods-postgres -e POSTGRES_DB=shhmods -e POSTGRES_PASSWORD=password -p 5432:5432 -d postgres:15-alpine
   ```
2. Run the Spring Boot backend:
   ```bash
   ./gradlew bootRun
   ```
3. Run the Admin UI:
   ```bash
   cd admin-ui
   npm install
   npm run dev
   ```
   - **Backend API:** `http://localhost:8080`
   - **Admin UI (Vite):** `http://localhost:5173`
