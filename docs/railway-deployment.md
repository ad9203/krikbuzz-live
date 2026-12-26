# Krikbuzz Live — Railway + Vercel Deployment Reference

## Architecture Constraints
- **Backend:** Railway, **exactly 1 always-on instance** (Java 21, Spring Boot `4.2.1`).
  - The demo simulator (`DemoSimulatorService`), WebSocket fan-out hub (`BallWebSocketHub`), and rate limiters (`AuthRateLimiter`, `ChatRateLimiter`, `AskRateLimiter`) store state in memory — do **not** scale horizontally above 1 replica without external coordination.
- **Frontend:** Vercel static build (`frontend/frontend`, Vite + React).
- **Database:** Existing Neon PostgreSQL (Flyway owns schema evolution via `V1__baseline_schema.sql` and `V2__allow_void_prediction_status.sql`; `spring.jpa.hibernate.ddl-auto=validate`; `spring.flyway.baseline-on-migrate=false`). Existing populated Neon requires a separate approved one-time baseline at version `1` before deploying with Flyway enabled.

## Railway Service Settings (Backend)
- **Root Directory:** `backend/krikbuzz-backend`
- **Build Command:** `sh ./mvnw -B -DskipTests clean package`
- **Start Command:** `java -jar target/krikbuzz-backend-0.0.1-SNAPSHOT.jar` *(do not add `-Duser.timezone=UTC` until persisted timestamps are migrated to `Instant` + `timestamptz`)*
- **Healthcheck Path:** `/api/health`
- **Replicas:** **`1`** (always-on; disable sleep)

## Vercel Project Settings (Frontend)
- **Root Directory:** `frontend/frontend`
- **Framework Preset:** `Vite`
- **Install Command:** `npm ci`
- **Build Command:** `npm run build`
- **Output Directory:** `dist`
- **SPA Fallback:** `frontend/frontend/vercel.json` rewrites `/(.*)` → `/index.html`

## Health & Readiness Endpoints
- `GET /api/health` — **Liveness probe** (always returns `{"status":"ok"}` with zero DB dependency).
- `GET /api/health/ready` — **Readiness probe** (executes `SELECT 1` with a `2s` query timeout; returns HTTP `200 {"status":"ready"}` when DB is reachable, HTTP `503 {"status":"unavailable"}` when unavailable; never exposes DB URLs, credentials, SQL, or stack traces).

## Required & Recommended Railway Environment Variables
*(Never commit or share real secret values.)*

| Variable | Value / Recommendation | Notes |
| --- | --- | --- |
| `PORT` | *(host-injected)* | Bound via `server.port=${PORT:8080}` |
| `TZ` | *(leave unset for now; see Timestamp Convention below)* | Do **not** set `TZ=UTC` to silently alter persisted `LocalDateTime` semantics |
| `DB_URL` | Neon JDBC URL (`sslmode=require`) | Secret |
| `DB_USERNAME` | Neon DB user | Secret |
| `DB_PASSWORD` | Neon DB password | Secret |
| `DB_POOL_MAX_SIZE` | `8` | Default conservative HikariCP cap for 1 instance |
| `DB_POOL_MIN_IDLE` | `1` | Default |
| `DB_POOL_CONNECTION_TIMEOUT_MS` | `10000` | Default |
| `DB_POOL_MAX_LIFETIME_MS` | `1800000` | Default (30 min) |
| `SHUTDOWN_TIMEOUT` | `15s` | Graceful shutdown window for HTTP + simulator |
| `JWT_SECRET` | Random 64-byte string (`>=32` bytes required) | Secret; rotation invalidates active sessions |
| `JWT_EXPIRATION_MS` | `86400000` | 24 hours |
| `ADMIN_EMAIL` / `ADMIN_PASSWORD` / `ADMIN_NAME` | Operator credentials | Idempotent bootstrap; never document in public README |
| `FRONTEND_ORIGIN` | `https://<your-vercel-app>.vercel.app` | Exact origin, no trailing slash (drives CORS + WS) |
| `SIMULATOR_ENABLED` | `true` | Master switch |
| `SIMULATOR_AUTO_START` | `true` | Auto-starts demo match on backend boot |
| `SIMULATOR_INTERVAL_MS` | `2500` | Keeps cadence `< 3s` |
| `SIMULATOR_CYCLE_TRANSITION_DELAY_MS` | `5000` | Non-blocking result banner hold before rollover |
| `SIMULATOR_OVERS_PER_INNINGS` | `20` | T20 innings length |
| `WS_MAX_CONNECTIONS` | `200` | Atomic global WS cap (rejects excess with close code `1013`) |
| `AUTH_RATE_LIMIT_MAX` | `20` | Per-endpoint rolling limit per `remoteAddr` |
| `AUTH_RATE_LIMIT_WINDOW_SECONDS` | `60` | Rolling window duration |
| `AUTH_RATE_LIMIT_MAX_KEYS` | `10000` | Bounded memory cap with expired-entry pruning |
| `GEMINI_API_KEY` | Gemini Developer API key | Secret; backend only |
| `GEMINI_MODEL` | Active Gemini Flash model | Primary AI provider |
| `GROQ_API_KEY` | Groq API key | Secret; secondary fallback |
| `MODERATION_FALLBACK_ENABLED` | `true` | Gemini → Groq fallback (fail-closed `503`) |
| `COMMENTARY_ENABLED` | `true` | Async non-blocking commentary |
| `COMMENTARY_MIN_INTERVAL_MS` | `5000` | Recommended throttle to protect free-tier AI quotas |
| `ASK_ENABLED` | `true` | Grounded Q&A (`5/60s` per FAN) |
| `JPA_SHOW_SQL` / `JPA_FORMAT_SQL` | `false` / `false` | Keep off in production |

