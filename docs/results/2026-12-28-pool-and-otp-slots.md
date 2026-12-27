# Pool size and OTP slots at 200, 1,000 and 2,000 req/s

3 runs of each on 2026-12-28, one of each in turn. Cells give the median, ranges the lowest and highest.

## Setup

Same machine, stores, simulator and message mix as [2026-12-27-ramp.md](2026-12-27-ramp.md), except:

- Every run starts a new app process from the jar (`java -XX:TieredStopAtLevel=1`), with a new database and a new Redis database.
- 30 s warm-up at 200 req/s, then 12 s at each of 200, 1,000 and 2,000 req/s.
- A run ends once OTP and TXN are all sent. Marketing is left unsent, so it has no latency here.
- The numbers are not comparable with those of 2026-12-27, which came from a long-running process.

## Dispatch latency (ms)

| req/s | Lane | Setting | p50 | p95 | p95 range | p99 | Waiting for relay, p50 | Waiting for worker and send, p50 |
|---|---|---|---|---|---|---|---|---|
| 200 | OTP | Pool 10, OTP 10 (base) | 116 | 170 | 161–209 | 173 | 51 | 65 |
| 200 | OTP | Pool 30, OTP 10 | 126 | 178 | 163–284 | 181 | 63 | 65 |
| 200 | OTP | Pool 10, OTP 30 | 123 | 167 | 165–169 | 173 | 58 | 65 |
| 200 | TXN | Pool 10, OTP 10 (base) | 636 | 1,067 | 1,065–1,073 | 1,103 | 521 | 102 |
| 200 | TXN | Pool 30, OTP 10 | 673 | 1,080 | 1,061–1,080 | 1,126 | 527 | 111 |
| 200 | TXN | Pool 10, OTP 30 | 623 | 1,064 | 1,057–1,069 | 1,111 | 500 | 102 |
| 1,000 | OTP | Pool 10, OTP 10 (base) | 130 | 201 | 172–11,271 | 296 | 59 | 65 |
| 1,000 | OTP | Pool 30, OTP 10 | 128 | 188 | 176–1,577 | 235 | 57 | 67 |
| 1,000 | OTP | Pool 10, OTP 30 | 135 | 873 | 165–5,563 | 1,262 | 64 | 68 |
| 1,000 | TXN | Pool 10, OTP 10 (base) | 879 | 1,072 | 1,066–20,006 | 1,151 | 535 | 334 |
| 1,000 | TXN | Pool 30, OTP 10 | 870 | 1,216 | 1,063–2,194 | 1,368 | 523 | 329 |
| 1,000 | TXN | Pool 10, OTP 30 | 890 | 2,232 | 1,034–10,480 | 2,678 | 516 | 375 |
| 2,000 | OTP | Pool 10, OTP 10 (base) | 11,866 | 15,018 | 13,037–16,832 | 15,149 | 102 | 11,736 |
| 2,000 | OTP | Pool 30, OTP 10 | 431 | 830 | 284–1,141 | 920 | 73 | 360 |
| 2,000 | OTP | Pool 10, OTP 30 | 3,189 | 5,181 | 5,011–9,633 | 5,306 | 122 | 3,021 |
| 2,000 | TXN | Pool 10, OTP 10 (base) | 18,209 | 21,969 | 16,483–23,600 | 22,074 | 758 | 16,345 |
| 2,000 | TXN | Pool 30, OTP 10 | 5,180 | 6,656 | 4,774–8,680 | 7,170 | 520 | 4,202 |
| 2,000 | TXN | Pool 10, OTP 30 | 13,390 | 16,593 | 13,569–17,219 | 16,992 | 902 | 10,608 |

## API accept

| Asked req/s | Setting | Accepted req/s | Range | Not sent by k6 | Failed | p95 ms | p95 range |
|---|---|---|---|---|---|---|---|
| 1,000 | Pool 10, OTP 10 (base) | 993 | 898–1,000 | 0–1,226 | 0 | 36 | 21–2,407 |
| 1,000 | Pool 30, OTP 10 | 994 | 951–1,000 | 0–594 | 0 | 17 | 13–515 |
| 1,000 | Pool 10, OTP 30 | 975 | 847–1,000 | 0–1,838 | 0 | 324 | 15–3,174 |
| 2,000 | Pool 10, OTP 10 (base) | 1,781 | 1,306–1,820 | 2,155–8,322 | 0 | 2,973 | 1,393–3,872 |
| 2,000 | Pool 30, OTP 10 | 2,000 | 2,000–2,000 | 0–0 | 0 | 41 | 23–55 |
| 2,000 | Pool 10, OTP 30 | 1,734 | 949–1,918 | 989–12,615 | 0 | 1,525 | 577–6,956 |

## During the 2,000 req/s step

| Setting | OTP sent/s | TXN sent/s | Marketing sent/s | Machine CPU | DB connections busy, mean | max |
|---|---|---|---|---|---|---|
| Pool 10, OTP 10 (base) | 24 (3–26) | 49 (8–54) | 15 (2–17) | 70% | 7.9 | 10 |
| Pool 30, OTP 10 | 99 (94–99) | 219 (210–267) | 62 (59–73) | 85% | 15.8 | 23 |
| Pool 10, OTP 30 | 40 (23–64) | 32 (30–52) | 10 (9–13) | 64% | 8.7 | 10 |

No run had a message accepted by the provider twice.
