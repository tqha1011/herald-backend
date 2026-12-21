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
