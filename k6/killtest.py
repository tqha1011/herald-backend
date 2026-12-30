#!/usr/bin/env python3
"""Kill test: kill -9 the TXN worker in the middle of a load, start it again, then count what was
lost or sent twice, with provider dedupe off and on.

Instance A is the API, the provider simulator and a MARKETING worker. Instance B is the TXN worker
that gets killed; A stays up, because the simulator's ledger lives in its memory.

  python3 k6/killtest.py          # about 12 minutes
  python3 k6/killtest.py --quick  # one run of each, about 4 minutes

Needs Docker, Java 21, k6, and ports 8080 and 8081 free. It builds the jar (mvnw clean package, so
stop any app running from target/), starts its own throwaway Postgres and Redis, and removes them.

Exits 1 if a notification was lost, or was delivered twice with provider dedupe on.
Results and logs land in target/killtest.
"""
import glob, json, os, shutil, socket, subprocess, sys, time, urllib.request

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(REPO, "target", "killtest")
RUNS = 1 if "--quick" in sys.argv else 3
RATE, DURATION_S, KILL_AFTER_S, DOWN_S, LATENCY_MS = 40, 60, 20, 5, 500
CONTAINERS = {
    "herald-bench-pg": ["-p", "127.0.0.1:5440:5432", "-e", "POSTGRES_DB=bench", "-e", "POSTGRES_USER=bench",
                        "-e", "POSTGRES_PASSWORD=bench", "postgres:17.11-alpine"],
    "herald-bench-redis": ["-p", "127.0.0.1:6390:6379", "redis:8.6.1-alpine", "redis-server",
                           "--requirepass", "secret"],
}

def sh(*args):
    r = subprocess.run(args, capture_output=True, text=True)
    if r.returncode != 0:
        raise RuntimeError(f"{args[:6]} failed: {r.stderr[-800:]}")
    return r.stdout.strip()

def sql(q):
    return sh("docker", "exec", "herald-bench-pg", "psql", "-U", "bench", "-d", "bench",
              "-v", "ON_ERROR_STOP=1", "-At", "-F", "|", "-c", q)

def rcli(*a):
    return sh("docker", "exec", "herald-bench-redis", "redis-cli", "--no-auth-warning", "-a", "secret", *a)

def log(msg):
    print(time.strftime("%H:%M:%S"), msg, flush=True)

def require_free(port):
    # Otherwise wait_up would be answered by someone else's app and the numbers would be theirs.
    with socket.socket() as s:
        if s.connect_ex(("localhost", port)) == 0:
            raise SystemExit(f"port {port} is in use: stop what is listening there first")

def start_containers(created):
    for name, args in CONTAINERS.items():
        if sh("docker", "ps", "-aq", "-f", f"name=^{name}$"):
            raise SystemExit(f"{name} already exists. Remove it first: docker rm -fv {name}")
        sh("docker", "run", "-d", "--name", name, *args)
        created.append(name)
    for _ in range(60):
        try:
            sh("docker", "exec", "herald-bench-pg", "pg_isready", "-h", "localhost", "-U", "bench", "-d", "bench")
            rcli("PING")
            return
        except RuntimeError:
            time.sleep(1)
    raise RuntimeError("Postgres or Redis did not come up")

def build():
    log("building the jar")
    subprocess.run([os.path.join(REPO, "mvnw"), "-q", "clean", "package", "-DskipTests"], cwd=REPO, check=True)
    os.makedirs(OUT, exist_ok=True)
    shutil.copy(glob.glob(os.path.join(REPO, "target", "herald-backend-*.jar"))[0], os.path.join(OUT, "app.jar"))

def failures(results):
    found = []
    for mode, runs in results.items():
        for i, r in enumerate(runs, 1):
            bad = [k for k in ("not_sent", "sent_but_never_delivered", "pending_at_end") if r[k]]
            if r["recovery_s"] is None:
                bad.append("never recovered")
            if mode == "on" and r["delivered_twice"]:
                bad.append("delivered_twice")
            if bad:
                found.append(f"dedupe {mode}, run {i}: {', '.join(bad)}")
    return found

def table(results):
    print("\n| | dedupe off | dedupe on |\n|---|---|---|")
    for key in results["off"][0]:
        cells = [", ".join(str(r[key]) for r in results[mode]) for mode in ("off", "on")]
        print(f"| {key} | {cells[0]} | {cells[1]} |")

