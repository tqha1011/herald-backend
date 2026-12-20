# 01 — Architecture

Status: draft v1. Targets are hypotheses until measured (see [04](04-benchmarks.md)).

## 1. Goals / non-goals

**Goals**
- One API for SMS, email, push. Three priority classes: `OTP`, `TXN`, `MARKETING`.
- OTP latency stays low while a large marketing backlog drains.
- No accepted message is lost. Duplicates are minimised and *measured*, not denied.
- Every message has a queryable, live status.

**Non-goals**: real providers, templates, admin UI, Kafka, Kubernetes, multi-region, exactly-once.

## 2. Components

| Component | Responsibility | Notes |
|-----------|----------------|-------|
| **API** | Validate, de-dupe by `Idempotency-Key`, persist, return `202` | Stateless. Never calls a provider. |
| **Postgres** | Source of truth: `notifications`, `outbox`, `delivery_attempts` | Flyway migrations only, no `ddl-auto`. |
| **Relay** | Move outbox rows into Redis Streams | `FOR UPDATE SKIP LOCKED`, batch, mark published. |
| **Redis** | Streams per priority, provider rate-limit bucket, pub/sub for status events | Queue, not source of truth. Losing Redis must be recoverable from Postgres. |
| **Worker** | Read stream, call provider, record attempt, update state, ack | Virtual threads, bounded by semaphores. |
| **Provider sim** | Fake `primary` and `secondary` providers | Tunable latency, error rate, rate limit, timeout. Keeps a **ledger** (see below). |
| **SSE hub** | Push status changes to the demo page | Fed by Redis pub/sub so any API instance can serve any client. |

Deployment units: one Spring Boot app, started in different **roles** via profile
(`api`, `relay`, `worker-otp`, `worker-shared`). Same jar, different config. This is what makes
"scale 1 → 4 workers" and "kill a worker" trivial to demonstrate.

## 3. Request flow

1. Client `POST /v1/notifications` with `Idempotency-Key`.
2. API, **one DB transaction**: insert `notifications` (status `QUEUED`) + insert `outbox` row.
   Unique `(client_id, idempotency_key)` makes duplicate submits return the original result.
3. Relay claims outbox rows, `XADD` to `notif:{priority}`, marks them published.
4. Worker `XREADGROUP`, takes a lease on the row (`QUEUED → SENDING`), calls the provider.
5. Worker writes a `delivery_attempts` row and the new state, then `XACK`.
6. State change published to Redis pub/sub, SSE hub forwards to browsers.

Why the outbox: writing to Postgres and Redis separately cannot be atomic. The outbox makes the DB
commit the single decision point; Redis publishing becomes a retryable side effect.

## 4. Data model (initial)

Convention: every table has a surrogate `bigint` identity `id` as primary key and all foreign keys
reference it. Anything exposed outside the service (API, SSE) uses a separate `public_id` (UUIDv7),
never the internal `id`.

```sql
notifications (
  id               bigint generated always as identity primary key,
  public_id        uuid        not null unique,  -- the only id clients ever see
  client_id        text        not null,
  idempotency_key  text        not null,
  request_hash     bytea       not null,      -- detect same key, different body
  channel          text        not null,      -- SMS | EMAIL | PUSH
  priority         text        not null,      -- OTP | TXN | MARKETING
  recipient        text        not null,
  payload          jsonb       not null,      -- {body, subject?}: channel content, never queried
  status           text        not null,      -- see state machine
  attempt_count    int         not null default 0,
  next_attempt_at  timestamptz,               -- for RETRY_WAIT
  lease_until      timestamptz,               -- for SENDING
  expires_at       timestamptz,               -- OTP is useless after ~2 min
  last_provider    text,
  created_at       timestamptz not null default now(),
  updated_at       timestamptz not null default now(),
  unique (client_id, idempotency_key)
);

outbox (
  id               bigint generated always as identity primary key,
  notification_id  bigint      not null references notifications(id),
  stream           text        not null,
  created_at       timestamptz not null default now(),
  published_at     timestamptz
);
-- partial index: unpublished rows only
create index outbox_unpublished on outbox (id) where published_at is null;

providers (                                  -- a vendor: 'primary' | 'secondary'
  id               bigint generated always as identity primary key,
  name             text        not null unique,
  created_at       timestamptz not null default now(),
  updated_at       timestamptz not null default now()
);

provider_channels (                          -- one integration = (provider, channel)
  id               bigint generated always as identity primary key,
  provider_id      bigint      not null references providers(id),
  channel          text        not null,      -- SMS | EMAIL | PUSH
  enabled          boolean     not null default true,
  latency_ms       int         not null default 50,       -- simulator knobs, per integration
  error_rate       double precision not null default 0,
  timeout_rate     double precision not null default 0,
  rate_limit_per_sec int       not null default 1000,
  dedupe           boolean     not null default false,
  created_at       timestamptz not null default now(),
  updated_at       timestamptz not null default now(),
  unique (provider_id, channel)
);

delivery_attempts (
  id               bigint generated always as identity primary key,
  notification_id  bigint      not null references notifications(id),
  attempt_no       int         not null,
  provider_channel_id bigint   not null references provider_channels(id),
  outcome          text        not null,      -- OK | REJECTED | RATE_LIMITED | TIMEOUT | ERROR
  latency_ms       int,
  error_code       text,
  started_at       timestamptz not null default now()
);
```

