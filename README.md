# Krikbuzz Live

Always-live, mobile-first cricket match centre with real-time WebSocket delivery replay, full T20 match lifecycle tracking, over predictions, AI-moderated fan chat, asynchronous AI ball-by-ball commentary, grounded match Q&A, and an admin simulator dashboard.

For deep technical details, see [ARCHITECTURE.md](ARCHITECTURE.md).

## Live Deployment

| Component | URL | Status |
| --- | --- | --- |
| **Live Frontend (Vercel)** | https://krikbuzz-live-k3jn.vercel.app | Live |
| **Backend Liveness (Railway)** | https://krikbuzz-live-staging.up.railway.app/api/health | `200 {"status":"ok"}` (no DB dependency) |
| **Backend Readiness (Railway)** | https://krikbuzz-live-staging.up.railway.app/api/health/ready | `200 {"status":"ready"}` (`SELECT 1`, `2s` timeout) |

> **Current deployment status:** The hosted environment runs on **Railway staging** (1 Railway replica, TCP Proxy disabled) connected to the **Neon PostgreSQL 18.7 staging branch** with Flyway `V1` (baseline) + `V2` (`VOID` prediction status) applied and Hibernate `ddl-auto=validate` enabled.

## Feature Checklist

- [x] **Live Scoreboard & T20 Match Lifecycle** — Real-time runs, wickets, overs, run rate, target chase tracker, innings transitions (20 overs / 10 wickets / target reached with extras), tie and win-margin calculation, durable cycle results, and automatic cycle rollover with a 5-second result hold.
- [x] **Reconnect-Safe WebSocket Feed** — `/ws?matchId=demo&since=N` streams sequenced ball events with gap-free, duplicate-free replay, per-connection ordered writes, backpressure queues, and a global connection cap (close code `1013`).
- [x] **Over Predictions & Leaderboard** — Authenticated `FAN` predictions (`0-5`, `6-10`, `11+`), atomic over locking, partial-over settlement on early innings end, `VOID` status for unplayed future overs, and live ranked leaderboard.
- [x] **AI-Moderated Fan Chat** — Cycle-scoped live chat with per-user rolling rate limiting (`5 msg / 10s`), Gemini primary → Groq fallback moderation (fail-closed `503` on outage, `422` on abusive messages), and public history (max 50 messages, no internal user IDs).
- [x] **AI Ball-by-Ball Commentary** — Asynchronous, non-blocking commentary pipeline (`type: "commentary"`) with idempotent DB claiming, Gemini primary → Groq fallback, quota throttling (`5s` min interval), and cycle-aware UI reset.
- [x] **Ask the Match** — Stateless `FAN`-only Q&A grounded in live persisted match facts with per-user rate limiting (`5 Q / 60s`).
- [x] **Admin Simulator Dashboard** — State-based `ADMIN`-only console (`status`, `start`, `stop` with inline confirmation, `step` when paused, 5-second visibility-scoped polling, strict `401`/`403` handling).
- [x] **Reliability & Security Hardening** — Graceful shutdown (`15s`), safe error responses (`stacktrace=never`), HikariCP tuning, Flyway-managed schema (`V1` + `V2`), HS256 JWT with live DB role verification, and shared AI HTTP clients with circuit breakers.

## Judge Walkthrough

