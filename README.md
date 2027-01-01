<p align="center">
  <img src="docs/assets/logo.svg" alt="Herald" width="96" height="96">
</p>

<h1 align="center">Herald</h1>

<p align="center"><b>A shared notification gateway that keeps OTPs fast while a promo blast is in flight.</b></p>

<p align="center"><i>Hệ thống gửi thông báo dùng chung: OTP vẫn tới nhanh kể cả khi đang gửi hàng loạt tin khuyến mãi.</i></p>

<p align="center">
  <a href="https://github.com/tqha1011/herald-backend/actions/workflows/ci.yml"><img src="https://github.com/tqha1011/herald-backend/actions/workflows/ci.yml/badge.svg" alt="CI"></a>
  <img src="https://img.shields.io/badge/License-MIT-blue" alt="MIT licence">
</p>

<p align="center">
  <img src="docs/assets/demo.png" alt="The Herald control room during a rush hour: three priority lanes feed the workers, which send to a primary provider with a secondary on standby" width="100%">
  <br>
  <sub>The control room during a rush hour, on a laptop: about 200 messages a second coming in.</sub>
</p>

<p align="center">
  <a href="#tech-stack">Tech stack</a> ·
  <a href="#how-it-works">How it works</a> ·
  <a href="#numbers">Numbers</a> ·
  <a href="#quick-start">Quick start</a> ·
  <a href="#api">API</a> ·
  <a href="#observability">Observability</a> ·
  <a href="#deploy-to-aws-ec2">Deploy</a> ·
  <a href="#design-docs">Design docs</a>
</p>

---

## Tech stack

<div align="center">

| Backend | Data | Frontend |
|:---:|:---:|:---:|
| <img src="https://skillicons.dev/icons?i=java,spring,maven" alt="Java, Spring Boot, Maven"> | <img src="https://skillicons.dev/icons?i=postgres,redis" alt="PostgreSQL, Redis"> | <img src="https://skillicons.dev/icons?i=react,ts,vite" alt="React, TypeScript, Vite"> |
| Java 21 · Spring Boot 4 | PostgreSQL 17 · Redis Streams | React · TypeScript · Vite |

| Observability | Delivery |
|:---:|:---:|
| <img src="https://skillicons.dev/icons?i=prometheus,grafana" alt="Prometheus, Grafana"> | <img src="https://skillicons.dev/icons?i=docker,githubactions,aws" alt="Docker, GitHub Actions, AWS"> |
| Micrometer · Prometheus · Grafana | Docker · GitHub Actions · AWS EC2 |

<img src="https://img.shields.io/badge/Flyway-CC0200?style=for-the-badge&logo=flyway&logoColor=white" alt="Flyway">
<img src="https://img.shields.io/badge/Resilience4j-1F6FEB?style=for-the-badge" alt="Resilience4j">
<img src="https://img.shields.io/badge/Testcontainers-291A3F?style=for-the-badge" alt="Testcontainers">
<img src="https://img.shields.io/badge/k6-7D64FF?style=for-the-badge&logo=k6&logoColor=white" alt="k6">
<img src="https://img.shields.io/badge/Caddy-1F88C0?style=for-the-badge&logo=caddy&logoColor=white" alt="Caddy">

</div>

## Why

One shared pipe for every message means an OTP waits behind a marketing blast, a dead provider loses or
duplicates messages, and nobody knows what was sent. Herald is one API call that owns all of that.

| | |
|---|---|
| 🚦 **Priority lanes** | Separate stream, threads and limit for OTP, transactional and marketing |
| 🎟️ **OTP quota** | 20% of each provider channel's rate limit is kept for OTP |
| 🔁 **Idempotent API** | Same `Idempotency-Key`, same notification |
| 📦 **Transactional outbox** | Notification and queue entry in one transaction |
| 🔌 **Failover** | Circuit breaker per (provider, channel), then a secondary provider |
| 💀 **Retries and DLQ** | Full-jitter backoff per priority, replayable dead letters |
| 🩹 **Crash recovery** | Leases, fencing, reclaim, and Redis rebuilt from Postgres |
| 📡 **Live view** | Server-Sent Events into a React control room |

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

**At-least-once with de-duplication, not exactly-once.** A timed-out provider call may or may not have
gone out; a stable idempotency token narrows the duplicate window without closing it.
[Reliability spec](docs/specs/02-reliability-and-priority.md)

<details>
<summary>Notification states and retry policy</summary>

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

| Priority | Attempts | Backoff | Default expiry |
|---|---|---|---|
| OTP | 3 | up to 500 ms, flat | 120 s |
| TXN | 3 | from 2 s, doubling | none |
| MARKETING | 6 | from 10 s, doubling | none |

</details>

## Numbers

One laptop (i5-12450HX, 23 GB, JDK 21), load generator on the same machine, simulated provider at 50 ms.
Latency is `sent_at - created_at`.

### OTP on top of 100,000 marketing messages

20 req/s, median of 3 runs, relay polling every second. [Details](docs/results/2026-12-22-phase2.md)

