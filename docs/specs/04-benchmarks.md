# 04 — Benchmarks & observability

The CV numbers come from here. Rule: **run it, record it, then write it.** Never fill the README
table from memory or estimates.

## 1. Latency definitions (decide once, never change)

- **Accept latency**: client sends `POST` → receives `202`.
- **Dispatch latency** (the OTP metric): `created_at` → provider accepted (`SENT`).
- Report p50 / p95 / **p99**, never averages. Use Micrometer percentile histograms with explicit
  SLO buckets, not client-side `percentiles` (those cannot be aggregated across instances).

Target hypotheses (to be replaced by measured values, then tightened or explained):
OTP dispatch p99 under backlog stays within a small multiple of idle p99.

## 2. Scenarios (k6 + sim ledger)

| ID | Scenario | Produces |
|----|----------|----------|
| B1 | Steady load, all priorities, 1 worker | **Msgs/sec**, baseline p99 |
| B2 | OTP only, idle system | **OTP p99 idle** |
| B3 | Pre-load 100k–500k marketing, then OTP at steady rate | **OTP p99 under backlog** |
| B4 | Same backlog, workers 1 → 2 → 4 | **Drain time vs workers** |
| B5 | Kill `-9` a worker mid-run, drain to completion | **Lost / duplicated** (via ledger) |
| B6 | B1 with virtual threads on vs off | **Virtual vs platform** |
| B7 | Primary provider at 100% errors mid-run | Failover time, loss |
| B8 | Cache on/off (only if cache exists) | Hit rate, p99 before/after |

B3 is the headline. Run it with and without the OTP lane/quota to show the fix does something.

## 3. How not to produce fake numbers

- **Coordinated omission**: use k6 arrival-rate executors (`constant-arrival-rate`), not
  closed-loop VUs, for latency tests.
- Warm up the JVM (JIT) before measuring; discard the first minute.
- Run the load generator off the system under test (or CPU-pinned); record hardware, JDK, commit,
  `compose` limits with every result.
- Repeat each run ≥3 times, report median and spread.
- Simulator latency/error settings are part of the result; record them.
- Change **one variable** per comparison.
- Loss/dup numbers come from the **ledger + DB invariant query**, not from logs.

Invariant check after every reliability run:

```sql
-- accepted but never reached a terminal state (loss candidates)
select count(*) from notifications where status not in ('SENT','EXPIRED','DEAD');
```
and from the ledger: `count(id) = 0` → lost; `count > 1` → duplicate.

## 4. Metrics to expose

| Metric | Type | Labels |
|--------|------|--------|
| `herald_notifications_accepted_total` | counter | priority, channel |
| `herald_dispatch_latency_seconds` | histogram | priority |
| `herald_queue_depth` | gauge | stream (XLEN / pending / lag) |
| `herald_outbox_lag_seconds` | gauge | – |
| `herald_provider_attempts_total` | counter | provider, outcome |
| `herald_provider_circuit_state` | gauge | provider |
| `herald_retries_total` | counter | priority |
| `herald_dlq_total` | counter | reason |
| `herald_worker_inflight` | gauge | priority |
| `herald_ratelimit_denied_total` | counter | provider, priority |

Plus JVM/Hikari/Lettuce built-ins. Watch Hikari pending connections and Redis command latency when
hunting bottlenecks.

## 5. Grafana dashboard (provisioned from repo)

Panels: throughput by priority · dispatch p50/p95/p99 by priority · queue depth per stream · outbox
lag · provider outcomes + circuit state · retries/DLQ · worker in-flight · Hikari/JVM.
The dashboard JSON lives in `ops/grafana/` so the demo is reproducible.

## 6. Bottleneck hunting order (expect these)

1. DB write path (connection pool size, outbox insert, indexes, batch size of relay).
2. Relay poll interval (adds directly to OTP latency; consider `LISTEN/NOTIFY` for the OTP lane).
3. Hikari pool vs number of virtual threads.
4. Virtual-thread pinning on `synchronized` in JDK 21 (check `-Djdk.tracePinnedThreads`).
5. Redis round trips per message (pipeline, batch `XREADGROUP COUNT`).
6. Simulator itself becoming the bottleneck. Verify it is faster than what you test.

## 7. Results log

Every run is saved to `docs/results/YYYY-MM-DD-<scenario>.md` with: commit hash, hardware, config,
k6 summary, ledger counts. The README table links to these files.
