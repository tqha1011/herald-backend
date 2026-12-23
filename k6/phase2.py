#!/usr/bin/env python3
"""Phase 2 benchmark (B1, B2, B3 of docs/specs/04-benchmarks.md, plus a B3 burst variant).

Starts an API + shared worker instance and an OTP worker instance, drives them with k6 and reads
dispatch latency from the database. It truncates that database, so give it throwaway containers:

  docker run -d --name herald-bench-pg -p 127.0.0.1:5440:5432 -e POSTGRES_DB=bench \\
    -e POSTGRES_USER=bench -e POSTGRES_PASSWORD=bench postgres:17.11-alpine
  docker run -d --name herald-bench-redis -p 127.0.0.1:6390:6379 redis:8.6.1-alpine \\
    redis-server --requirepass secret
  ./mvnw package -DskipTests
  python3 k6/phase2.py            # about 22 minutes; --quick for a rehearsal
  docker rm -fv herald-bench-pg herald-bench-redis

Results and logs land in target/bench.
"""
import glob, json, os, shutil, subprocess, sys, time, urllib.request

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(REPO, "target", "bench")
os.makedirs(OUT, exist_ok=True)
shutil.copy(glob.glob(os.path.join(REPO, "target", "herald-backend-*.jar"))[0], os.path.join(OUT, "app.jar"))
QUICK = "--quick" in sys.argv
RUNS = 1 if QUICK else 3
BACKLOG = 5_000 if QUICK else 100_000
OTP_DURATION = "10s" if QUICK else "60s"
STREAMS = ["notif:otp", "notif:txn", "notif:marketing"]

def sh(*args, **kw):
    r = subprocess.run(args, capture_output=True, text=True, **kw)
    if r.returncode != 0 and not kw.get("ok"):
        raise RuntimeError(f"{args[:6]} failed: {r.stderr[-800:]}")
    return r

def sql(q):
    return sh("docker", "exec", "herald-bench-pg", "psql", "-U", "bench", "-d", "bench",
              "-v", "ON_ERROR_STOP=1", "-At", "-F", "|", "-c", q).stdout.strip()

def rcli(*a):
    return sh("docker", "exec", "herald-bench-redis", "redis-cli", "--no-auth-warning", "-a", "secret", *a).stdout.strip()

def log(msg):
    print(time.strftime("%H:%M:%S"), msg, flush=True)

def start_app(name, extra):
    args = ["java", "-jar", f"{OUT}/app.jar",
            "--spring.docker.compose.enabled=false",
            "--spring.datasource.url=jdbc:postgresql://localhost:5440/bench",
            "--spring.datasource.username=bench", "--spring.datasource.password=bench",
            "--spring.data.redis.port=6390"] + extra
    return subprocess.Popen(args, stdout=open(f"{OUT}/{name}.log", "w"), stderr=subprocess.STDOUT, cwd=OUT)

def wait_up(port):
    for _ in range(90):
        try:
            if b'"UP"' in urllib.request.urlopen(f"http://localhost:{port}/actuator/health", timeout=2).read():
                return
        except Exception:
            pass
        time.sleep(1)
    raise RuntimeError(f"app on {port} did not come up")

def clean():
    # Streams first so nothing new is picked up, then let what is in flight finish before truncating.
    for s in STREAMS:
        rcli("XTRIM", s, "MAXLEN", "0")
    time.sleep(3)
    sql("truncate notifications, outbox, delivery_attempts restart identity cascade")

def wait_drained(timeout=900):
    start = time.time()
    while time.time() - start < timeout:
        if sql("select count(*) from notifications where status in ('QUEUED','SENDING')") == "0":
            return round(time.time() - start, 1)
        time.sleep(1)
    return None

def latency(where):
    rows = sql(f"""
        select priority, count(*),
               round(percentile_cont(0.5) within group (order by ms)),
               round(percentile_cont(0.95) within group (order by ms)),
               round(percentile_cont(0.99) within group (order by ms)),
               round(max(ms))
        from (select priority, (extract(epoch from sent_at - created_at) * 1000)::numeric ms
              from notifications where status = 'SENT' and {where}) t
        group by priority order by priority""")
    out = {}
    for line in rows.splitlines():
        p, n, p50, p95, p99, mx = line.split("|")
        out[p] = dict(n=int(n), p50=int(p50), p95=int(p95), p99=int(p99), max=int(mx))
    return out

def health(where="true"):
    statuses = dict(l.split("|") for l in sql(f"select status, count(*) from notifications where {where} group by status").splitlines())
    multi = sql("select count(*) from (select notification_id from delivery_attempts group by 1 having count(*) > 1) t")
    return dict(statuses=statuses, sent_more_than_once=int(multi))

