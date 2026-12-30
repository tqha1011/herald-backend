# Instance down

**Alert:** `Instance down`: Prometheus has not been able to scrape the app for 1 minute.

**What it means:** the instance is stopped, hung, or unreachable from Prometheus. With a single instance, the API is not accepting notifications.

**What is safe:** every accepted notification is in Postgres. Work left unfinished is picked up again by another worker, or by the reconciler after `herald.reconciler.stale-after` (5 min).

## Look

```bash
curl -s localhost:8080/actuator/health
```

- Prometheus targets page, <http://localhost:9090/targets>: the error of the last scrape.
- The application log: the last lines before it stopped.

## Do

- **App not running:** start it, then check that "Instances up" returns and "Waiting in a state" drains.
- **App healthy but the target is down:** Prometheus cannot reach the host. Check the firewall and `ops/prometheus/prometheus.yml`.
- **Out of memory or out of connections:** look at the Resources row for the minutes before it went down.
