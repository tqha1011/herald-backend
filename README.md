<p align="center">
  <img src="docs/assets/logo.svg" alt="Herald" width="96" height="96">
</p>

<h1 align="center">Herald</h1>

<p align="center"><b>A shared notification gateway that keeps OTPs fast while a promo blast is in flight.</b></p>

<p align="center"><i>Hệ thống gửi thông báo dùng chung: OTP vẫn tới nhanh kể cả khi đang gửi hàng loạt tin khuyến mãi.</i></p>

<p align="center">
  <a href="https://github.com/tqha1011/herald-backend/actions/workflows/ci.yml"><img src="https://github.com/tqha1011/herald-backend/actions/workflows/ci.yml/badge.svg" alt="CI"></a>
  <img src="https://img.shields.io/badge/Java-21-ED8B00?logo=openjdk&logoColor=white" alt="Java 21">
  <img src="https://img.shields.io/badge/Spring%20Boot-4-6DB33F?logo=springboot&logoColor=white" alt="Spring Boot 4">
  <img src="https://img.shields.io/badge/PostgreSQL-17-4169E1?logo=postgresql&logoColor=white" alt="PostgreSQL 17">
  <img src="https://img.shields.io/badge/Redis-Streams-DC382D?logo=redis&logoColor=white" alt="Redis Streams">
  <img src="https://img.shields.io/badge/License-MIT-blue" alt="MIT licence">
</p>

<p align="center">
  <img src="docs/assets/demo.png" alt="The Herald control room during a rush hour: three priority lanes feed the workers, which send to a primary provider with a secondary on standby" width="100%">
  <br>
  <sub>The control room during a rush hour, on a laptop: about 200 messages a second coming in.</sub>
</p>

<p align="center">
  <a href="#why">Why</a> ·
  <a href="#how-it-works">How it works</a> ·
  <a href="#numbers">Numbers</a> ·
  <a href="#quick-start">Quick start</a> ·
  <a href="#api">API</a> ·
  <a href="#observability">Observability</a> ·
  <a href="#design-docs">Design docs</a>
</p>

---

## Why

When every service calls its own SMS, email or push provider:

- a marketing blast and an OTP share one pipe, so the OTP waits behind it;
- a slow or dead provider means messages are lost or sent twice;
- nobody can say whether a message actually went out.

Herald is one gateway with one API call. It owns priority, retries, provider failover and delivery
tracking.

## What it does

| | |
|---|---|
| **Priority lanes** | OTP, transactional and marketing each have their own Redis stream, relay thread, worker thread and concurrency limit. |
| **OTP quota** | A Redis token bucket per provider channel keeps 20% of the rate limit for OTP. |
| **Idempotent API** | The same `Idempotency-Key` returns the same notification. A different body under that key gets `409`. |
| **Transactional outbox** | The notification and its queue entry are written in one Postgres transaction. |
| **Circuit breaker and failover** | One breaker per (provider, channel). Hand-written or Resilience4j, chosen by configuration. |
| **Retries and dead letters** | Full-jitter backoff with a budget per priority, then a DLQ that can be listed and replayed. |
| **Crash recovery** | Row leases, fencing by attempt number, reclaim of a dead consumer's entries, and a reconciler that can rebuild Redis from Postgres. |
| **Live view** | Status changes over Server-Sent Events, shown by a React control room. |

## How it works

```mermaid
flowchart LR
    client([Client]) -->|POST + Idempotency-Key| api[API]
    api -->|one transaction| pg[(Postgres<br/>notification + outbox)]
    pg --> relay[Relay<br/>one thread per lane]
    relay --> otp[[notif:otp]]
    relay --> txn[[notif:txn]]
    relay --> mkt[[notif:marketing]]
    otp --> workers[Workers<br/>virtual threads]
    txn --> workers
    mkt --> workers
    workers --> breaker{Circuit<br/>breaker}
    breaker -->|closed| primary[Primary provider]
    breaker -->|open| secondary[Secondary provider]
    workers -->|state + attempt| pg
    workers -.->|events| ui([Control room])
```

Postgres is the source of truth. Redis is a queue that can be rebuilt from it.

### Life of a notification

