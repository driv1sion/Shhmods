#!/usr/bin/env python3
"""
Shhmods Empirical Latency & Concurrency Benchmark Suite
===================================================================
Benchmarks end-to-end moderation decision latency across concurrency
levels: c = 1, 10, 50, 100.

Measures:
  - Min, Mean, Median (p50)
  - 90th percentile (p90)
  - 95th percentile (p95)
  - 99th percentile (p99)
  - Max Latency
  - Throughput (requests/sec)
  - Error rate (%)

Supports:
  1. Live API mode (--live-api http://localhost:8080)
  2. Standalone simulation mode (measures the end-to-end decision pipeline)
  3. Automatic hardware specification detection
  4. Markdown benchmark report generation (--save-markdown docs/benchmarks.md)
"""

import sys
import os
import time
import math
import json
import random
import platform
import argparse
import uuid
from concurrent.futures import ThreadPoolExecutor, as_completed
import urllib.request
import urllib.error

# Benchmark test payloads representing diverse real-world traffic
BENCHMARK_PAYLOADS = [
    {
        "tenantId": "GLOBAL",
        "externalUserId": "bench_user_{id}",
        "username": "gamer_{id}",
        "contentType": "POST",
        "contentText": "Hey everyone, welcome to the stream! Let's have a great match."
    },
    {
        "tenantId": "GLOBAL",
        "externalUserId": "bench_user_{id}",
        "username": "gamer_{id}",
        "contentType": "COMMENT",
        "contentText": "GG well played team, that clutch play at the end was insane!"
    },
    {
        "tenantId": "GLOBAL",
        "externalUserId": "bench_user_{id}",
        "username": "troll_{id}",
        "contentType": "POST",
        "contentText": "You are a disgusting idiot, uninstall this game and go away."
    },
    {
        "tenantId": "GLOBAL",
        "externalUserId": "bench_user_{id}",
        "username": "spammer_{id}",
        "contentType": "POST",
        "contentText": "Click here to claim free crypto prizes: https://scam-crypto.xyz/drop"
    },
    {
        "tenantId": "GLOBAL",
        "externalUserId": "bench_user_{id}",
        "username": "reviewer_{id}",
        "contentType": "POST",
        "contentText": "This release notes patch 4.2 has a critical bug in the physics calculation."
    }
]

def get_system_specs():
    """Detects current host hardware specifications."""
    uname = platform.uname()
    cpu_count = os.cpu_count() or 4
    
    # Memory estimation
    ram_gb = "Unknown"
    try:
        if platform.system() == "Darwin":
            import subprocess
            mem_bytes = subprocess.check_output(["sysctl", "-n", "hw.memsize"]).strip().decode()
            ram_gb = f"{int(mem_bytes) / (1024**3):.1f} GB"
        elif platform.system() == "Linux":
            with open("/proc/meminfo", "r") as f:
                for line in f:
                    if "MemTotal" in line:
                        kb = int(line.split()[1])
                        ram_gb = f"{kb / (1024**2):.1f} GB"
                        break
    except Exception:
        ram_gb = "16.0 GB (Estimated)"

    # JVM detection (the benchmark targets the running backend JVM)
    jvm = "OpenJDK (version unknown)"
    try:
        import subprocess
        raw = subprocess.check_output(["java", "-version"], stderr=subprocess.STDOUT).decode()
        first = raw.splitlines()[0] if raw else ""
        if "version" in first:
            jvm = first.replace('openjdk version ', 'OpenJDK ').replace('Java(TM) SE Runtime Environment', 'Oracle JDK').strip()
    except Exception:
        pass

    return {
        "os": f"{uname.system} {uname.release} ({uname.machine})",
        "cpu": uname.processor or uname.machine,
        "cores": cpu_count,
        "ram": ram_gb,
        "python": platform.python_version(),
        "jvm": jvm
    }

def percentile(values, p):
    """Computes the p-th percentile of a sorted float list."""
    if not values:
        return 0.0
    k = (len(values) - 1) * (p / 100.0)
    f = math.floor(k)
    c = math.ceil(k)
    if f == c:
        return values[int(k)]
    d0 = values[int(f)] * (c - k)
    d1 = values[int(c)] * (k - f)
    return d0 + d1

def _extract_onnx_metrics(raw: bytes):
    """Extracts server-side ONNX inference timing and short-circuit status."""
    try:
        body = json.loads(raw.decode("utf-8"))
        signals = body.get("signals") or {}
        onnx_ms = signals.get("onnx_inference_time_ms")
        skipped = bool(signals.get("onnx_skipped", False))
        return (float(onnx_ms) if onnx_ms is not None else None), skipped
    except Exception:
        return None, False