| OTP latency (ms) | p50 | p95 | p99 |
|---|---|---|---|
| Idle system | 622 | 1,032 | 1,065 |
| Backlog waiting in Redis | 609 | 1,023 | 1,062 |
| Backlog just committed, still in the outbox | 598 | 1,017 | 1,057 |
| Same, with one relay loop for all lanes | 649 | 4,734 | 7,003 |

<sub>The OTP relay now polls every 100 ms: idle p99 166 to 185 ms over 3 runs. Backlog cases not re-run.</sub>

### `kill -9` on a worker under load

40 messages/s for 60 s, TXN worker killed at 20 s, three runs. [Details](docs/results/2026-12-25-phase3.md)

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

Pool of 20 each, same machine. [Details](docs/results/2026-12-28-instances.md)

| Asked req/s | OTP p99 (ms), 1 instance | OTP p99 (ms), 3 instances |
|---|---|---|
| 200 | 191 | 179 |
| 1,000 | 1,114 | 319 |
| 2,000 | 3,774 | 5,231 |
| 3,000 | 13,502 | 8,480 |

## Quick start

Needs JDK 21 and Docker, plus Node 22+ for the control room.

```bash
./mvnw spring-boot:run                      # Postgres, Redis and the API on :8080
cd web && npm install && npm run dev        # control room
```

Press **Rush hour**, then break the primary provider and watch the traffic move to the secondary.

## API

| Method and path | What it does |
|---|---|
| `POST /v1/notifications` | Accept a notification (`Idempotency-Key` required, `X-Client-Id` optional) |
| `GET /v1/notifications/{id}` | Status and attempts |
| `GET /v1/dlq` | Dead notifications, newest first |
| `POST /v1/dlq/{id}/replay` | Queue a dead one again |
| `GET /v1/stream` | Live events (SSE) |

```bash
curl -i -X POST localhost:8080/v1/notifications \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: demo-1' \
  -d '{"channel":"SMS","priority":"OTP","recipient":"+84900000000","body":"Your code is 123456"}'
# 202 {"id":"01a2c03e-...","status":"QUEUED"}
```

<details>
<summary>Fields, and breaking the simulator</summary>

`channel` is `SMS`, `EMAIL` or `PUSH`; `priority` is `OTP`, `TXN` or `MARKETING`. `subject` and
`expiresInSeconds` are optional.

```bash
curl -X PUT localhost:8080/sim/providers/primary/channels/SMS \
  -H 'Content-Type: application/json' \
  -d '{"latencyMs":50,"errorRate":1,"timeoutRate":0,"rateLimitPerSec":1000,"dedupe":true}'
```

</details>

## Observability

```bash
docker compose -f ops/compose-observability.yml up -d     # Prometheus :9090, Grafana :3000
```

