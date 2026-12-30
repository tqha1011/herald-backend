# DLQ growing

**Alert:** `DLQ growing`: more than 10 notifications died in 5 minutes.

**What it means:** Herald gave up on them. Nothing sends them again unless someone replays them.

## Look

The reason is on the dashboard ("Retries, dead and expired") and in `herald_dlq_total`:

| `reason` | Meaning |
|---|---|
| `rejected` | The provider refused the request: bad recipient, bad content, bad account |
| `retries_exhausted` | Every attempt failed: the provider kept erroring or timing out |

```bash
curl -s 'localhost:8080/v1/dlq?size=20' | jq '.[] | {id, channel, priority, lastError, attemptCount, expiresAt}'
```

## Do

1. Fix the cause first. Replaying into a broken provider only fills the DLQ again.
2. `retries_exhausted`: once the provider is healthy, replay. `rejected`: a replay gets the same answer until the input or the account is fixed.
3. Replay one:

```bash
curl -X POST localhost:8080/v1/dlq/<id>/replay
```

A replay gets a fresh retry budget. A notification past its `expiresAt` is refused: sending an old OTP is worse than not sending it.

A timeout means "unknown": the provider may have accepted the message. Retries carry the same idempotency token, so a vendor that de-duplicates will not send it twice.