def k6(script, name, env):
    cmd = ["k6", "run", "--summary-export", f"{OUT}/{name}.k6.json"]
    for k, v in env.items():
        cmd += ["-e", f"{k}={v}"]
    r = subprocess.run(cmd + [f"{REPO}/k6/{script}"], capture_output=True, text=True)
    open(f"{OUT}/{name}.k6.txt", "w").write(r.stdout + r.stderr)
    return r.returncode

def preload(tag):
    sql(f"""with n as (
        insert into notifications (public_id, client_id, idempotency_key, request_hash, channel, priority, recipient, payload)
        select gen_random_uuid(), 'preload', '{tag}-' || g, decode(repeat('00', 32), 'hex'), 'SMS', 'MARKETING',
               '+8491' || lpad(g::text, 8, '0'), '{{"body": "Big sale today", "subject": null}}'::jsonb
        from generate_series(1, {BACKLOG}) g returning id)
        insert into outbox (notification_id, stream) select id, 'notif:marketing' from n""")

def pending():
    return {s: rcli("XPENDING", s, "workers").splitlines()[0] for s in STREAMS}

results = {"quick": QUICK, "backlog": BACKLOG, "B1": [], "B2": [], "B3": [], "B3_burst": []}

def save():
    json.dump(results, open(f"{OUT}/results.json", "w"), indent=2)

apps = []
try:
    apps.append(start_app("shared", ["--herald.worker.streams=TXN,MARKETING", "--herald.worker.consumer=shared-1"]))
    wait_up(8080)
    apps.append(start_app("otp", ["--server.port=8081", "--herald.worker.streams=OTP", "--herald.worker.consumer=otp-1"]))
    wait_up(8081)
    log("both instances up")

    log("warm-up")
    k6("otp.js", "warmup", {"RATE": "50", "DURATION": "10s" if QUICK else "60s", "RUN": "warm"})
    wait_drained()

    for i in range(1, RUNS + 1):
        clean()
        log(f"B1 run {i}")
        env = {"RATE": "200", "DURATION": "10s" if QUICK else "2m", "WARMUP": "5s" if QUICK else "1m"}
        code = k6("baseline.js", f"b1-{i}", env)
        drain = wait_drained()
        skip = 5 if QUICK else 60
        measured = f"created_at >= (select min(created_at) from notifications) + interval '{skip} seconds'"
        m = json.load(open(f"{OUT}/b1-{i}.k6.json"))["metrics"]
        results["B1"].append(dict(k6_exit=code, drain_after_load_s=drain, dispatch_ms=latency(measured),
                                  accept=m.get("http_req_duration{phase:measure}"), health=health()))
        save()

    for i in range(1, RUNS + 1):
        clean()
        log(f"B2 run {i}")
        code = k6("otp.js", f"b2-{i}", {"DURATION": OTP_DURATION, "RUN": f"b2-{i}"})
        wait_drained()
        results["B2"].append(dict(k6_exit=code, dispatch_ms=latency("priority = 'OTP'"), health=health()))
        save()

    # B3: the backlog is already in Redis when the OTPs arrive.
    for i in range(1, RUNS + 1):
        clean()
        log(f"B3 run {i}: preload {BACKLOG}")
        preload(f"b3-{i}")
        start = time.time()
        while sql("select count(*) from outbox where published_at is null") != "0":
            time.sleep(1)
        relayed = round(time.time() - start, 1)
        log(f"relayed in {relayed}s, running OTP")
        code = k6("otp.js", f"b3-{i}", {"DURATION": OTP_DURATION, "RUN": f"b3-{i}"})
        time.sleep(3)
        left = int(sql("select count(*) from notifications where priority = 'MARKETING' and status = 'QUEUED'"))
        results["B3"].append(dict(k6_exit=code, relay_backlog_s=relayed, marketing_still_queued=left,
                                  dispatch_ms=latency("priority = 'OTP'"), otp=health("priority = 'OTP'")))
        save()

    # Variant: OTPs arrive while the relay is still moving the blast out of the outbox.
    for i in range(1, RUNS + 1):
        clean()
        log(f"B3 burst run {i}")
        preload(f"burst-{i}")
        code = k6("otp.js", f"b3b-{i}", {"DURATION": OTP_DURATION, "RUN": f"b3b-{i}"})
        time.sleep(3)
        left = int(sql("select count(*) from notifications where priority = 'MARKETING' and status = 'QUEUED'"))
        results["B3_burst"].append(dict(k6_exit=code, marketing_still_queued=left,
                                        dispatch_ms=latency("priority = 'OTP'"), otp=health("priority = 'OTP'")))
        save()

    results["pending_at_end"] = pending()
    save()
    clean()
    log("done")
finally:
    for a in apps:
        a.terminate()
    for a in apps:
        a.wait(timeout=60)