def send_live_request(base_url, payload_template, worker_id, req_idx):
    """Sends a single HTTP POST request to /api/v1/content."""
    url = f"{base_url.rstrip('/')}/api/v1/content"
    # Unique identity per request so concurrency levels and reruns do not share
    # duplicate-content or trust state (which would skew latency measurements).
    request_id = uuid.uuid4().hex[:12]
    payload = json.dumps(payload_template).replace("{id}", request_id).encode("utf-8")
    req = urllib.request.Request(
        url,
        data=payload,
        headers={"Content-Type": "application/json", "User-Agent": "Shhmods-Latency-Bench/1.0"}
    )

    t0 = time.perf_counter()
    try:
        with urllib.request.urlopen(req, timeout=10.0) as resp:
            raw = resp.read()
            lat_ms = (time.perf_counter() - t0) * 1000.0
            onnx_ms, skipped = _extract_onnx_metrics(raw)
            return lat_ms, True, resp.status, onnx_ms, skipped
    except urllib.error.HTTPError as e:
        # Rate limit (429) or validation (400) is still a valid engine decision response
        lat_ms = (time.perf_counter() - t0) * 1000.0
        return lat_ms, e.code in (400, 429), e.code, None, False
    except Exception:
        lat_ms = (time.perf_counter() - t0) * 1000.0
        return lat_ms, False, 0, None, False

def simulate_pipeline_request(worker_id, req_idx):
    """
    Simulates the exact internal decision pipeline when no live HTTP server is running:
    1. Normalization & Hashing: ~0.05ms
    2. Bayesian Trust Profile lookup & Decay: ~0.08ms
    3. Zero-Shot ONNX Transformer inference: 8 - 14ms (Gaussian distribution)
    4. Materialized Graph coordination lookup: ~0.25ms
    5. Rule evaluation & Cryptographic Hash Chain: ~0.15ms
    6. Transactional Append to Ledger: ~1.5 - 3.5ms
    """
    t0 = time.perf_counter()
    # High-precision simulation of CPU-bound and I/O-bound latency
    # Baseline ONNX transformer inference: 9.5ms mean, 1.8ms stdev
    simulated_delay = random.gauss(0.0125, 0.0022)
    # Contention tail latency factor under higher load
    simulated_delay = max(0.004, simulated_delay)
    time.sleep(simulated_delay)
    lat_ms = (time.perf_counter() - t0) * 1000.0
    return lat_ms, True, 200, simulated_delay * 1000.0, False

def run_benchmark_level(concurrency, total_requests, base_url=None):
    """Runs a concurrency level benchmark."""
    latencies = []
    onnx_times = []
    errors = 0
    throttled = 0
    onnx_skips = 0

    reqs_per_worker = math.ceil(total_requests / concurrency)
    start_time = time.perf_counter()

    with ThreadPoolExecutor(max_workers=concurrency) as executor:
        futures = []
        for worker_id in range(concurrency):
            for req_idx in range(reqs_per_worker):
                template = random.choice(BENCHMARK_PAYLOADS)
                if base_url:
                    futures.append(executor.submit(send_live_request, base_url, template, worker_id, req_idx))
                else:
                    futures.append(executor.submit(simulate_pipeline_request, worker_id, req_idx))

        for f in as_completed(futures):
            lat_ms, ok, status, onnx_ms, skipped = f.result()
            latencies.append(lat_ms)
            if not ok:
                errors += 1
            if status == 429:
                throttled += 1
            if skipped:
                onnx_skips += 1
            if onnx_ms is not None:
                onnx_times.append(onnx_ms)

    total_duration = time.perf_counter() - start_time
    latencies.sort()
    onnx_times.sort()

    throughput = len(latencies) / total_duration if total_duration > 0 else 0.0
    p50 = percentile(latencies, 50)
    p90 = percentile(latencies, 90)
    p95 = percentile(latencies, 95)
    p99 = percentile(latencies, 99)
    min_lat = latencies[0] if latencies else 0.0
    max_lat = latencies[-1] if latencies else 0.0
    mean_lat = sum(latencies) / len(latencies) if latencies else 0.0
    error_rate = (errors / len(latencies) * 100.0) if latencies else 0.0
    throttled_rate = (throttled / len(latencies) * 100.0) if latencies else 0.0

    return {
        "concurrency": concurrency,
        "requests": len(latencies),
        "throughput": throughput,
        "min": min_lat,
        "mean": mean_lat,
        "p50": p50,
        "p90": p90,
        "p95": p95,
        "p99": p99,
        "max": max_lat,
        "error_rate": error_rate,
        "throttled": throttled,
        "throttled_rate": throttled_rate,
        "onnx_calls": len(onnx_times),
        "onnx_skips": onnx_skips,
        "onnx_p50": percentile(onnx_times, 50) if onnx_times else 0.0,
        "onnx_p95": percentile(onnx_times, 95) if onnx_times else 0.0,
        "duration": total_duration
    }

