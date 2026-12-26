# Devlog

One entry per phase: what changed, what the numbers were, what surprised me.

## Phase 1: walking skeleton (2026-12-21)

**What changed**
- `POST /v1/notifications` with idempotency (unique `(client_id, key)` plus request hash), writing
  the notification and its outbox row in one transaction.
- One polling worker: claim a batch, call the provider outside any transaction, record the
  `delivery_attempts` row, move state with conditional UPDATEs.
- Provider is now an HTTP call. The simulator is exposed under `/sim` with a ledger and runtime
  tuning, and `HttpProviderClient` turns a read timeout into `TIMEOUT` (outcome unknown) and sends
  the request id as `Idempotency-Key`. The in-memory sim stays as the test fake.
- k6 baseline script (`k6/baseline.js`).

**Exit check**
- Same idempotency key x50 concurrent gives 1 notification and 1 outbox row:
  `IdempotencyCurrencyTest`, passing.
- k6 baseline recorded in `docs/results/phase1.md`.

**Numbers** (200 req/s, 2 min measured, 1 worker, sim latency 50 ms)
- API accept path: p50 6.4 ms, p95 14.2 ms, p99 22.2 ms, 0 errors.
- Delivery: about 16 msg/s. After about 3.5 min only 3,328 of 36,001 were `SENT`; 32,651 still
  `QUEUED`.

**What surprised me**
- The API is nowhere near the limit at 200 req/s; the single sequential worker is, at roughly
  `1 / provider latency`. So B1 measures acceptance, not delivery, and the Phase 2 target is the
  worker side, not the API.
- A `TIMEOUT` is only real if the provider can actually hang. The sim sleeps past the client's
  read timeout after writing to the ledger, which is the "accepted, answer lost" case Phase 3 needs.
- `compose.yaml` had never been started: undefined `redis-data` volume, and a `container_name`
  copied from another project that collided with a running container.
- Redis requires a password that `application.yaml` does not set, so the Redis health indicator is
  DOWN and the overall `/actuator/health` too. Harmless now, must be fixed in Phase 2.

**Known gaps carried forward**
- Baseline is a single run on a shared machine, no ledger comparison, no end-to-end latency.
- `/sim/*` is open in every environment.

## Phase 2: Redis Streams and priority lanes (2026-12-23)

**What changed**
- The relay moves outbox rows into `notif:otp|txn|marketing`; workers read them through a consumer group.
- Each stream has its own worker thread and concurrency limit, so OTP permits are never shared.
- Each stream also has its own relay thread (`e22b067`); the OTP lane polls every 100 ms, the others every 1 s.
- Roles are chosen by configuration (`herald.worker.streams`), not by Spring profiles as spec 01 describes.
- Shared workers do not read `txn` before `marketing` as spec 02 says: each has its own permits.

**Exit check**
- With 100,000 marketing queued, OTP p99 matches the idle p99, both with the backlog in Redis and with
  it still in the outbox: [results](results/2026-12-22-phase2.md).

**What surprised me**
- Separate streams were not enough. While one relay loop drained the outbox in `id` order, an OTP
  written after a blast waited behind it: burst p99 was 7003 ms.

## Phase 3: retry, DLQ, dedupe, crash recovery (2026-12-26)

**What changed**
- Retry with full jitter; due retries go back through the outbox.
- Attempts, delay and backoff are set per priority (`herald.retry.policies`): OTP 3 attempts with a flat
  500 ms ceiling, TXN 3 and MARKETING 6 with a ceiling doubling from 2 s and 10 s.
- DLQ with list and replay endpoints; a replay gets a fresh retry budget.
- Stale stream entries are reclaimed (`XPENDING` + `XCLAIM`); a lease and the attempt number fence the old owner.
- The simulator can drop duplicate request ids.
- A reconciler re-enqueues unfinished notifications after Redis loses data, and the worker creates
  the consumer groups again.

**Exit check**
- Every spec 02 §8 item except failover has an automated test, passing (68 tests in the suite).
- The failover and half-open item moved to the Phase 4 exit check: it needs the circuit breaker.
- The test for a killed worker simulates it; the real `kill -9` is `k6/killtest.py`, which CI does not run.

**Numbers**
- Kill test and `FLUSHALL` run: [results](results/2026-12-25-phase3.md).

**What surprised me**
- Without provider dedupe, one `kill -9` of the TXN worker delivered 21 to 24 messages twice.
- Losing Redis also loses the consumer groups, which were only created at startup.
- A test can be green for the wrong reason: two new tests still passed until the code they guard was
  broken on purpose and they were fixed.

**Known gaps carried forward**
- `provider_channels.dedupe` is not wired to the simulator.

