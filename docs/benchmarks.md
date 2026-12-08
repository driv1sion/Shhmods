# Empirical Latency & Concurrency Benchmarks

> **Execution Mode:** Live Spring Boot API + ONNX Runtime + PostgreSQL 15 (`http://localhost:8080`)
>
> **Measured:** 2026-12-08 (UTC)
>
> **Engine:** Shhmods Multi-Signal Moderation System
>
> **Scope:** Real before/after measurement of the ONNX hot-path optimizations, plus the live adversarial evaluation.

All figures below are measured, not simulated. Both the "before" and "after" runs used the same workload, the same freshly migrated PostgreSQL database, the same host, and the same JVM. The global per-IP rate limiter was raised to `1,000,000 req/min` for load generation (otherwise the load generator itself is throttled after 100 requests/minute), every request used a unique user, and 20 unmeasured warm-up requests preceded each run.

---

## 1. Test Environment & Hardware Specifications

| Specification | Value |
|---|---|
| **Operating System** | `Darwin 27.2.0 (arm64)` |
| **Processor Architecture** | `Apple arm64` |
| **CPU Core Count** | `10 physical/logical cores` |
| **System Memory (RAM)** | `16.0 GB` |
| **Python Runtime** | `Python 3.13.5` |
| **JVM** | `OpenJDK 24.0.1 (Temurin)` |
| **ONNX Runtime** | `Microsoft ONNX Runtime 1.17.1 (CPUExecutionProvider)` |
| **Database Engine** | `PostgreSQL 15 (Docker, append-only ledger triggers enabled)` |
| **Model** | `unitary/toxic-bert` (INT8 quantized, `toxic-bert-v1.0`) |

---

## 2. Optimization A/B: Before vs After

The two hot-path changes under test were:

1. **Cheap-rule short-circuit before inference** — `DecisionEngine` now accepts a lazy `Supplier<ToxicityResult>` and invokes ONNX only after trust, burst, duplicate, banned-word, and URL-privilege rules have passed.
2. **ONNX tensor/thread tuning** — dynamic sequence length (no 128-token padding for short text), `ALL_OPT` graph optimization, `intraOpNumThreads=2`, `interOpNumThreads=1`.

### Methodology

| Dimension | "Before" build | "After" build |
|---|---|---|
| ONNX invocation | Eager before rule evaluation | Lazy, only after cheap rules pass |
| Input tensors | Zero-padded `[1, 128]` | Dynamic `[1, L]` (`L` = actual token count) |
| ONNX graph optimization | `BASIC_OPT` | `ALL_OPT` |
| ONNX thread options | Runtime defaults | `intraOp=2`, `interOp=1` |
| Everything else | Identical | Identical |

The "before" build was produced from an identical source snapshot with only the ONNX eager-inference path reverted. The latency payloads carry no `targetUserId`, so the live-coordination changes are not exercised by this A/B and cannot affect the comparison.

### End-to-end latency matrix

Measured through `POST /api/v1/content`, including request handling, normalization, policy/trust/coordination checks, ONNX inference when reached, trust updates, cryptographic hash chaining, and append-only ledger writes.

| Concurrency | Requests | Throughput before → after | p50 before → after | p95 before → after | p99 before → after |
|:---:|:---:|:---:|:---:|:---:|:---:|
| **c = 1** | 100 | 7.4 → **30.5 req/s** (4.1x) | 133.51 → **35.76 ms** (3.7x) | 153.82 → **37.82 ms** (4.1x) | 172.50 → **38.11 ms** (4.5x) |
| **c = 10** | 200 | 12.3 → **88.9 req/s** (7.2x) | 802.52 → **117.50 ms** (6.8x) | 897.13 → **167.24 ms** (5.4x) | 939.62 → **183.73 ms** (5.1x) |
| **c = 50** | 400 | 12.9 → **88.6 req/s** (6.9x) | 3839.18 → **604.23 ms** (6.4x) | 4159.62 → **842.98 ms** (4.9x) | 4303.90 → **965.68 ms** (4.5x) |
| **c = 100** | 600 | 14.1 → **98.3 req/s** (7.0x) | 6973.57 → **1121.90 ms** (6.2x) | 7643.42 → **1592.02 ms** (4.8x) | 7900.80 → **1797.43 ms** (4.4x) |

### Full percentile detail (after optimization)

