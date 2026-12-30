# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

Herald: a shared notification gateway (SMS / email / push) that keeps OTPs fast while marketing blasts drain. Java 21, Spring Boot 4, Postgres + Flyway, Redis Streams, Lombok. Delivery guarantee is **at-least-once with de-duplication, not exactly-once**; duplicates are minimised and *measured*, never denied.

The design lives in `docs/specs/` (01 architecture, 02 reliability and priority, 03 roadmap, 04 benchmarks). Read the relevant spec before building a feature: the roadmap is phased and each phase has an exit check. Phases 1 to 4 are done: API, outbox relay, priority streams, workers, retry, DLQ, crash recovery, OTP quota, circuit breaker with a secondary provider, SSE and the demo page (`web/`). Phase 5 is in progress: metrics, dashboard, alerts and the pool tuning are done; virtual threads are on but not yet compared with platform threads (B6), and no cache has been evaluated. Phase 6 (CI/CD, deploy) is next. `docs/devlog.md` records what each phase delivered and the known gaps.

## Commands

```bash
./mvnw clean test                              # all tests (needs Docker: Testcontainers)
./mvnw -q test -Dtest=SchemaMigrationTest      # one test class
./mvnw -q test -Dtest=SchemaMigrationTest#everyProviderIsSeededForEveryChannel   # one method
./mvnw verify                                  # what CI should run
./mvnw spring-boot:run                         # needs Docker; spring-boot-docker-compose starts compose.yaml (Postgres + Redis)
docker compose -f ops/compose-observability.yml up -d   # Prometheus :9090, Grafana :3000
python3 k6/killtest.py --quick                 # kill -9 a worker under load; PASS or FAIL (frees ports 8080/8081 first)
cd web && npm test                             # demo page tests; npm run dev to serve it
```

Use `clean` when migrations are added, renamed or deleted: stale files in `target/classes/db/migration` make Flyway run migrations that no longer exist in source. There is no lint/format plugin configured.

## Architecture

Request path (spec 01 §3): API writes `notifications` + `outbox` in **one transaction** → relay moves outbox rows into Redis Streams (`notif:otp|txn|marketing`, plus `notif:dlq`) → workers `XREADGROUP`, lease the row, pick a provider (breaker, then rate limit), call a `ProviderClient`, write a `delivery_attempts` row, update state, `XACK`. Postgres is the source of truth; Redis is a queue and must be rebuildable from Postgres.

One jar, and the role is chosen by **configuration**, not by Spring profiles as spec 01 describes: `herald.worker.streams` picks the lanes a worker instance serves, `herald.worker.consumer` must differ between running instances, and `herald.worker.concurrency` bounds each lane. `herald.worker.enabled=true` also starts the relay threads and scheduled jobs; there is no separate relay role.

Threads and recovery:
- `RelayLoop` runs one thread per stream (OTP polls every 100 ms, the others every 1 s), so a marketing backlog in the outbox cannot delay an OTP. `WorkerLoop` likewise runs one thread per lane, each with its own permits; a shared worker does not read `txn` before `marketing` as spec 02 says.
- Due retries (`RelayPool`) and notifications left unfinished for `herald.reconciler.stale-after` (`Reconciler`) go back through the **outbox**, never straight to Redis.
- `OutboxCleanup` deletes outbox rows published longer ago than `herald.outbox.retention`, a bounded number per run.
- Virtual threads: `spring.threads.virtual.enabled=true` covers Spring's own threads only. The relay, worker loops and per-entry executor create virtual threads in code, so that flag does not switch them. SSE dispatch is a platform thread on purpose.
- `NotificationWorker` reclaims stream entries of a dead consumer (`XPENDING` + `XCLAIM`); the row lease and the attempt number fence the old owner. After a failed round the consumer groups are created again, since losing Redis data loses them too.
- Retry attempts, delay and backoff are per priority (`herald.retry.policies`, full jitter). A dead notification goes to `notif:dlq`; `GET /v1/dlq` lists them and `POST /v1/dlq/{id}/replay` gives a fresh retry budget.

Package layout under `io.github.tqha1011.herald_backend`: `api`, `notification` (entities, enums, repositories), `outbox`, `queue`, `worker`, `provider` (`ProviderClient`, HTTP client under `provider/http`, simulator under `provider/sim`), `circuitbreaker`, `ratelimit` (Redis Lua token bucket, `scripts/token_bucket.lua`), `realtime` (Redis pub/sub to SSE, `GET /v1/stream`), `metrics`, `config`.

