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

## The alert does not clear

A hand-written breaker (`herald.circuit-breaker.type=hand`) leaves `OPEN` only when a send asks it for permission.

- **Primary:** every new notification on the channel asks. With no traffic it stays `OPEN`; send one notification to let it probe.
- **Secondary:** it is asked only while the primary refuses. Once the primary is healthy again, nothing asks the secondary, so it stays `OPEN` and the alert keeps firing. Sending notifications does not help. It will probe at the next failover; restarting the instance also resets it.
