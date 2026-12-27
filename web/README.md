# Herald control room

The demo page: send messages, watch them move through the lanes, workers and providers, and break a provider.

```bash
./mvnw spring-boot:run        # in the repository root: the API on :8080
cd web && npm install && npm run dev
```

The dev server proxies `/v1` and `/sim` to `http://localhost:8080`; set `HERALD_API` to point elsewhere.
`npm test` covers the logic that turns events into positions, `npm run build` type-checks and builds.