Failover and quota:
- Each (provider, channel) has its own breaker, in memory, per instance. When the primary's refuses, the worker asks the secondary's; when both refuse, or the rate limit is used up, the notification is blocked: no attempt row, no retry budget spent.
- `ProviderCircuitBreaker` has a hand-written and a Resilience4j implementation (`herald.circuit-breaker.type`), both held to `ProviderCircuitBreakerContractTest`. `state()` reports `HALF_OPEN` once the wait is over even if nothing asked, because the secondary is only asked while the primary refuses.
- `herald.ratelimit.otp-reserve` keeps a share of each integration's rate limit for OTP.

Observability:
- All meters are registered through `HeraldMetrics`. Gauges that need a query (outbox lag, queue depth, notification states) are sampled by `MetricSampler`, which runs only where `herald.worker.enabled=true`. A failed sample reads `NaN`, not 0.
- Count states with one literal `status = '...'` subquery each: the partial indexes do not serve `status in (...)`.
- The dashboard is `ops/grafana/dashboards/herald.json` (the file is the source; the UI cannot save over it). Alert rules are in `ops/grafana/provisioning/alerting/rules.yml`, each with a runbook in `docs/runbooks/`. In that file a template variable is written `$labels`, not `$$labels`.

Key rules from the specs that span multiple files:
- Notification state changes (`QUEUED → SENDING → SENT | RETRY_WAIT | EXPIRED | DEAD`) are **conditional UPDATEs** (`... where id = ? and status in (...)`); zero rows updated means another worker owns it, so stop. This is why `Notification` has no setters.
- Bulk/native UPDATEs bypass `@UpdateTimestamp`: they must set `updated_at = now()` themselves.
- `SENT` means the provider accepted it, not delivered. A provider timeout is "unknown", so retries carry a stable provider-side idempotency token.
- The provider simulator keeps a **ledger** (every request by notification id). It is the ground truth for the lost/duplicated metric; `PUT /sim/providers/{name}/channels/{channel}` tunes it at runtime. One simulator plays both `primary` and `secondary`: it is tuned and rate limited per (provider, channel) and dedupes per provider, so a failover duplicate stays visible in `delivered`. It does not read the knobs on `provider_channels` (including `dedupe`): it uses `herald.provider.*` until tuned.
- Config, rate limit and circuit breaker are per **(provider, channel)** integration (`provider_channels`), not per provider: a vendor's SMS can be down while its email works. `delivery_attempts` points at `provider_channel_id`.
- `ProviderClient` must stay an interface (sim, secondary provider and test fakes all implement it).

## Database conventions

- Schema changes are **Flyway only** (`src/main/resources/db/migration`); Hibernate must only validate (`spring.jpa.hibernate.ddl-auto=validate`).
- Every table has `id bigint generated always as identity` as primary key, and all foreign keys reference it. Anything exposed outside the service (API, SSE) uses a separate `public_id` (UUIDv7, currently only on `notifications`), never the internal `id`. In the API, `{id}` means `public_id`.
- `notifications.payload` is jsonb mapped to the `NotificationPayload(body, subject)` record (subject is email-only and nullable). Put channel-specific content there, not in new columns.
- Enum-like columns are `text` + `CHECK`, not PG enum types, and mapped with `@Enumerated(EnumType.STRING)`.
- Entities reference other entities by plain id (e.g. `DeliveryAttempt.notificationId`, `providerId`), not `@ManyToOne`. They use Lombok `@Getter` + `@Builder` with a protected no-args constructor.
- Every DB change gets a new migration (`V<n>__description.sql`). Never edit an existing one.
- `SchemaMigrationTest` boots the real context on Testcontainers Postgres with `ddl-auto=validate`; if an entity and the migration disagree, the context fails to start. Add new entities to it.

## Configuration

`herald.provider.*` binds to the `ProviderProperties` record (`@ConfigurationPropertiesScan` on the application class). Every field is a primitive or non-null type, so each key must have a value in `application.yaml`; a blank key fails context startup for the app and for every `@SpringBootTest`.

`herald.worker.enabled` turns on `WorkerLoop`, `RelayLoop` and the `@Scheduled` jobs (`SchedulingConfig`); tests set it to `false` in `src/test/resources/application.properties` and call `NotificationWorker.processBatch(stream)` and `OutboxRelay.publishBatch(stream)` directly.

`herald.provider.mode` selects the provider clients: `http` (default, calls `herald.provider.base-url`) or `in-memory` (tests). Both have a `primary` (the default `ProviderClient` injection) and a `secondaryProvider` bean, which failover uses.

`herald.retry.policies` must have an entry for OTP, TXN and MARKETING, or startup fails.

## Style

Tabs for indentation in Java. Dependency injection is **constructor injection via Lombok `@RequiredArgsConstructor`** on a class with `final` fields; no `@Autowired`, no field or setter injection (test classes may use `@Autowired` fields). Commit messages use conventional prefixes (`feat:`, `refactor:`, `chore:`).