## Vercel Environment Variables
| Variable | Value |
| --- | --- |
| `VITE_API_BASE_URL` | `https://<your-railway-service>.up.railway.app/api` |

`WS_BASE_URL` is derived automatically (`wss://<your-railway-service>.up.railway.app/ws`).

## Pre-Launch Proxy & Auth Rate-Limit Verification (Blocker Before Public Traffic)
- `AuthRateLimiter` currently keys strictly by `HttpServletRequest.getRemoteAddr()` and does **not** trust arbitrary `X-Forwarded-For` headers (spoofing-safe).
- Behind Railway's reverse proxy, `getRemoteAddr()` resolves to the proxy address unless trusted-proxy handling is configured — meaning all external visitors would share one `20/60s` bucket per auth endpoint (`login` / `signup`).
- **Required staging check before public judge traffic:**
  1. Deploy to Railway staging and inspect the exact proxy source IP and forwarding header(s) sent by Railway's edge proxy.
  2. Configure `server.forward-headers-strategy=native` together with an explicit `server.tomcat.remoteip.internal-proxies` regex matching **only** Railway's verified private proxy subnet (never trust arbitrary client-supplied `X-Forwarded-For`).
  3. Verify from two distinct client networks that hitting `429` on one client does **not** block the other client, and that spoofing `X-Forwarded-For` does **not** bypass the limit.

## AI Quota Protection
- Keep `COMMENTARY_MIN_INTERVAL_MS=5000` in production so async AI commentary calls stay bounded regardless of delivery bursts.
- Ball persistence, scoreboard updates, and WebSocket ball delivery never wait for AI commentary.
- Chat moderation remains fail-closed (`503` if both Gemini and Groq fail); Ask returns `503` when providers are unavailable.

## Flyway Schema Ownership & Baseline Cutover Gate
- Flyway dependencies (`spring-boot-starter-flyway:4.2.1` and `flyway-database-postgresql:12.11.0`, BOM-managed) manage schema changes from `classpath:db/migration`:
  - `V1__baseline_schema.sql`: Verified Neon baseline (8 tables, 92 columns, 26 indexes, 9 FKs, 8 CHECKs; preserves `timestamp without time zone` in IST and original `PENDING`/`SETTLED` constraint).
  - `V2__allow_void_prediction_status.sql`: Drops `predictions_status_check` (fails loudly if absent) and re-adds it allowing `PENDING`, `SETTLED`, and `VOID`.
- `spring.jpa.hibernate.ddl-auto=validate` and `spring.flyway.baseline-on-migrate=false` are set by default. **Do not** permanently enable `baseline-on-migrate=true` in production.
- **Required separate approval before first production Neon boot:** Baseline the existing populated Neon DB at version `1` (after taking a snapshot and verifying on a staging branch), then apply `V2`. See [docs/flyway-migration-readiness.md](flyway-migration-readiness.md).

## Timestamp Convention & Future UTC Migration (Separate Approved Phase)
- **Current persisted timestamp convention (`LocalDateTime` / PostgreSQL `timestamp without time zone`):** **IST (`Asia/Kolkata`, UTC+05:30)** wall-clock time via the explicit Spring `persistedTimestampClock` bean (`PersistedTimestampConfig`). This preserves consistency with existing local/Neon historical rows.
- **Current runtime/security timestamp convention (`Instant`):** **UTC** (`Clock.systemUTC()` / `Instant.now()`), used for JWTs, rate limiters, error payloads, `PredictionUpdateMessage.timestamp`, and simulator tick/transition telemetry (`lastTickAt`, `nextCycleAt`). The API therefore currently exposes **both** formats (offset-less IST strings for persisted entities, trailing-`Z` UTC strings for runtime `Instant` fields).
- **Why `spring.jackson.time-zone=UTC` does not change `LocalDateTime`:** It affects timezone-aware serialization/deserialization only; it does **not** change `LocalDateTime.now()`, JDBC writes, or offset-less `LocalDateTime` JSON output.
- **Why `TZ=UTC` / `-Duser.timezone=UTC` must not be relied on yet:** Setting host/JVM timezone to UTC does not convert existing historical rows and previously risked mixing UTC and IST values in offset-less columns. Persisted timestamps now explicitly use `Asia/Kolkata` regardless of host timezone, including simulator restart recovery (`shouldHoldForCycleTransition()`).
- **Known frontend compatibility note:** `matchState.js` (`parsePersistedIstTimestampMs`, used by `resolveInitialResults`) now interprets offset-less `completedAt` strings as IST (`+05:30`) while preserving explicit `Z` / numeric offsets (fixing the `+5h30m` refresh-countdown inflation). `FanChatPanel.jsx` still parses offset-less `createdAt` in browser local time and is intentionally deferred until historical provenance is verified across legacy Neon `chat_messages` rows.
- **Future migration target:** Standardize persisted columns on Java `Instant` + PostgreSQL `timestamptz` with `hibernate.jdbc.time_zone=UTC`, emitting trailing-`Z` ISO-8601 UTC strings uniformly. Any historical conversion requires an approved Neon provenance check, backup/snapshot, and Flyway migration plan — do **not** run bulk IST→UTC conversions blindly.