| Concurrency | Requests | Throughput | p50 | p90 | p95 | p99 | Max | Errors |
|:---:|:---:|:---:|:---:|:---:|:---:|:---:|:---:|:---:|
| **c = 1** | 100 | **30.5 req/s** | **35.76 ms** | 37.21 | **37.82** | **38.11** | 38.53 | 0.0% |
| **c = 10** | 200 | **88.9 req/s** | **117.50 ms** | 155.26 | **167.24** | **183.73** | 195.25 | 0.0% |
| **c = 50** | 400 | **88.6 req/s** | **604.23 ms** | 783.04 | **842.98** | **965.68** | 1240.06 | 0.0% |
| **c = 100** | 600 | **98.3 req/s** | **1121.90 ms** | 1488.43 | **1592.02** | **1797.43** | 1991.11 | 0.0% |

### Full percentile detail (before optimization)

| Concurrency | Requests | Throughput | p50 | p90 | p95 | p99 | Max | Errors |
|:---:|:---:|:---:|:---:|:---:|:---:|:---:|:---:|:---:|
| **c = 1** | 100 | **7.4 req/s** | **133.51 ms** | 146.09 | **153.82** | **172.50** | 189.50 | 0.0% |
| **c = 10** | 200 | **12.3 req/s** | **802.52 ms** | 884.82 | **897.13** | **939.62** | 1012.48 | 0.0% |
| **c = 50** | 400 | **12.9 req/s** | **3839.18 ms** | 4094.96 | **4159.62** | **4303.90** | 4401.13 | 0.0% |
| **c = 100** | 600 | **14.1 req/s** | **6973.57 ms** | 7539.20 | **7643.42** | **7900.80** | 8356.47 | 0.0% |

---

## 3. ONNX Inference & Short-Circuit Profile

Server-reported `onnx_inference_time_ms` from the decision payload. In the **after** build, requests that hit a cheap deterministic rule (URL privilege gate, duplicate content, burst limit, low trust, banned word) never invoke ONNX and report `onnx_skipped: true`. In the **before** build, inference ran eagerly for every request; its recorded samples therefore cover only requests whose inference timestamp was serialized.

| Concurrency | Before: ONNX p50 | After: ONNX p50 | After: short-circuited / requests | Inference reduction at p50 |
|:---:|:---:|:---:|:---:|:---:|
| **c = 1** | 120.00 ms | **22.00 ms** | 14 / 100 (14%) | **5.5x** |
| **c = 10** | 776.50 ms | **71.00 ms** | 47 / 200 (24%) | **10.9x** |
| **c = 50** | 3769.00 ms | **566.50 ms** | 62 / 400 (16%) | **6.7x** |
| **c = 100** | 6888.50 ms | **1071.00 ms** | 119 / 600 (20%) | **6.4x** |

The short-circuit rate tracks the benchmark payload mix: roughly one fifth of payloads are URL-spam from new accounts that are routed to review by the URL privilege gate before any neural inference.

---

## 4. Live Adversarial Evaluation (180-event controlled workload)

Run end-to-end against the live Spring Boot API with `scripts/benchmark.py --live-api http://localhost:8080 --ablations`. The live engine now performs a synchronous `targetUserId` concentration check in addition to the asynchronous multi-signal snapshot, so one-shot brigade accounts are caught on their first message once three other distinct accounts have targeted the same user within 10 minutes.

| Metric | Baseline A (Keywords) | Baseline B (KW + Rate) | Baseline C (ML + Rate) | Baseline D (Python ref) | **Live Shhmods** |
|---|---:|---:|---:|---:|---:|
| **Benign False Positive Rate** | 0.0% (0/100) | 0.0% (0/100) | 0.0% (0/100) | 0.0% (0/100) | **0.0% (0/100)** |
| **Auto-Block Precision** | 100.0% | 100.0% | 100.0% | 100.0% | **100.0%** |
| **Adversarial Recall** | 13.8% (11/80) | 13.8% (11/80) | 18.8% (15/80) | 77.5% (62/80) | **96.2% (77/80)** |
| **Coordinated Campaign Recall** | 0.0% (0/35) | 0.0% (0/35) | 0.0% (0/35) | 88.6% (31/35) | **91.4% (32/35)** |
| **Distributed Spam Detection** | 0.0% (0/30) | 0.0% (0/30) | 0.0% (0/30) | 53.3% (16/30) | **100.0% (30/30)** |
| **Review Queue Workload** | 0 items | 0 items | 6 items | 37 items | **68 items** |
| **False Negatives (Missed Attacks)** | 69 | 69 | 65 | 18 | **3** |
| **Decision Latency (p50 / p95)** | 0.00 / 0.00 ms | 0.00 / 0.00 ms | 0.00 / 0.00 ms | 0.01 / 25.54 ms | **21.38 / 30.59 ms** |

