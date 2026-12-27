# Herald control room

The demo page: send messages, watch them move through the lanes, workers and providers, and break a provider.

```bash
./mvnw spring-boot:run        # in the repository root: the API on :8080
cd web && npm install && npm run dev
```

The dev server proxies `/v1` and `/sim` to `http://localhost:8080`; set `HERALD_API` to point elsewhere.
**Rush hour** sends 200 messages a second for 30 s (10 OTP, 40 TXN, 150 marketing), more marketing than its workers can send.
Set the rates and the length in the panel under the stage, also while it runs. Break a provider in the middle of it to see the failover under load.

`npm test` covers the logic that turns events into positions, `npm run build` type-checks and builds.