The [Herald dashboard](http://localhost:3000/d/herald) opens without a login.

<p align="center">
  <img src="docs/assets/dashboard.png" alt="The Herald dashboard during a load test: service levels, where messages are waiting, traffic and latency per priority lane, provider outcomes and a circuit breaker opening and closing" width="100%">
</p>

<details>
<summary>Metrics and alerts</summary>

Metrics are on `/actuator/prometheus`.

| Area | Metrics |
|---|---|
| Traffic | `herald_notifications_accepted_total`, `herald_dispatch_latency_seconds` |
| Queues | `herald_outbox_lag_seconds`, `herald_queue_depth`, `herald_notifications_status`, `herald_worker_inflight` |
| Providers | `herald_provider_attempts_total`, `herald_provider_circuit_state`, `herald_ratelimit_denied_total` |
| Failures | `herald_retries_total`, `herald_dlq_total`, `herald_expired_total` |

Alert rules are in `ops/grafana/provisioning/alerting/`, each with a [runbook](docs/runbooks/). They show
in Grafana only; nothing sends them anywhere yet.

</details>

## Deploy to AWS EC2

Caddy, the app, Postgres and Redis on one server, from [`deploy/compose-prod.yaml`](deploy/compose-prod.yaml).
Only Caddy publishes ports. CI builds and pushes `hatranquang2006/herald` from `main`, then deploys it, so
the server never builds. The control room is not deployed.

<details>
<summary><b>Step-by-step guide</b></summary>

### 1. Prepare the instance

| | |
|---|---|
| AMI | Ubuntu 24.04 LTS |
| Type | x86_64 with 2 GB of memory, such as `t3.small`. The image is not built for ARM (`t4g`). |
| Address | An Elastic IP, associated with the instance |
| Security group, inbound | `80` and `443` from anywhere, `22` from your own IP, only until Session Manager works (step 5) |
| DNS | An A record for your domain pointing at the Elastic IP |

Install Docker, then add 2 GB of swap:

```bash
curl -fsSL https://get.docker.com | sudo sh
sudo usermod -aG docker $USER      # log out and back in afterwards

sudo fallocate -l 2G /swapfile
sudo chmod 600 /swapfile
sudo mkswap /swapfile
sudo swapon /swapfile
echo '/swapfile none swap sw 0 0' | sudo tee -a /etc/fstab
```

### 2. Copy the deploy files

From a clone of this repository on your machine:

```bash
ssh ubuntu@<elastic-ip> mkdir -p herald
scp deploy/{compose-prod.yaml,Caddyfile,deploy.sh,.env.example} ubuntu@<elastic-ip>:herald/
```

### 3. Set the secrets

On the server:

```bash
cd ~/herald
cp .env.example .env
chmod 600 .env
docker run --rm -it caddy:2-alpine caddy hash-password    # for ADMIN_PASSWORD_HASH
openssl rand -hex 24                                      # for each database password
```

| Variable in `.env` | Value |
|---|---|
| `POSTGRES_PASSWORD`, `REDIS_PASSWORD` | Required. Postgres reads its password only when the volume is first created. |
| `ADMIN_PASSWORD_HASH` | Required. The hash, in single quotes because it contains `$`. |
| `SITE_ADDRESS` | Your domain, with no `http://`. Caddy then gets a certificate by itself. Left empty, the site is plain HTTP and the admin password travels in the clear. |
| `POSTGRES_DB`, `POSTGRES_USER` | Optional. |

### 4. Start it

```bash
./deploy.sh                 # pulls `latest`, starts everything and waits until it is healthy
./deploy.sh <commit-sha>    # a given build, to roll back (the full 40 characters)
```

Check it from your machine:

```bash
curl https://<your-domain>/actuator/health                                  # {"status":"UP",...}
curl -o /dev/null -s -w '%{http_code}\n' https://<your-domain>/v1/dlq       # 401
curl -u admin https://<your-domain>/v1/dlq                                  # asks for the password
```

`/sim`, `/v1/dlq` and `/actuator` (except health) need the admin password. The rest of the API, including
`POST /v1/notifications`, is open to anyone who can reach the server.

### 5. Deploy automatically from CI

On a push to `main` that changes the backend or `deploy/`, [`cd.yml`](.github/workflows/cd.yml) sends the
deploy files to the server through AWS Systems Manager and runs `deploy.sh <commit-sha>`. GitHub signs in to
AWS with OIDC, so it holds no AWS key or SSH key. `.env` stays on the server. Steps 1 to 4 come first.

Set up once in AWS:

1. An IAM role for EC2 with the `AmazonSSMManagedInstanceCore` policy, attached to the instance.
2. An IAM OIDC provider for `https://token.actions.githubusercontent.com`, audience `sts.amazonaws.com`.
3. An IAM role for GitHub that trusts this provider, only for `main` of this repository:

   ```json
   "Action": "sts:AssumeRoleWithWebIdentity",
   "Condition": {"StringEquals": {
     "token.actions.githubusercontent.com:aud": "sts.amazonaws.com",
     "token.actions.githubusercontent.com:sub": "repo:<owner>@<owner-id>/<repo>@<repo-id>:ref:refs/heads/main"
   }}
   ```

   It needs `ssm:SendCommand` on the instance and on the `AWS-RunShellScript` document, and
   `ssm:GetCommandInvocation`.

Then add the repository secrets `AWS_ROLE_ARN`, `AWS_REGION` and `EC2_INSTANCE_ID`.

Anyone who can push to `main` can run commands as root on the server, so protect the branch.

### Open a shell on the server

In the EC2 console: select the instance, **Connect**, **Session Manager**, **Connect**. No SSH key or open
port 22 is needed.

```bash
sudo su - ubuntu                                            # the session starts as ssm-user
cd herald
docker compose -f compose-prod.yaml ps
docker compose -f compose-prod.yaml logs -f --tail 100 app  # Ctrl+C to stop following
./deploy.sh <commit-sha>                                    # roll back to an older build
```

</details>

## Configuration and development

```bash
./mvnw verify                   # backend tests, on Testcontainers (needs Docker)
cd web && npm test              # control room logic
```

<details>
<summary>Properties and project layout</summary>

| Property | Default | |
|---|---|---|
| `herald.worker.streams` | `OTP, TXN, MARKETING` | Which lanes this instance serves. |
| `herald.worker.consumer` | `w1` | Must differ between running instances. |
| `herald.worker.concurrency.*` | `10`, `24`, `6` | In-flight limit per lane. |
| `herald.circuit-breaker.type` | `hand` | `hand` or `resilience4j`. |
| `herald.ratelimit.otp-reserve` | `0.2` | Share of a provider's rate limit kept for OTP. |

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
deploy/           production Compose file, Caddy and the deploy script
k6/               load and kill tests
docs/             specs, results, devlog
```

</details>

## Status and limits

| | |
|---|---|
| Done | API and outbox, priority lanes, retry, DLQ, crash recovery, OTP quota, failover, control room, metrics, alerts, one-command kill test |
| In progress | Performance work, deployment to a single server |
| Planned | Automatic deployment from CI |

A study of the hard parts, not a product for real users: providers are simulated and the app has no login
of its own (the deployment above only puts a password on the admin paths). Real SMS, templates, an admin
UI, Kafka and Kubernetes are out of scope.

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