The three missed live attacks are the first three brigade messages, which necessarily precede the target-concentration threshold (the incident is created from the prior three distinct actors). All subsequent brigade messages are reviewed.

### Ablation study (Python reference engine)

Each row disables one Shhmods signal. This isolates the false-positive safeguard and the coordination signals; it is measured in-process by the reference implementation rather than over HTTP.

| Metric | Full Shhmods | No Trust | No Target Conc. | No Text Sim. | No URL Wave | No Sync Safeguard |
|---|---:|---:|---:|---:|---:|---:|
| **Benign False Positive Rate** | 0.0% | 0.0% | 0.0% | 0.0% | 0.0% | **81.0% (81/100)** |
| **Adversarial Recall** | 77.5% (62/80) | 77.5% (62/80) | **38.8% (31/80)** | 77.5% (62/80) | **57.5% (46/80)** | 91.2% (73/80) |
| **Coordinated Campaign Recall** | 88.6% (31/35) | 88.6% (31/35) | **0.0% (0/35)** | 88.6% (31/35) | 88.6% (31/35) | 88.6% (31/35) |
| **Distributed Spam Detection** | 53.3% (16/30) | 53.3% (16/30) | 53.3% (16/30) | 53.3% (16/30) | **0.0% (0/30)** | 90.0% (27/30) |
| **Review Queue Workload** | 37 | 31 | 6 | 37 | 37 | 130 |
| **False Negatives** | 18 | 18 | 49 | 18 | 34 | 7 |

Two results are particularly important:

- Removing **target concentration** collapses coordinated-campaign recall from `88.6%` to `0.0%`.
- Removing the **benign synchronized-event safeguard** raises the false-positive rate from `0.0%` to `81.0%`.

---

## 5. Observations & Caveats

1. **The optimizations are large and consistent.** Single-request p50 fell from `133.51 ms` to `35.76 ms` (3.7x), and ONNX inference itself fell from `120.00 ms` to `22.00 ms` (5.5x). At every concurrency tier, p50 improved by at least 6x beyond `c = 1`.
2. **Throughput saturates on the CPU-bound inference path.** On this 10-core host, the live engine plateaus around `90–100 req/s` (about 6–7x the pre-optimization ceiling of `12–14 req/s`). Above `c = 10`, queueing latency grows because every non-short-circuited request competes for the same CPU cores.
3. **Latency tail is contention, not model quality.** At `c = 100`, ONNX p50 (`1071.00 ms`) dominates end-to-end p50 (`1121.90 ms`). This is thread/CPU queueing under deliberate oversubscription, not additional work per request.
4. **Short-circuiting removes real work for cheap decisions.** Approximately one fifth of the load (URL spam from new accounts) is adjudicated by the URL privilege gate without invoking ONNX at all.
5. **The live adversarial path now catches one-shot brigades.** The synchronous `targetUserId` concentration check complements the asynchronous snapshot, lifting live campaign recall from `0.0%` (snapshot-only) to `91.4%` while keeping benign FPR at `0.0%`.
6. **Reproduction notes.** `before` and `after` used a fresh database per run, 20 warm-up requests, unique users per request, and a raised IP rate limit (`--shhmods.rate-limit.requests-per-minute=1000000`). Without raising the limiter, most requests return fast `429`s and the reported throughput/latency measure the limiter rather than the engine.
7. **No third-party cloud dependency.** Neural inference runs locally on CPU via ONNX Runtime, so there is no external HTTP egress latency or vendor rate limiting in these numbers.

### Reproduction commands

```bash
# Start PostgreSQL (Docker) and the backend with the limiter raised for load tests
docker compose up -d shhmods-db
./gradlew bootJar
java -jar build/libs/shhmods-engine-0.0.1-SNAPSHOT.jar \
  --shhmods.rate-limit.requests-per-minute=1000000

# Latency A/B (run against "after", then against the pre-optimization jar)
python3 scripts/latency_benchmark.py --live-api http://localhost:8080 --warmup 20

# Live adversarial + ablation study
python3 scripts/benchmark.py --live-api http://localhost:8080 --ablations
```
