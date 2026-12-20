# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

Herald: a shared notification gateway (SMS / email / push) that keeps OTPs fast while marketing blasts drain. Java 21, Spring Boot 4, Postgres + Flyway, Redis Streams, Lombok. Delivery guarantee is **at-least-once with de-duplication, not exactly-once**; duplicates are minimised and *measured*, never denied.

The design lives in `docs/specs/` (01 architecture, 02 reliability and priority, 03 roadmap, 04 benchmarks). Read the relevant spec before building a feature: the roadmap is phased and each phase has an exit check. The project is in Phase 0/1 (walking skeleton), so most of the architecture below is specified but not yet implemented (no API, relay, workers or Redis code yet).

## Commands

```bash
./mvnw clean test                              # all tests (needs Docker: Testcontainers)
./mvnw -q test -Dtest=SchemaMigrationTest      # one test class
./mvnw -q test -Dtest=SchemaMigrationTest#providersAreSeededAndTunable   # one method
./mvnw verify                                  # what CI should run
./mvnw spring-boot:run                         # needs Docker; spring-boot-docker-compose starts compose.yaml (Postgres + Redis)
```

Use `clean` when migrations are added, renamed or deleted: stale files in `target/classes/db/migration` make Flyway run migrations that no longer exist in source. There is no lint/format plugin configured.

## Architecture

Request path (spec 01 §3): API writes `notifications` + `outbox` in **one transaction** → relay moves outbox rows into Redis Streams (`notif:otp|txn|marketing`, plus `notif:dlq`) → workers `XREADGROUP`, lease the row, call a `ProviderClient`, write a `delivery_attempts` row, update state, `XACK`. One jar, different **roles** via profile (`api`, `relay`, `worker-otp`, `worker-shared`). Postgres is the source of truth; Redis is a queue and must be rebuildable from Postgres.

Package layout under `io.github.tqha1011.herald_backend`: `api`, `notification` (entities, enums, repositories), `outbox`, `queue`, `worker`, `provider` (`ProviderClient`, simulator under `provider/sim`), `ratelimit`, `realtime`, `config`. Many are still empty `.gitkeep` placeholders.

Key rules from the specs that span multiple files:
- Notification state changes (`QUEUED → SENDING → SENT | RETRY_WAIT | EXPIRED | DEAD`) are **conditional UPDATEs** (`... where id = ? and status in (...)`); zero rows updated means another worker owns it, so stop. This is why `Notification` has no setters.
- Bulk/native UPDATEs bypass `@UpdateTimestamp`: they must set `updated_at = now()` themselves.
- `SENT` means the provider accepted it, not delivered. A provider timeout is "unknown", so retries carry a stable provider-side idempotency token.
- The provider simulator keeps a **ledger** (every request by notification id). It is the ground truth for the lost/duplicated metric; `PUT /sim/providers/{name}/channels/{channel}` tunes it at runtime.
- Config, rate limit and (later) circuit breaker are per **(provider, channel)** integration (`provider_channels`), not per provider: a vendor's SMS can be down while its email works. `delivery_attempts` points at `provider_channel_id`.
- `ProviderClient` must stay an interface (sim, secondary provider and test fakes all implement it).

## Database conventions

- Schema changes are **Flyway only** (`src/main/resources/db/migration`); Hibernate must only validate (`spring.jpa.hibernate.ddl-auto=validate`).
- Every table has `id bigint generated always as identity` as primary key, and all foreign keys reference it. Anything exposed outside the service (API, SSE) uses a separate `public_id` (UUIDv7, currently only on `notifications`), never the internal `id`. In the API, `{id}` means `public_id`.
- `notifications.payload` is jsonb mapped to the `NotificationPayload(body, subject)` record (subject is email-only and nullable). Put channel-specific content there, not in new columns.
- Enum-like columns are `text` + `CHECK`, not PG enum types, and mapped with `@Enumerated(EnumType.STRING)`.
- Entities reference other entities by plain id (e.g. `DeliveryAttempt.notificationId`, `providerId`), not `@ManyToOne`. They use Lombok `@Getter` + `@Builder` with a protected no-args constructor.
- `V1__init.sql` is still being edited in place (pre-release, no deployed DB). After changing it, drop the local compose Postgres volume or Flyway reports a checksum mismatch.
- `SchemaMigrationTest` boots the real context on Testcontainers Postgres with `ddl-auto=validate`; if an entity and the migration disagree, the context fails to start. Add new entities to it.

## Configuration

`herald.provider.*` binds to the `ProviderProperties` record (`@ConfigurationPropertiesScan` on the application class). Every field is a primitive or non-null type, so each key must have a value in `application.yaml`; a blank key fails context startup for the app and for every `@SpringBootTest`.

`herald.worker.enabled` turns the `@Scheduled` worker on (`SchedulingConfig`); tests set it to `false` in `src/test/resources/application.properties` and call `NotificationWorker.processBatch()` directly.

## Style

Tabs for indentation in Java. Dependency injection is **constructor injection via Lombok `@RequiredArgsConstructor`** on a class with `final` fields; no `@Autowired`, no field or setter injection (test classes may use `@Autowired` fields). Commit messages use conventional prefixes (`feat:`, `refactor:`, `chore:`).