1. **Watch live action (no sign-in required):** Open https://krikbuzz-live-k3jn.vercel.app. Observe the live scoreboard, recent-balls strip, ball-by-ball feed, AI commentary, run-chase tracker (in innings 2), connection status badge, and leaderboard.
2. **Test reconnect safety:** Toggle offline / refresh the page — the client reconnects using `since=<lastSeq>` and replays missed deliveries without duplicates or gaps.
3. **Sign up as a FAN:** Create a new account via the header/Auth bar (strong email & password validation enforced; role is always assigned as `FAN`).
4. **Submit an over prediction:** Pick an upcoming over (`0-5`, `6-10`, or `11+`). Watch it transition to `SETTLED` once the over completes, or `VOID` if the innings ends before that over is played. Check your rank in the Leaderboard card.
5. **Post in Fan Chat:** Send a normal message (`201 Created`, broadcast live) and observe moderation protecting the room (`422` on abusive content, fail-closed `503` if both AI providers are down).
6. **Ask the Match:** Use a quick prompt or enter a custom question (e.g., *"What is the current score?"* or *"How many runs in the last over?"*) to get a concise answer grounded strictly in persisted match data.
7. **Admin Simulator Console (operator-only):** `ADMIN` accounts see a Dashboard shortcut for `Start`, `Stop` (with inline confirmation), and manual `Step` (when paused). `FAN` and anonymous users receive `403`/`401` on all admin routes.

*(Demo simulator credentials are never published in the repository.)*

## Technology Stack

- **Backend:** Java 21, Spring Boot 4.2.1, Spring Data JPA, Spring Security (HS256 JWT), Spring WebSocket, Flyway, Maven Wrapper 3.3.4
- **Frontend:** React 19, Vite 8, Axios, Lucide React
- **Database:** Neon PostgreSQL 18.7 (H2 PostgreSQL-compatibility mode for isolated automated tests)
- **AI Providers:** Google Gemini Developer API (primary) + Groq API (secondary fallback), backend-only
- **Hosting:** Railway (backend, 1 replica) + Vercel (frontend static SPA)

## Repository Structure

```text
krikbuzz-live/
├── backend/krikbuzz-backend/   # Railway root directory (Spring Boot + Flyway + Maven)
│   ├── .env.example            # Public placeholder template for backend env vars
│   └── src/main/resources/db/migration/  # Flyway V1 baseline + V2 VOID status constraint
├── frontend/frontend/          # Vercel root directory (React + Vite)
│   ├── .env.example            # Public placeholder template for frontend env vars
│   └── vercel.json             # SPA rewrite to /index.html
├── ARCHITECTURE.md             # System design, data model, AI resilience & trade-offs
└── README.md                   # Overview, setup, demo guide & limitations
```

## Local Setup

### Backend (`http://localhost:8080`)
1. Provide environment variables locally via your shell or IDE run configuration (reference [`backend/krikbuzz-backend/.env.example`](backend/krikbuzz-backend/.env.example); never commit real `.env` files).
2. Set at least `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, and `JWT_SECRET` (minimum 32 bytes).
3. Start the backend:
   ```powershell
   cd backend/krikbuzz-backend
   .\mvnw.cmd spring-boot:run
   ```
   On Linux/macOS:
   ```sh
   cd backend/krikbuzz-backend
   sh ./mvnw spring-boot:run
   ```

### Frontend (`http://localhost:5173`)
1. Copy [`frontend/frontend/.env.example`](frontend/frontend/.env.example) to `frontend/frontend/.env` (optional locally; defaults to `http://localhost:8080/api`).
2. Install dependencies and run the dev server:
   ```sh
   cd frontend/frontend
   npm ci
   npm run dev
   ```

## Environment Variables (Placeholders Only)

Full templates: [`backend/krikbuzz-backend/.env.example`](backend/krikbuzz-backend/.env.example) and [`frontend/frontend/.env.example`](frontend/frontend/.env.example).