```mermaid
stateDiagram-v2
    [*] --> QUEUED
    QUEUED --> SENDING
    SENDING --> SENT: provider accepted
    SENDING --> RETRY_WAIT: error, timeout or held back
    RETRY_WAIT --> SENDING
    SENDING --> EXPIRED: deadline passed
    SENDING --> DEAD: refused, or out of retries
    DEAD --> QUEUED: replay
```

`SENT` means the provider accepted the message, not that it reached the recipient.

### Delivery guarantee

**At-least-once with de-duplication. Not exactly-once.**

When a provider call times out, nobody can know whether the message went out. Herald retries with a
stable idempotency token, which narrows the duplicate window and does not close it. Duplicates are
measured, never denied. See the [reliability spec](docs/specs/02-reliability-and-priority.md).

| Priority | Attempts | Backoff | Default expiry |
|---|---|---|---|
| OTP | 3 | up to 500 ms, flat | 120 s |
| TXN | 3 | from 2 s, doubling | none |
| MARKETING | 6 | from 10 s, doubling | none |

## Numbers

All from one laptop (i5-12450HX, 23 GB, JDK 21) with the load generator on the same machine and a
simulated provider that answers in 50 ms. Times are dispatch latency, `sent_at - created_at`. Each
table links to the runs behind it.

### OTP on top of 100,000 marketing messages

OTP at 20 req/s, relay polling every second. Median of 3 runs.
[Details](docs/results/2026-12-22-phase2.md)

| OTP latency (ms) | p50 | p95 | p99 |
|---|---|---|---|
| Idle system | 622 | 1,032 | 1,065 |
| Backlog waiting in Redis | 609 | 1,023 | 1,062 |
| Backlog just committed, still in the outbox | 598 | 1,017 | 1,057 |
| Same, with one relay loop for all lanes | 649 | 4,734 | 7,003 |

The OTP relay now polls every 100 ms. Idle p99 with it was 166 to 185 ms over 3 runs; the backlog cases
have not been run again since.

### `kill -9` on a worker in the middle of the load

40 messages a second for 60 s, the TXN worker killed at 20 s. Three runs each.
[Details](docs/results/2026-12-25-phase3.md)

| | Provider dedupe off | Provider dedupe on |
|---|---|---|
| Accepted | 2401, 2401, 2400 | 2400, 2401, 2401 |
| Not `SENT` | 0, 0, 0 | 0, 0, 0 |
| `SENT` but never delivered | 0, 0, 0 | 0, 0, 0 |
| Delivered twice | 22, 24, 21 | 0, 0, 0 |

### Database pool at 2,000 req/s

[Details](docs/results/2026-12-28-pool-and-otp-slots.md)

| Hikari pool | Accepted req/s | Accept p95 (ms) | OTP p99 (ms) | TXN p99 (ms) |
|---|---|---|---|---|
| 10 | 1,781 | 2,973 | 15,149 | 22,074 |
| 30 | 2,000 | 41 | 920 | 7,170 |

### One instance against three

Pool of 20 each, all on the same machine.
[Details](docs/results/2026-12-28-instances.md)

| Asked req/s | OTP p99 (ms), 1 instance | OTP p99 (ms), 3 instances |
|---|---|---|
| 200 | 191 | 179 |
| 1,000 | 1,114 | 319 |
| 2,000 | 3,774 | 5,231 |
| 3,000 | 13,502 | 8,480 |

## Quick start

You need JDK 21 and Docker, plus Node 22 or newer for the control room.

```bash
./mvnw spring-boot:run          # starts Postgres and Redis with Docker Compose, then the API on :8080
```

Send an OTP:

```bash
curl -i -X POST localhost:8080/v1/notifications \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: demo-1' \
  -d '{"channel":"SMS","priority":"OTP","recipient":"+84900000000","body":"Your code is 123456"}'
# 202 {"id":"01a2c03e-...","status":"QUEUED"}

curl localhost:8080/v1/notifications/<id>     # status and every attempt
```

Open the control room:

```bash
cd web && npm install && npm run dev
```

Press **Rush hour**, then break the primary provider and watch the traffic move to the secondary.

## API

| Method and path | What it does |
|---|---|
| `POST /v1/notifications` | Accept a notification. Needs `Idempotency-Key`; `X-Client-Id` is optional. |
| `GET /v1/notifications/{id}` | Status and attempts. |
| `GET /v1/dlq` | Dead notifications, newest first. |
| `POST /v1/dlq/{id}/replay` | Queue a dead one again with a fresh retry budget. |
| `GET /v1/stream` | Live events (SSE). |