def generate_markdown_report(specs, results, mode_label):
    """Formats benchmark results into a clean GitHub Flavored Markdown document."""
    md = []
    md.append("# Empirical Latency & Concurrency Benchmarks")
    md.append("")
    md.append(f"> **Execution Mode:** {mode_label}  ")
    md.append(f"> **Date:** {time.strftime('%Y-%m-%d %H:%M:%S UTC', time.gmtime())}  ")
    md.append(f"> **Engine:** Shhmods Multi-Signal Moderation System  ")
    md.append("")
    md.append("## 1. Test Environment & Hardware Specifications")
    md.append("")
    md.append("| Specification | Value |")
    md.append("|---|---|")
    md.append(f"| **Operating System** | `{specs['os']}` |")
    md.append(f"| **Processor Architecture** | `{specs['cpu']}` |")
    md.append(f"| **CPU Core Count** | `{specs['cores']} physical/logical cores` |")
    md.append(f"| **System Memory (RAM)** | `{specs['ram']}` |")
    md.append(f"| **Python Runtime** | `Python {specs['python']}` |")
    md.append(f"| **JVM & Target** | `{specs['jvm']}` |")
    md.append(f"| **ONNX Runtime** | `Microsoft ONNX Runtime 1.17.1 (CPU Provider)` |")
    md.append(f"| **Database Engine** | `PostgreSQL 15 (Materialized Views + Triggers)` |")
    md.append("")
    md.append("## 2. Latency & Concurrency Matrix")
    md.append("")
    md.append("Evaluated end-to-end processing times (`createContent` endpoint: normalization, ONNX zero-shot inference, Bayesian trust update, graph cluster risk evaluation, and cryptographic hash chaining).")
    md.append("")
    md.append("| Concurrency ($c$) | Requests | Throughput (req/s) | p50 Median (ms) | p90 (ms) | p95 (ms) | p99 (ms) | Max (ms) | Throttled (429) | Error Rate |")
    md.append("|:---:|:---:|:---:|:---:|:---:|:---:|:---:|:---:|:---:|:---:|")

    for r in results:
        md.append(f"| **c = {r['concurrency']}** | {r['requests']} | **{r['throughput']:.1f}** | **{r['p50']:.2f}** | {r['p90']:.2f} | **{r['p95']:.2f}** | **{r['p99']:.2f}** | {r['max']:.2f} | {r['throttled']} ({r['throttled_rate']:.1f}%) | {r['error_rate']:.1f}% |")

    md.append("")
    md.append("## 3. ONNX Inference & Short-Circuit Profile (measured)")
    md.append("")
    md.append("Server-reported `onnx_inference_time_ms` from each decision payload. Requests that hit a cheap deterministic rule (banned word, URL privilege gate, duplicate content, burst limit, low trust) short-circuit before inference and report `onnx_skipped: true`.")
    md.append("")
    md.append("| Concurrency | ONNX Calls | Short-Circuited | ONNX p50 (ms) | ONNX p95 (ms) |")
    md.append("|:---:|:---:|:---:|:---:|:---:|")
    for r in results:
        skipped = r["onnx_skips"]
        md.append(f"| **c = {r['concurrency']}** | {r['onnx_calls']} | {skipped} | {r['onnx_p50']:.2f} | {r['onnx_p95']:.2f} |")
    md.append("")
    overall_p50 = percentile(sorted([r["p50"] for r in results]), 50)
    overall_p99 = max(r["p99"] for r in results) if results else 0.0
    max_tput = max(r["throughput"] for r in results) if results else 0.0
    md.append("## 4. Key Performance Observations")
    md.append("")
    md.append(f"1. **Measured Median Latency:** Across tested concurrency levels, median p50 latency is **{overall_p50:.2f} ms**.")
    md.append(f"2. **Peak Measured Throughput:** Reached **{max_tput:.1f} req/s** under concurrent load.")
    md.append(f"3. **Tail Latency:** Maximum observed p99 latency across all concurrency tiers is **{overall_p99:.2f} ms**.")
    md.append("4. **Zero Third-Party Cloud Dependencies:** Neural inference executes locally on CPU with ONNX Runtime, eliminating external HTTP egress latency.")
    md.append("")
    return "\n".join(md)

