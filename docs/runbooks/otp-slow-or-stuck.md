# OTP slow or stuck

**Alerts:**

- `OTP slow`: more than 1% of OTPs late, dead or expired over 5 min.
- `OTP stuck in the outbox`: an OTP has waited more than 5 s to be published, for 1 min.
- `OTP not being consumed`: OTPs are in the stream and none was sent for 1 min.

**Why it matters:** a user is waiting at a login screen, and an OTP that arrives after it expired is useless.

## Look

Open the dashboard and read the row **Where is it stuck?** from left to right.

| You see | The problem is |
|---|---|
| Outbox lag of OTP is high | The relay is not publishing: Redis or Postgres |
| Queue depth of OTP grows, in flight is 0 | No worker is reading the OTP lane |
| In flight of OTP stays at its limit (10) | Every seat is waiting for a slow provider |
| Retries or `TIMEOUT` / `ERROR` outcomes rise | A provider is failing |
| "Held back by our own rate limit" is above 0 for OTP | The provider's rate limit is used up |

## Do

- **Relay:** check Redis (`docker compose exec cache redis-cli ping`), Postgres and the application log. Nothing is lost: the rows wait in `outbox` and are published when the relay recovers.
- **No worker:** check that a running instance has `OTP` in `herald.worker.streams` and `herald.worker.enabled=true`.
- **Slow or failing provider:** see [circuit open](circuit-open.md). The breaker reacts to errors and timeouts, not to slowness, so a slow provider that stays under the read timeout (2 s) is not failed over.
- **Rate limit:** find which lane is using the provider up. `herald.ratelimit.otp-reserve` is the share kept for OTP.
