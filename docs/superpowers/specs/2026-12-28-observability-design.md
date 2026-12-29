# Observability (Phase 5, part 1): design

Date: 2026-12-28. Status: approved.

## Intent

Make Herald tell its operator when users are affected, and show where messages are stuck. It also gives
later performance work (the rest of Phase 5) something to measure with.

## Goals

- Metrics for notification states, queues and providers, on `/actuator/prometheus`.
- Prometheus and Grafana from files in the repo, with no clicking in the UI.
- Two service level objectives (SLOs), alerts on them, and a short runbook per alert.
- A recorded drill: break things on purpose and show that the alerts fire.

## Not in this round

- Bottleneck hunting, virtual vs platform threads, cache, the Resilience4j comparison.
- Tracing and log collection. `delivery_attempts` already holds the history of one notification.
- Sending alerts anywhere (mail, chat). They show in Grafana only.
- Trimming the Redis streams. They grow without limit today (spec 01 asks for `MAXLEN ~`); separate work.

## Constraints

- A metric must never change what happens to a notification. Recording cannot throw into the caller.
- Count only after the state change committed.
- No Flyway migration.
- Label values come from small fixed sets. Never an id, recipient or error text.

## Approaches

| Where the metric code lives | Trade-off |
|---|---|
| A. `MeterRegistry` calls in each class | Least code, names and labels spread over many classes |
| **B. One `HeraldMetrics` class (chosen)** | One place for names and labels, testable alone; one more class to call |
| C. Count from `NotificationEvent` | Reuses the SSE events, but they carry no channel or latency |

B was chosen by the project owner.

For the number of waiting notifications: **queue depth and outbox lag (chosen)**, not a count of `QUEUED`
rows, which would need a new index and slow down writes.

## Design

### Metrics

A new `metrics` package holds `HeraldMetrics` (counters, timers) and a sampler (gauges).

| Metric | Type | Labels |
|---|---|---|
| `herald_notifications_accepted_total` | counter | priority, channel |
| `herald_dispatch_latency_seconds` | histogram | priority |
| `herald_provider_attempts_total` | counter | provider, channel, outcome |
| `herald_provider_circuit_state` | gauge: 0 closed, 1 half-open, 2 open | provider, channel |
| `herald_ratelimit_denied_total` | counter | provider, priority |
| `herald_retries_total` | counter | priority |
| `herald_dlq_total` | counter | reason (`rejected`, `retries_exhausted`), priority |
| `herald_expired_total` | counter | priority |
| `herald_notifications_current` | gauge | status (`SENDING`, `RETRY_WAIT`, `DEAD`) |
| `herald_outbox_lag_seconds` | gauge: age of the oldest unpublished row | stream |
| `herald_queue_depth` | gauge: consumer group `lag` + `pending` | stream |
| `herald_worker_inflight` | gauge | priority |

Differences from spec 04 §4: `channel` is added to the provider metrics (the breaker is per provider and
channel), `priority` to `herald_dlq_total`, `stream` to the outbox lag, and `herald_expired_total` and
`herald_notifications_current` are new. Update the spec table with the code.

- Dispatch latency is `created_at` to `SENT`, with fixed buckets that include 1 s
  (0.1, 0.25, 0.5, 1, 2.5, 5, 10, 30, 60, 300). Replayed notifications are left out: their age is mostly
  time spent dead. `DispatchItem` needs `createdAt`.
- `herald_retries_total` counts a provider call that led to `RETRY_WAIT`. A round that called no provider
  (rate limit, both breakers open) does not count.
- Counters are registered with 0 at startup, so the first increment is visible to `increase()`.
- `ProviderCircuitBreaker` gets a `state()` method, implemented by both breakers.
- Gauges are sampled every 5 s by a scheduled job, so only instances with `herald.worker.enabled` report
  them. A failed sample shows no value instead of the old one. The `DLQ` stream has no consumer and is
  left out of queue depth.
- JVM, Hikari and Lettuce metrics are the built-in ones.

With several instances, counters and histograms are summed. Sampled gauges are the same everywhere, so
panels take `max`. Circuit state and in-flight are per instance.

### Prometheus and Grafana

- `prometheus` and `grafana` live in `ops/compose-observability.yml`, apart from `compose.yaml`, so
  `spring-boot:run` does not start them: `docker compose -f ops/compose-observability.yml up -d`.
- Ports bound to 127.0.0.1. Grafana allows anonymous viewing.
- Prometheus scrapes the app on the host (`host.docker.internal:8080`) every 5 s. More instances are added
  to the target list by hand.
- Files: `ops/prometheus/prometheus.yml`, `ops/grafana/` (data source, dashboard JSON, alert rules).

Dashboard rows, read from the top:

```
1 Is it OK?        OTP SLO | not-dead SLO | firing alerts | instances up
2 Where is it stuck?   outbox lag | queue depth | current states | in flight
3 Traffic          accepted per second | dispatch p50 / p95 / p99
4 Providers        outcomes | circuit state | rate limited | retries, DLQ, expired
5 Resources        Hikari pending | JVM | Redis command latency
```

### SLOs

| SLO | Good | Out of |
|---|---|---|
| 99% of OTPs are sent within 1 s | OTP `SENT` in 1 s or less | OTP `SENT`, `DEAD` or `EXPIRED` |
| 99.9% of notifications do not die | `SENT` | `SENT` or `DEAD` |

The thresholds are starting values, to revisit after the drill.

### Alerts and runbooks

| Alert | Fires when |
|---|---|
| OTP slow or stuck | more than 1% of OTPs bad over 5 min, or OTP outbox lag over 5 s for 1 min |
| Circuit open | a breaker was open at any time in the last minute |
| DLQ growing | more than 10 notifications died in 5 min |
| Instance down | Prometheus cannot scrape the app for 1 min |

Each has a runbook in `docs/runbooks/`: what it means, what to look at, what to do. The alert links to it.

A hand-written breaker leaves `OPEN` only when a new notification arrives, so without traffic the circuit
alert keeps firing after the wait is over. The runbook says so.

### Drill

With load running, using `PUT /sim/providers/{name}/channels/{channel}`:

| Do | Expect |
|---|---|
| `primary` errors 100% | circuit open; secondary takes the traffic |
| both providers errors 40% (below the breaker threshold) | DLQ growing |
| both providers latency 1.5 s | OTP slow |
| stop the app | instance down |

Record when each alert fired and cleared in `docs/results/<date>-alert-drill.md`.

## Tests

- `HeraldMetrics` against a `SimpleMeterRegistry`.
- Integration: send through the worker, then check `/actuator/prometheus`.
- Sampler: outbox lag, queue depth and current states on Testcontainers Postgres and Redis.
- `state()` for both breakers, with the test clock.
- Alert rules are checked by the drill, not by unit tests.

## Done when

The tests pass, the dashboard shows live data after `docker compose -f ops/compose-observability.yml up -d`
and a k6 run, and the drill is recorded. The `phase-5` tag waits for the rest of Phase 5.

## Left to the builder

Class and method names inside `metrics`, how the sampler reads the consumer group `lag`, panel layout
within the rows, and how Prometheus reaches the host if a firewall blocks `host.docker.internal`.