| Scope | Key Variables |
| --- | --- |
| **Backend required** | `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, `JWT_SECRET`, `FRONTEND_ORIGIN` |
| **Backend runtime & limits** | `PORT`, `SHUTDOWN_TIMEOUT`, `DB_POOL_MAX_SIZE`, `WS_MAX_CONNECTIONS`, `AUTH_RATE_LIMIT_*`, `CHAT_RATE_LIMIT_*`, `ASK_RATE_LIMIT_*` |
| **Simulator & admin bootstrap** | `SIMULATOR_ENABLED`, `SIMULATOR_AUTO_START`, `SIMULATOR_INTERVAL_MS`, `SIMULATOR_CYCLE_TRANSITION_DELAY_MS`, `ADMIN_EMAIL`, `ADMIN_PASSWORD`, `ADMIN_NAME` |
| **AI providers (backend-only)** | `GEMINI_API_KEY`, `GEMINI_MODEL`, `GROQ_API_KEY`, `GROQ_MODEL`, `MODERATION_FALLBACK_ENABLED`, `COMMENTARY_ENABLED`, `COMMENTARY_MIN_INTERVAL_MS=5000`, `ASK_ENABLED` |
| **Frontend (build-time public)** | `VITE_API_BASE_URL` (auto-derives `wss://.../ws`), optional `VITE_WS_BASE_URL` |

> Never expose backend secrets (`GEMINI_API_KEY`, `GROQ_API_KEY`, `JWT_SECRET`, `DB_*`, `ADMIN_*`) to the frontend or prefix them with `VITE_`.

## Running Automated Tests

**Backend (isolated H2 — no Neon credentials required; 169/169 passing):**
```sh
cd backend/krikbuzz-backend
./mvnw test
```

**Frontend (tests, ESLint, production build):**
```sh
cd frontend/frontend
npm test
npm run lint
npm run build
```

## AI Usage Log

### Runtime AI Features (Backend-Only)

| Feature | Primary Provider / Model | Fallback Provider / Model | Timeout / Guardrails | Failure Behavior |
| --- | --- | --- | --- | --- |
| **Fan Chat Moderation** | Gemini (`gemini-3.5-flash-lite`, `MINIMAL` thinking) | Groq (`openai/gpt-oss-safeguard-20b`) | `2s` connect, `3.5s` read, circuit breaker (`2` failures → `30s` cooldown) | Fail-closed (`503` if unavailable, `422` if abusive) |
| **Ball-by-Ball Commentary** | Gemini (`COMMENTARY_GEMINI_MODEL`) | Groq (`openai/gpt-oss-20b`) | Async & non-blocking, idempotent DB claim, `6s` timeout, `5s` min interval throttle | Live balls & scoreboard never wait for commentary |
| **Ask the Match** | Gemini (`gemini-3.5-flash-lite`, `MINIMAL` thinking) | Groq (`openai/gpt-oss-20b`) | `2s` connect, `4s` read, `5 Q / 60s` per FAN, grounded in persisted match facts | Returns `503` when both providers are unavailable |

### Engineering AI Usage
- AI coding assistance was used iteratively for codebase audits, targeted implementation drafts, test-matrix generation, performance benchmarking analysis, and documentation drafting, with all changes verified through automated tests, staging checks, and explicit human review gates.

## Known Limitations

1. **Single backend replica:** `DemoSimulatorService`, `BallWebSocketHub`, and in-memory rate limiters live inside one JVM. Horizontal scaling above 1 replica requires external coordination (e.g., Redis pub/sub and shared rate-limit state).
2. **Deferred trusted-proxy auth rate limiting:** `AuthRateLimiter` intentionally ignores arbitrary forwarded headers and keys on `HttpServletRequest.getRemoteAddr()`. Behind Railway's reverse proxy, clients share a single `20 / 60s` bucket per auth endpoint (`login` / `signup`). A full trusted-proxy design audit is complete and scheduled post-hackathon; backend security config is frozen for submission.
3. **Timestamp format boundary:** Persisted `LocalDateTime` columns use `Asia/Kolkata` (IST) wall-clock time to remain consistent with historical rows, while runtime `Instant` fields (JWTs, errors, telemetry) emit UTC (`Z`). Migration to `Instant` + PostgreSQL `timestamptz` is deferred to a separate future phase.
4. **Staging environment:** The live public demo currently runs against the Railway staging service and Neon staging branch (`V1` + `V2` validated). Production database cutover is intentionally held behind a separate maintenance approval gate.
5. **Public load test:** Re-running a multi-client `wss://` load test against the hosted Railway URL remains a post-submission validation item.
