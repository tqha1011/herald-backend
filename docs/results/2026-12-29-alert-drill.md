# Alert drill (2026-12-29)

One instance with all three lanes, Prometheus and Grafana from `ops/compose-observability.yml`,
`k6/ramp.js` at 30 req/s (5% OTP, 20% TXN, 75% marketing, SMS only). Provider latency 50 ms outside
the faults. Faults were injected with `PUT /sim/providers/{name}/channels/{channel}`, by stopping the
app, and by starting it with `herald.worker.streams=TXN,MARKETING`. Code at `0cf4744`, with the alert
rules of this change.

Grafana evaluates the rules every 10 s and the script read their state every 5 s. "Fired after" counts
from the fault, "cleared after" from the moment the fault was removed (for the last two, this includes
the app starting).

## Alerts

| # | Fault | Lasted | Alert | Fired after | Cleared after |
|---|---|---|---|---|---|
| 1 | `primary` errors 100% | 46 s | Circuit open | 15 s | 79 s |
| 2 | both providers errors 40% | 330 s | DLQ growing (expected) | did not fire | |
| 2 | | | Circuit open | 9 s | not cleared; cleared at 00:19, after the app was stopped |
| 2 | | | OTP slow | 145 s | 316 s |
| 2 | | | OTP not being consumed | pending 4 times, did not fire | |
| 3 | both providers latency 1.5 s | 54 s | OTP slow | 23 s | 310 s |
| 4 | app stopped | 106 s | Instance down | 76 s | 30 s |
| 5 | no worker for the OTP lane | 150 s | OTP not being consumed | 118 s | 18 s |
| 5 | | | OTP slow (fired twice) | 118 s | 319 s |

Scenario 3, and the stop in scenario 4, began while "Circuit open" from scenario 2 was still firing.
"OTP stuck in the outbox" was not drilled: it needs Redis to be stopped.

## Traffic during the provider faults

From Prometheus, over each fault plus about 15 s.

| # | Accepted | primary OK | primary ERROR | secondary OK | secondary ERROR | Retries | Died |
|---|---|---|---|---|---|---|---|
| 1 | 1830 | 277 | 15 | 1496 | 0 | 15 | 0 |
| 2 | 10349 | 395 | 76 | 99 | 71 | 147 | 0 |
| 3 | 2070 | 1060 | 0 | 0 | 0 | 0 | 0 |

## SMS circuit breakers

| Breaker | `OPEN` |
|---|---|
| primary | first at 23:28:55 for 60 s, last from 23:33:35 to 23:36:35 |
| secondary | from 23:31:05 until the app was stopped at 00:18 |

## Second run (2026-12-30)

Same setup, after `state()` of both breakers was changed to report `HALF_OPEN` once the wait is over.

| # | Fault | Lasted | Alert | Fired after | Cleared after |
|---|---|---|---|---|---|
| 6 | both providers errors 20% | 246 s | DLQ growing | 216 s | 261 s |
| 6 | | | OTP slow | 45 s | 225 s |
| 6 | | | Circuit open | 55 s | 90 s |
| 6 | | | OTP not being consumed | pending twice, did not fire | |
| 7 | both providers errors 100% | 40 s | Circuit open | 8 s | 89 s |

| # | Accepted | primary OK | primary ERROR | secondary OK | secondary ERROR | Retries | Died |
|---|---|---|---|---|---|---|---|
| 6 | 7830 | 3200 | 734 | 2094 | 491 | 1210 | 15 |
| 7 | 1650 | 274 | 20 | 0 | 15 | 35 | 0 |

In scenario 7 both SMS breakers were `OPEN` from 10:47:20 and `CLOSED` at 10:48:20. The secondary was
probed by traffic, so this run does not exercise a standby that nothing asks;
`ProviderCircuitBreakerContractTest#stateShowsHalfOpenOnceTheWaitHasPassedEvenIfNobodyAsks` does.
