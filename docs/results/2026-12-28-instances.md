# 1 instance against 3, pool 20 each, up to 3,000 req/s

Runs on 2026-12-28, one of each in turn. Cells give the median, ranges the lowest and highest.

## Setup

Same machine, stores, simulator settings and message mix as [2026-12-27-ramp.md](2026-12-27-ramp.md), except:

- Code: b2b73b2, pool size set on the command line.
- Each instance: the jar with `-XX:TieredStopAtLevel=1 -Xmx1g`, pool 20, OTP 10, TXN 24, MARKETING 6, relay and simulator included.
- Three instances share Postgres and Redis on one machine; k6 sends each the same share.
- A new database and Redis database for every run. 30 s warm-up at 200 req/s, then 12 s per rate.
- A run ends once OTP and TXN are all sent. Marketing is left unsent.
- Runs: 1 instance 3, 3 instances 3.

## API accept

| Asked req/s | Setting | Accepted req/s | Range | Not sent by k6 | Failed | p95 ms | p95 range |
|---|---|---|---|---|---|---|---|
| 200 | 1 instance | 200 | 200–200 | 0–6 | 0 | 19 | 12–20 |
| 200 | 3 instances | 200 | 200–200 | 0–0 | 0 | 22 | 19–25 |
| 1,000 | 1 instance | 996 | 837–1,000 | 0–1,951 | 0 | 201 | 12–2,337 |
| 1,000 | 3 instances | 999 | 992–1,000 | 0–92 | 0 | 78 | 60–86 |
| 2,000 | 1 instance | 1,981 | 1,132–2,000 | 0–10,421 | 0 | 227 | 94–2,019 |
| 2,000 | 3 instances | 1,938 | 1,936–1,971 | 356–767 | 0 | 543 | 402–575 |
| 3,000 | 1 instance | 1,757 | 1,661–2,698 | 3,624–16,068 | 0 | 1,544 | 884–1,565 |
| 3,000 | 3 instances | 2,214 | 2,113–2,242 | 9,105–10,605 | 0 | 1,193 | 1,152–1,346 |

## Dispatch latency (ms)

| req/s | Lane | Setting | p50 | p95 | p95 range | p99 | Waiting for relay, p50 | Waiting for worker and send, p50 |
|---|---|---|---|---|---|---|---|---|
| 200 | OTP | 1 instance | 118 | 175 | 162–178 | 191 | 55 | 64 |
| 200 | OTP | 3 instances | 122 | 166 | 165–173 | 179 | 53 | 68 |
| 200 | TXN | 1 instance | 634 | 1,071 | 1,068–1,073 | 1,121 | 510 | 104 |
| 200 | TXN | 3 instances | 499 | 973 | 866–1,019 | 1,048 | 393 | 92 |
| 1,000 | OTP | 1 instance | 139 | 929 | 165–11,149 | 1,114 | 64 | 66 |
| 1,000 | OTP | 3 instances | 147 | 253 | 242–294 | 319 | 38 | 101 |
| 1,000 | TXN | 1 instance | 882 | 1,685 | 1,051–17,394 | 1,754 | 529 | 385 |
| 1,000 | TXN | 3 instances | 653 | 1,062 | 1,014–1,072 | 1,124 | 374 | 239 |
| 2,000 | OTP | 1 instance | 3,108 | 3,714 | 3,115–20,588 | 3,774 | 80 | 3,010 |
| 2,000 | OTP | 3 instances | 2,774 | 5,022 | 4,295–5,929 | 5,231 | 81 | 2,675 |
| 2,000 | TXN | 1 instance | 7,734 | 22,533 | 19,647–24,811 | 22,886 | 545 | 7,120 |
| 2,000 | TXN | 3 instances | 7,951 | 16,624 | 14,220–17,015 | 16,795 | 1,118 | 6,842 |
| 3,000 | OTP | 1 instance | 12,207 | 13,444 | 11,281–16,354 | 13,502 | 241 | 12,015 |
| 3,000 | OTP | 3 instances | 5,498 | 8,330 | 7,644–8,623 | 8,480 | 101 | 5,409 |
| 3,000 | TXN | 1 instance | 23,844 | 25,270 | 19,437–31,431 | 25,395 | 2,408 | 20,054 |
| 3,000 | TXN | 3 instances | 11,354 | 13,351 | 12,472–13,620 | 13,595 | 1,937 | 9,537 |

## During each step

| req/s | Setting | OTP sent/s | TXN sent/s | Marketing sent/s | Machine CPU | DB connections busy, mean | max |
|---|---|---|---|---|---|---|---|
| 200 | 1 instance | 8 (8–10) | 37 (37–39) | 83 (80–86) | 40% | 2.8 | 20 |
| 200 | 3 instances | 11 (10–11) | 38 (37–40) | 138 (136–143) | 56% | 0.4 | 2 |
| 1,000 | 1 instance | 46 (25–49) | 177 (90–188) | 74 (42–89) | 68% | 8.0 | 20 |
| 1,000 | 3 instances | 51 (47–52) | 187 (182–200) | 144 (141–166) | 83% | 20.5 | 35 |
| 2,000 | 1 instance | 67 (6–74) | 150 (15–168) | 42 (4–47) | 78% | 15.6 | 20 |
| 2,000 | 3 instances | 54 (48–66) | 112 (109–146) | 35 (32–45) | 93% | 35.4 | 54 |
| 3,000 | 1 instance | 10 (8–12) | 24 (22–30) | 6 (5–7) | 81% | 12.8 | 19 |
| 3,000 | 3 instances | 33 (29–34) | 86 (79–88) | 22 (19–23) | 97% | 31.8 | 41 |

## Checks

| Setting | Run | Seconds for OTP and TXN to finish after the load | OTP and TXN sent but not delivered | Delivered twice |
|---|---|---|---|---|
| 1 instance | 1 | 25 | 0 | 0 |
| 1 instance | 2 | 28 | 0 | 0 |
| 1 instance | 3 | 19 | 0 | 0 |
| 3 instances | 1 | 6 | 0 | 0 |
| 3 instances | 2 | 6 | 0 | 0 |
| 3 instances | 3 | 10 | 0 | 0 |