def start_app(name, port, streams, consumer):
    args = ["java", "-jar", f"{OUT}/app.jar",
            "--spring.docker.compose.enabled=false",
            "--spring.datasource.url=jdbc:postgresql://localhost:5440/bench",
            "--spring.datasource.username=bench", "--spring.datasource.password=bench",
            "--spring.data.redis.port=6390", f"--server.port={port}",
            f"--herald.worker.streams={streams}", f"--herald.worker.consumer={consumer}"]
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

def tune(dedupe):
    body = dict(latencyMs=LATENCY_MS, errorRate=0, timeoutRate=0, rateLimitPerSec=1000, dedupe=dedupe)
    urllib.request.urlopen(urllib.request.Request(
        "http://localhost:8080/sim/providers/primary/channels/SMS", json.dumps(body).encode(),
        {"Content-Type": "application/json"}, method="PUT"), timeout=5)

def unfinished():
    return int(sql("select count(*) from notifications where status in ('QUEUED','SENDING','RETRY_WAIT')"))

def run(name, dedupe):
    rcli("FLUSHALL")
    apps = {}
    try:
        apps["a"] = start_app(f"{name}-a", 8080, "MARKETING", "a-1")
        wait_up(8080)
        sql("truncate notifications, outbox, delivery_attempts restart identity cascade")
        tune(dedupe)
        apps["b"] = start_app(f"{name}-b", 8081, "TXN", "b-1")
        wait_up(8081)

        k6 = subprocess.Popen(["k6", "run", "-e", f"RATE={RATE}", "-e", f"DURATION={DURATION_S}s",
                               "-e", f"RUN={name}", f"{REPO}/k6/kill.js"],
                              stdout=open(f"{OUT}/{name}.k6.txt", "w"), stderr=subprocess.STDOUT)
        time.sleep(KILL_AFTER_S)
        apps["b"].kill()  # SIGKILL: nothing gets to finish or acknowledge
        apps["b"].wait()
        killed_at = time.time()
        sending = int(sql("select count(*) from notifications where status = 'SENDING'"))
        log(f"{name}: killed B with {sending} rows in SENDING")
        time.sleep(DOWN_S)
        apps["b"] = start_app(f"{name}-b2", 8081, "TXN", "b-1")
        k6_exit = k6.wait()

        recovered = None
        while time.time() - killed_at < 300:
            stuck = int(sql("select count(*) from notifications where status = 'SENDING' and lease_until < now() + interval '1 second'"))
            if unfinished() == 0 and stuck == 0:
                recovered = round(time.time() - killed_at, 1)
                break
            time.sleep(1)

        sim = json.load(urllib.request.urlopen("http://localhost:8080/sim/ledger", timeout=30))
        rows = [l.split("|") for l in sql("select public_id, status, attempt_count from notifications").splitlines()]
        return dict(
            k6_exit=k6_exit, sending_at_kill=sending, accepted=len(rows),
            not_sent=sum(1 for _, s, _ in rows if s != "SENT"),
            sent_but_never_delivered=sum(1 for i, s, _ in rows if s == "SENT" and not sim["delivered"].get(i)),
            delivered_twice=sum(1 for i, _, _ in rows if sim["delivered"].get(i, 0) > 1),
            requested_twice=sum(1 for i, _, _ in rows if sim["ledger"].get(i, 0) > 1),
            more_than_one_attempt=sum(1 for _, _, a in rows if int(a) > 1),
            recovery_s=recovered,
            pending_at_end=int(rcli("XPENDING", "notif:txn", "workers").splitlines()[0]))
    finally:
        for a in apps.values():
            a.terminate()
        for a in apps.values():
            a.wait(timeout=60)

def main():
    require_free(8080)
    require_free(8081)
    created = []
    try:
        start_containers(created)
        build()
        results = {"off": [], "on": []}
        for i in range(1, RUNS + 1):
            for mode in ("off", "on"):
                log(f"dedupe {mode}, run {i}")
                results[mode].append(run(f"{mode}-{i}", mode == "on"))
                log(json.dumps(results[mode][-1]))
                json.dump(results, open(f"{OUT}/results.json", "w"), indent=2)
    finally:
        for name in created:
            sh("docker", "rm", "-fv", name)
    table(results)
    found = failures(results)
    print("\n" + ("FAIL\n" + "\n".join(found) if found else "PASS"))
    sys.exit(1 if found else 0)

main()