Index for the retry poller: `(next_attempt_at) where status = 'RETRY_WAIT'`.
Outbox rows are deleted or archived after publish; do not let that table grow forever.

## 5. State machine

```
QUEUED ──▶ SENDING ──▶ SENT
              │  └────▶ RETRY_WAIT ──▶ (re-enqueued) ──▶ SENDING
              │  └────▶ EXPIRED      (OTP past expires_at)
              └───────▶ DEAD         (max attempts or non-retryable error → DLQ)
```

Rules:
- Transitions are **conditional updates** (`... where id = ? and status in (...)`). Zero rows
  updated means someone else owns it: stop, do not send.
- `SENT` means *the provider accepted it*. Real delivery receipts are out of scope for v1; if you add
  them later it becomes `DELIVERED`.
- Terminal states: `SENT`, `EXPIRED`, `DEAD`.

## 6. API contract (v1)

| Method & path | Purpose |
|---------------|---------|
| `POST /v1/notifications` | Submit. Header `Idempotency-Key` required. → `202 {id, status}` (`id` = `public_id`) |
| `GET /v1/notifications/{id}` | Current state + attempts (`id` = `public_id`) |
| `GET /v1/stream` | SSE of status changes (demo page) |
| `PUT /sim/providers/{name}/channels/{channel}` | Tune simulator for one integration: `latencyMs`, `errorRate`, `rateLimitPerSec`, `timeoutRate`, `dedupe` |
| `GET /sim/ledger` | Ground truth: how many times each notification id actually reached the provider |
| `POST /v1/dlq/{id}/replay` | Re-queue a dead message (minimal ops surface, not an admin UI) |
| `/actuator/prometheus` | Metrics |

Submit body:

```json
{ "channel": "SMS", "priority": "OTP", "recipient": "+84901234567",
  "body": "Your code is 123456", "subject": null, "expiresInSeconds": 120 }
```

`subject` is optional (email only). `body` and `subject` are stored together as `notifications.payload`.
`X-Client-Id` header scopes the idempotency key (Phase 1: no auth, defaults to `default`).
`expiresInSeconds` defaults to 120 for `OTP` and to no deadline for other priorities.

Idempotency behaviour:
- Same key + same body → original `id`, no new row.
- Same key + different body → `409`/`422`. Never silently accept.
- Key scope is per client; keys are kept for at least 24h.

## 7. Redis layout

- Streams: `notif:otp`, `notif:txn`, `notif:marketing`, `notif:dlq`. One consumer group (`workers`).
- Stream entry carries only `notificationId` + `priority`. The payload lives in Postgres.
- Cap with `MAXLEN ~` so a backlog cannot eat all RAM; Postgres can always re-feed.
- Rate limit bucket: `ratelimit:provider:{name}` (see [02](02-reliability-and-priority.md)).

## 8. Simulator ledger

The simulator records every request it receives, keyed by Herald's notification id. This is the
ground truth for the "lost or duplicated" metric: **lost** = terminal `SENT` in DB with ledger count 0
(or accepted but never terminal); **duplicated** = ledger count > 1. Without it, the headline
reliability number is unverifiable. Build it in Phase 1, not at the end.

## 9. Package layout (suggested)

```
io.github.tqha1011.herald_backend
  api/            controllers, DTOs, exception handlers
  notification/   entity, repository, state transitions
  outbox/         relay
  queue/          stream names, producers, consumers
  worker/         dispatch loop, leases, semaphores
  provider/       ProviderClient interface, sim client, circuit breaker
  ratelimit/      Redis Lua token bucket
  realtime/       SSE hub
  config/
```

Keep `ProviderClient` as an interface from day one; the sim, the secondary provider and test fakes
are all implementations.
