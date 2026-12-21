# Phase 1 baseline (B1, steady load, 1 worker)

The "before" number for later phases. Scenario B1 from `docs/specs/04-benchmarks.md`, run once.

## Setup

| | |
|---|---|
| Commit | `5352b6a` (+ local `compose.yaml` fixes) |
| Hardware | Intel i5-12450HX, 12 logical CPUs, 23 GB RAM, Linux 6.18 |
| JDK | OpenJDK 21.0.12.1 |
| k6 | v2.0.0, run on the same machine as the app (not isolated) |
| Postgres | `postgres:17.11-alpine` in compose, default settings |
| Worker | 1 scheduler thread, `fixedDelay=1000`, batch 50, sequential provider calls |
| Provider | in-process sim over HTTP (`/sim/send`), latency 50 ms, error 0, timeout 0 |
| Provider timeouts | connect 1000 ms, read 2000 ms |
| Load | `constant-arrival-rate` 200 req/s, 1 min warm-up (discarded) + 2 min measured |
| Mix | 20% OTP sms, 30% TXN email, 50% MARKETING sms, unique idempotency key per request |

Command: `k6 run k6/baseline.js`

## Result: API accept path (`POST /v1/notifications` → 202)

Measured phase only (24,000 requests).

| p50 | p95 | p99 | failed | dropped iterations |
|---|---|---|---|---|
| 6.44 ms | 14.17 ms | 22.23 ms | 0 | 0 |

Max over the whole run was 297 ms. Every response was 202.

## Result: delivery (worker side)

Checked about 20 s after k6 ended (about 3.5 min after the start):

| status | count |
|---|---|
| SENT | 3,328 |
| SENDING | 22 |
| QUEUED | 32,651 |

Unpublished outbox rows: 32,651. Nothing was lost or dead-lettered, the rest simply had not been
processed yet.

The worker delivered about 3,300 messages in about 3.5 minutes, roughly **16 msg/s**. That fits the
ceiling for one sequential worker: 1 / (50 ms provider latency + DB round trips) ≈ 20 msg/s.

## Reading

- The API is not the bottleneck at 200 req/s; the single worker is. At this rate the backlog grows
  by roughly 180 messages per second.
- So B1 here measures **acceptance** throughput, not delivery throughput. Delivery latency
  (create → SENT) was not measured and would be dominated by the backlog.
- This is the number Phase 2 (relay + Redis Streams + more workers) has to beat.

## Caveats

- Single run, no repeats (spec asks for at least 3, median and spread).
- Load generator and app share one machine.
- No ledger comparison was done: the in-process sim ledger was not read after the run.
- Redis was running but unused; its health indicator reported DOWN because the app has no Redis
  password configured.
