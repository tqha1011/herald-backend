# Circuit open

**Alert:** `Circuit open`, for one provider and channel (for example `primary SMS`).

**What it means:** at least half of the last 20 calls (and at least 10) ended in an error or a timeout, so Herald stopped calling that integration for 30 s. After that, 3 probe calls decide whether it closes again.

**What users see:** with the primary open, traffic goes to the secondary. With both open, notifications wait and are tried again later; this does not use up their retry budget, but their expiry keeps running.

## Look

- "Calls per second by outcome" for that provider: `ERROR` or `TIMEOUT`?
- The other provider: is its breaker closed, and is it taking the traffic?
- `lastError` in `GET /v1/dlq` and the application log, for what the vendor answers.

## Do

- **One provider open:** check the vendor's status. Nothing to do in Herald unless the secondary also struggles.
- **Both open:** this is an outage for that channel. Contact the vendors. Watch "Retries, dead and expired".

## When the alert clears

About a minute after the breaker leaves `OPEN`. It does so when the 30 s wait is over, even with no traffic: it then shows `HALF_OPEN`, which means "ready to probe", not "healthy". The next call on that integration decides. For the secondary that is the next failover.

An alert that keeps firing means the probes keep failing and the breaker opens again.