`channel` is `SMS`, `EMAIL` or `PUSH`; `priority` is `OTP`, `TXN` or `MARKETING`. `subject` and
`expiresInSeconds` are optional.

The simulator can be broken while it runs:

```bash
curl -X PUT localhost:8080/sim/providers/primary/channels/SMS \
  -H 'Content-Type: application/json' \
  -d '{"latencyMs":50,"errorRate":1,"timeoutRate":0,"rateLimitPerSec":1000,"dedupe":true}'
```

## Observability

Metrics are on `/actuator/prometheus`.

| Area | Metrics |
|---|---|
| Traffic | `herald_notifications_accepted_total`, `herald_dispatch_latency_seconds` |
| Queues | `herald_outbox_lag_seconds`, `herald_queue_depth`, `herald_notifications_status`, `herald_worker_inflight` |
| Providers | `herald_provider_attempts_total`, `herald_provider_circuit_state`, `herald_ratelimit_denied_total` |
| Failures | `herald_retries_total`, `herald_dlq_total`, `herald_expired_total` |

```bash
docker compose -f ops/compose-observability.yml up -d     # Prometheus :9090, Grafana :3000
```

Grafana opens without a login and loads the **Herald** dashboard from `ops/grafana/dashboards/`: <http://localhost:3000/d/herald>. Alert rules are in `ops/grafana/provisioning/alerting/`, each with a runbook in [`docs/runbooks/`](docs/runbooks/). They show in Grafana only; no contact point sends them anywhere yet.

<p align="center">
  <img src="docs/assets/dashboard.png" alt="The Herald dashboard during a load test: service levels, where messages are waiting, traffic and latency per priority lane, provider outcomes and a circuit breaker opening and closing" width="100%">
</p>

## Configuration

| Property | Default | |
|---|---|---|
| `herald.worker.streams` | `OTP, TXN, MARKETING` | Which lanes this instance serves. |
| `herald.worker.consumer` | `w1` | Must differ between running instances. |
| `herald.worker.concurrency.*` | `10`, `24`, `6` | In-flight limit per lane. |
| `herald.circuit-breaker.type` | `hand` | `hand` or `resilience4j`. |
| `herald.ratelimit.otp-reserve` | `0.2` | Share of a provider's rate limit kept for OTP. |

## Development

```bash
./mvnw verify                   # backend tests, on Testcontainers (needs Docker)
cd web && npm test              # control room logic
```

```
src/main/java/.../herald_backend
  api/            REST and SSE endpoints
  notification/   entities, state changes, DLQ
  outbox/         relay, cleanup, reconciler
  queue/          stream names
  worker/         dispatch, retries, reclaim
  provider/       provider clients and the simulator
  circuitbreaker/ both breaker implementations
  ratelimit/      Redis token bucket
  realtime/       event fan-out
  metrics/        metric names and samplers
web/              control room (React, Vite)
ops/              Prometheus and Grafana
k6/               load and kill tests
docs/             specs, results, devlog
```

Stack: Java 21 with virtual threads, Spring Boot 4, PostgreSQL with Flyway, Redis Streams, Micrometer,
Testcontainers, k6, Docker, GitHub Actions.

## Status and limits

| | |
|---|---|
| Done | API and outbox, priority lanes, retry, DLQ and crash recovery, OTP quota, failover, control room, metrics, dashboard and alerts, a kill test run with one command |
| In progress | Performance work |
| Planned | CI/CD and deployment to a single server |

Herald is a study of the hard parts, not a product you can deploy as it stands. The providers are
simulated, the API has no authentication and `/sim` is open. Real SMS, templates, an admin UI, Kafka and
Kubernetes are out of scope.

## Design docs

| Doc | What it covers |
|---|---|
| [01 Architecture](docs/specs/01-architecture.md) | Components, data model, API contract, state machine |
| [02 Reliability and priority](docs/specs/02-reliability-and-priority.md) | Delivery semantics, retry, DLQ, failover, OTP quota |
| [03 Roadmap](docs/specs/03-roadmap.md) | Phases and their exit checks |
| [04 Benchmarks](docs/specs/04-benchmarks.md) | What is measured and how |
| [Devlog](docs/devlog.md) | What each phase delivered and what was surprising |

## License

[MIT](LICENSE)
