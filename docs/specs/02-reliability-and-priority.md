# 02 — Reliability & priority

The hard parts. Each section: the rule, the mechanism, how it is verified.

## 1. Delivery semantics

**Claim: at-least-once + de-duplication.** Never write "exactly-once" anywhere.

Where duplicates and losses can come from, and what covers each:

| Failure | Risk | Mitigation |
|---------|------|------------|
| Client retries `POST` | duplicate row | `Idempotency-Key` unique constraint |
| Crash between DB commit and `XADD` | loss | Outbox: unpublished rows are re-relayed |
| Crash between `XADD` and marking outbox published | duplicate stream entry | Worker checks DB state; conditional transition rejects it |
| Worker dies after provider call, before ack | duplicate send | `XAUTOCLAIM` re-delivers; provider-side idempotency token narrows it |
| **Provider timeout** | **unknown**: may or may not have been sent | Retry with the same provider idempotency token. Residual duplicate window stays. Document it. |
| Redis loses data | loss | Postgres is source of truth; a reconciler re-enqueues `QUEUED`/`RETRY_WAIT` rows older than N seconds |

Provider idempotency: send the Herald notification `id` as the provider request id. The simulator has
a `dedupe` switch. Run the kill test with it on and off; the difference is a real, honest number.

## 2. Priority isolation

Three layers, because one is not enough:

1. **Separate streams.** `notif:otp` never sits behind marketing entries.
2. **Separate capacity.** OTP gets its own worker role/process. Shared workers read `notif:txn`
   first and touch `notif:marketing` only when `txn` is empty *and* a marketing permit is free.
3. **Reserved provider quota** (below). Without this, OTP still starves at the provider's rate limit
   even if workers are free.

Starvation guard: marketing must still make progress under constant TXN load. Use a small weighted
share (e.g. 1 in N reads) or promote entries older than a threshold. Pick one, measure it.

Worker concurrency: virtual threads are cheap but **unbounded**. Bound work with per-priority
`Semaphore`s (OTP permits are never shared with marketing). Also size the Hikari pool deliberately:
with thousands of virtual threads the DB pool, not the thread count, is the real limit.

## 3. Reserved quota for OTP

The provider enforces R requests/sec shared by everyone. Implement in Redis (Lua, atomic):

- One token bucket per provider, capacity and refill = R.
- OTP may take any token.
- Non-OTP may take a token only if `tokens > reserve` (e.g. 20% of R).
- Denied callers wait / re-queue with a short delay, they do not spin.

Verify: saturate with marketing at 10× R, fire OTP, assert OTP p99 stays inside the target.

## 4. Retry

- Retry on: timeout, 5xx, rate-limited. Do **not** retry on permanent rejection (bad number) → `DEAD`.
- Backoff: exponential with **full jitter**, per attempt: `random(0, min(cap, base * 2^n))`.
- Retries are scheduled in Postgres (`RETRY_WAIT` + `next_attempt_at`); a poller using
  `FOR UPDATE SKIP LOCKED` moves due rows back through the outbox. Durable across Redis loss.
- **OTP has a deadline.** If `now > expires_at`, mark `EXPIRED` and stop. A code delivered after it
  expired is worse than none. Use a short, flat schedule for OTP, a long one for marketing.
- Max attempts per priority, configurable.

## 5. Dead letter queue

- On exhaustion or non-retryable error: status `DEAD`, entry in `notif:dlq`, last error stored.
- Replay endpoint re-queues with a fresh attempt budget. Replay must be idempotent too.
- Metric + alert-worthy panel: DLQ size and rate.

## 6. Worker crash recovery

- Consumer group + `XACK` only after the DB state is committed.
- Each worker periodically runs `XAUTOCLAIM` with `min-idle-time` > worst-case provider timeout +
  margin, taking over entries from dead consumers.
- Claimed work is protected by the DB **lease** (`lease_until`) and conditional transition, so two
  workers can never both think they own a notification. Treat the lease as a fencing check.
- Pitfall: `min-idle-time` too low → healthy slow workers get robbed → duplicates. Too high →
  slow recovery. Tune with the kill test.

## 7. Provider failover

- Per-provider circuit breaker: closed → open on error-rate/timeout threshold → half-open probe.
- Open primary → route to `secondary`. Record `provider` on every attempt.
- Failover on timeout carries the same duplicate risk as §1: the primary may have sent it. Say so.
- Secondary also has a rate limit; the OTP reserve applies per provider.
- Verify: set primary error rate to 100% mid-run; expect near-zero loss and a visible switch in
  Grafana.

## 8. Failure-injection checklist (becomes automated tests)

- [ ] Same `Idempotency-Key` sent 50× concurrently → exactly one row.
- [ ] Kill relay between `XADD` and publish mark → no loss, duplicates absorbed.
- [ ] `kill -9` a worker mid-send → entry reclaimed, message reaches terminal state.
- [ ] Provider timeout storm → retries back off, no thundering herd (jitter visible).
- [ ] Primary down → failover, then recovery via half-open.
- [ ] Redis restarted → reconciler refills streams from Postgres.
- [ ] OTP past `expires_at` → `EXPIRED`, not sent.