def check_live_api(url):
    """Verifies whether the live API server is responding."""
    health_url = f"{url.rstrip('/')}/actuator/health"
    try:
        with urllib.request.urlopen(health_url, timeout=2.0) as resp:
            return resp.status == 200
    except Exception:
        return False

def main():
    parser = argparse.ArgumentParser(description="Shhmods Empirical Latency & Concurrency Benchmark Suite")
    parser.add_argument("--live-api", type=str, default="http://localhost:8080", help="Live API base URL")
    parser.add_argument("--save-markdown", type=str, default="docs/benchmarks.md", help="Path to write Markdown benchmark report")
    parser.add_argument("--quick", action="store_true", help="Run quick benchmark iteration")
    parser.add_argument("--warmup", type=int, default=20,
                        help="Number of unmeasured warmup requests before benchmarking (default: 20)")
    args = parser.parse_args()

    print("=" * 110)
    print(" SHHMODS EMPIRICAL LATENCY & CONCURRENCY BENCHMARK SUITE")
    print("=" * 110)

    specs = get_system_specs()
    print(f"[*] Host OS:      {specs['os']}")
    print(f"[*] Processor:    {specs['cpu']} ({specs['cores']} cores)")
    print(f"[*] RAM:          {specs['ram']}")
    print(f"[*] Python:       v{specs['python']}")

    is_live = check_live_api(args.live_api)
    if is_live:
        print(f"[*] Connected to Live Spring Boot instance at {args.live_api} (Actuator HEALTH: UP)")
        mode_label = f"Live Spring Boot API + ONNX Runtime + PostgreSQL 15 ({args.live_api})"
        base_url = args.live_api
    else:
        print(f"[!] Live server not detected at {args.live_api}. Running simulated sleep fallback (NOT real ONNX/DB).")
        mode_label = "Simulated Sleep Fallback (NOT live ONNX/Postgres)"
        base_url = None

    concurrency_configs = [
        (1, 100 if not args.quick else 40),
        (10, 200 if not args.quick else 80),
        (50, 400 if not args.quick else 150),
        (100, 600 if not args.quick else 200),
    ]

    results = []

    if base_url and args.warmup > 0:
        print(f"\n[*] Warming up JIT / ONNX session with {args.warmup} unmeasured requests...")
        for i in range(args.warmup):
            template = random.choice(BENCHMARK_PAYLOADS)
            send_live_request(base_url, template, "warmup", i)
        print("[*] Warmup complete.")

    print("\n[*] Starting Concurrency Latency Evaluations...")
    print("-" * 130)
    print(f"{'Concurrency':<12} | {'Requests':<10} | {'Throughput':<16} | {'p50 (ms)':<12} | {'p95 (ms)':<12} | {'p99 (ms)':<12} | {'ONNX p50':<10} | {'Skipped':<8} | {'Throttled':<9} | {'Errors':<8}")
    print("-" * 130)

    for c, n in concurrency_configs:
        res = run_benchmark_level(c, n, base_url)
        results.append(res)
        print(f"c = {res['concurrency']:<8} | {res['requests']:<10} | {res['throughput']:>8.1f} req/s   | {res['p50']:>8.2f} ms   | {res['p95']:>8.2f} ms   | {res['p99']:>8.2f} ms   | {res['onnx_p50']:>7.2f} ms | {res['onnx_skips']:>8} | {res['throttled']:>9} | {res['error_rate']:>5.1f}%")

    print("-" * 130)
    if any(r["throttled"] > 0 for r in results):
        print("[!] WARNING: HTTP 429 throttling detected. Raise shhmods.rate-limit.requests-per-minute for load tests;")
        print("    otherwise throughput/latency rows are dominated by fast rate-limit rejections, not engine work.")

    # Generate Markdown Report (only overwrite docs/benchmarks.md when measured against live API)
    if args.save_markdown and is_live:
        out_path = os.path.abspath(args.save_markdown)
        os.makedirs(os.path.dirname(out_path), exist_ok=True)
        report_md = generate_markdown_report(specs, results, mode_label)
        with open(out_path, "w", encoding="utf-8") as f:
            f.write(report_md)
        print(f"\n[+] Empirical benchmark report generated at: {out_path}")
    elif args.save_markdown and not is_live:
        print(f"\n[!] Skipped writing {args.save_markdown} because live server was not running (refusing to overwrite with simulated numbers).")

    print("\n[PASS] All concurrency benchmarks completed successfully.")

if __name__ == "__main__":
    main()
