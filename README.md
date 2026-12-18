<p align="center">
  <img src="docs/assets/logo.svg" alt="Herald" width="96" height="96">
</p>

<h1 align="center">Herald</h1>

<p align="center"><b>A shared notification gateway that keeps OTPs fast even while a promo blast is in flight.</b></p>

<p align="center"><i>Hệ thống gửi thông báo dùng chung, đảm bảo OTP vẫn tới nhanh kể cả khi đang gửi hàng loạt tin khuyến mãi.</i></p>

---

> **Status:** Phase 0 (project skeleton). Nothing below is measured yet. Every number in
> [Results](#results) stays `TBD` until it comes out of a real run (see
> [benchmark plan](docs/specs/04-benchmarks.md)).

## Problem

Every service in the company calls its own SMS / email / push provider in its own way. The result:

- A marketing blast and an OTP share the same pipe, so the OTP waits behind it.
- A slow or dead provider means messages are lost or sent twice.
- Nobody can answer "did that message actually go out?".

## Solution

One gateway. Callers make one API call. Herald owns priority, retry, provider failover and delivery
tracking.

```
Client ─▶ API (Idempotency-Key)
        ─▶ Postgres (notification + outbox, one transaction)
        ─▶ relay ─▶ Redis Streams
                      notif:otp        dedicated workers
                      notif:txn        shared workers, read first
                      notif:marketing  shared workers, read when idle
        ─▶ workers (virtual threads, reserved provider quota for OTP)
        ─▶ simulated provider (tunable latency / error rate / rate limit)
        ─▶ status update ─▶ SSE ─▶ demo page
```

## Delivery guarantee

**At-least-once with de-duplication. Not exactly-once.**

If a provider call times out we cannot know whether the message went out. Herald retries and passes a
stable provider-side idempotency token to shrink the duplicate window, but it does not claim to close
it. See [reliability spec](docs/specs/02-reliability-and-priority.md).

## Stack

Java 21 · Spring Boot (virtual threads) · PostgreSQL + Flyway · Redis (Streams, consumer groups,
`XAUTOCLAIM`) · SSE · Actuator + Micrometer + Prometheus + Grafana · Testcontainers + k6 · Docker
Compose + GitHub Actions, deployed to a single VPS.

## Out of scope

Real SMS, template editor, admin UI, Kafka, Kubernetes.

## Docs

| Doc | What it covers |
|-----|----------------|
| [01 Architecture](docs/specs/01-architecture.md) | components, data model, API contract, state machine |
| [02 Reliability & priority](docs/specs/02-reliability-and-priority.md) | delivery semantics, retry, DLQ, failover, OTP quota |
| [03 Roadmap](docs/specs/03-roadmap.md) | 6 phases, deliverables, definition of done |
| [04 Benchmarks](docs/specs/04-benchmarks.md) | what we measure, how, and how not to lie with it |

## Results

Measured on: `TBD (hardware, JDK, commit)`.

| Metric | Value |
|--------|-------|
| Sustained throughput (msg/s) | TBD |
| OTP p99, idle | TBD |
| OTP p99, with 100k+ marketing backlog | TBD |
| Backlog drain time, 1 → 4 workers | TBD |
| Lost / duplicated after killing a worker mid-run | TBD |
| Virtual vs platform threads | TBD |
| Cache hit rate and p99 before/after (if a cache is added) | TBD |

## Run locally

```bash
./mvnw spring-boot:run     # Docker Compose brings up Postgres + Redis
```

## License

See [LICENSE](LICENSE).
