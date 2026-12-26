# 03 — Roadmap

6 phases, about 5–6 weeks. A phase is done only when its **exit check** passes, not when the code
"looks finished". Each phase ends with a tagged commit and a short entry in `docs/devlog.md`
(what changed, what the numbers were, what surprised you).

## Baseline housekeeping (before Phase 1)

- Pin image versions in `compose.yaml` (`postgres:17`, `redis:7`), not `latest`.
- Fill `pom.xml` name/description, drop empty `<licenses>/<developers>/<scm>` blocks.
- Add Flyway `V1__init.sql`; set `spring.jpa.hibernate.ddl-auto=validate`.
- Enable virtual threads: `spring.threads.virtual.enabled=true` (keep it switchable for the
  comparison benchmark).
- Add a CI skeleton that runs `./mvnw verify` (Testcontainers) on every push.

## Phase 1 — Walking skeleton (week 1)

API → Postgres → **one** worker → provider sim. No Redis yet; the worker polls the outbox.

Deliver: `POST /v1/notifications` with idempotency, state machine, `ProviderClient` + simulator with
ledger, `delivery_attempts`, first k6 script.

Exit check:
- Same idempotency key ×50 concurrent → 1 row (integration test).
- k6 baseline run recorded: throughput, p50/p95/p99, **stored in `docs/results/phase1.md`**. This is
  the "before" number everything else is compared against.

## Phase 2 — Redis Streams & priority lanes (week 2)

Deliver: relay (outbox → streams), three streams, consumer group, OTP worker role, shared worker
reading `txn` before `marketing`.

Exit check: with 100k marketing entries queued, an OTP submitted now reaches the provider without
waiting for the backlog (compare against phase 1 numbers).

## Phase 3 — Retry, DLQ, dedupe, crash recovery (week 3)

Deliver: backoff with jitter, `RETRY_WAIT` poller, DLQ + replay, provider request-id dedupe,
`XAUTOCLAIM` loop, lease/fencing, reconciler.

Exit check: every box in the failure-injection checklist
([02 §8](02-reliability-and-priority.md)) is an automated test, green, except "primary down →
failover, half-open", which needs the circuit breaker and is checked in Phase 4.

## Phase 4 — OTP quota, failover, SSE, demo page (week 4)

Deliver: Redis Lua token bucket with OTP reserve, circuit breaker + secondary provider, SSE hub,
single-screen demo page (fire OTP / burst marketing, live status feed, provider knobs).

Exit check: demo scenario works live: saturate provider with marketing, send OTP, watch it jump the
queue; kill primary, watch failover. The failure-injection box "primary down → failover, then
recovery via half-open" ([02 §8](02-reliability-and-priority.md)) is an automated test, green.

## Phase 5 — Performance & observability (week 5)

Deliver: Micrometer metrics (see [04](04-benchmarks.md)), provisioned Grafana dashboard as JSON in
repo, bottleneck hunt, virtual-vs-platform-thread comparison, cache **only if** a measured read
hotspot justifies it (likely `GET /notifications/{id}`; do not add it just to have a hit rate).

Exit check: each optimisation is a before/after pair with the same workload and a one-line cause
("Hikari pool 10 → 40 raised throughput X → Y because…").

## Phase 6 — CI/CD, deploy, kill test, README (week 6)

Deliver: GitHub Actions (build, test, image, deploy), Docker Compose prod file on the VPS,
scripted kill test (kill worker mid-run, then verify with the ledger), README results table filled
from real runs.

Exit check: a stranger can `git clone`, `docker compose up`, open the demo page, and reproduce one
benchmark from the README.

## Rules of engagement

1. Measure before optimising; no number, no optimisation.
2. One concern per PR. Tests in the same PR as the code.
3. If a result looks too good, assume a bug in the measurement first.
4. Anything claimed in the README must be reproducible with a script in the repo.
