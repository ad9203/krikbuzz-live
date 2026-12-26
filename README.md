# Krikbuzz Live

Always-live, mobile-first cricket match centre with real-time WebSocket delivery replay, T20 match lifecycle tracking, over predictions, fan chat moderation, asynchronous AI ball-by-ball commentary, grounded Q&A, and an admin simulator console.

## Features
- **Live Scoreboard & T20 Match Lifecycle:** Real-time runs, wickets, overs, run rate, target chase tracker, innings transitions (20 overs / 10 wickets / target reached with extras), tie/win-margin calculation, durable cycle results, and automatic cycle rollover with a 5-second transition hold.
- **Reconnect-Safe WebSocket Feed:** `/ws?matchId=demo&since=N` streams sequenced ball events with gap-free, duplicate-free replay and per-connection ordered writes. Global `seq` continues monotonically across cycles.
- **Over Predictions & Leaderboard:** Authenticated `FAN` predictions (`0-5`, `6-10`, `11+`), atomic over locking, partial-over settlement on early innings end, `VOID` status for unplayed future overs, and live ranked leaderboard.
- **Moderated Fan Chat:** Cycle-scoped live chat with per-user rolling rate limiting (`5 / 10s`), backend-only Gemini primary → Groq fallback moderation (fail-closed `503` on outage, `422` on abusive messages), and public history (max 50 messages, no internal user IDs).
- **AI Ball-by-Ball Commentary:** Asynchronous, non-blocking commentary pipeline (`type: "commentary"`) with idempotent DB claiming, Gemini primary → Groq fallback, and cycle-aware UI reset.
- **Ask the Match:** Grounded `FAN`-only stateless Q&A over persisted match facts with rate limiting (`5 / 60s`).
- **Admin Dashboard:** State-based `ADMIN`-only simulator console (`status`, `start`, `stop` with inline confirmation, `step` when paused, 5-second visibility-scoped polling, immediate `401`/`403` handling).

## Technology Stack
- **Backend:** Java 21, Spring Boot 4.2.1, Spring Data JPA, Spring Security (HS256 JWT), WebSocket, Maven Wrapper 3.3.4
- **Frontend:** React 19, Vite 8, Axios, Lucide React
- **Database:** Neon PostgreSQL (H2 PostgreSQL-compatibility mode for isolated automated tests)
- **AI Providers:** Google Gemini Developer API (primary) + Groq API (secondary fallback), backend-only

## Architecture

```text
React + Vite (Vercel)
   │  HTTPS REST  (VITE_API_BASE_URL)
   │  WSS Live    (derived wss://.../ws)
   ▼
Spring Boot API & WebSocket Hub (Railway — exactly 1 instance)
   ├── DemoSimulatorService (in-memory single-threaded scheduler)
   ├── BallWebSocketHub (in-memory fan-out, max 200 concurrent connections)
   ├── Auth/Chat/Ask Rate Limiters (in-memory rolling windows)
   ├── AI Clients (Gemini primary -> Groq fallback)
   ▼
Neon PostgreSQL
```

> **Single-instance constraint:** The demo simulator, WebSocket hub, and in-memory rate limiters live inside one backend JVM. Run **exactly 1 replica** on Railway.

## Repository Structure

```text
krikbuzz-live/
├── backend/krikbuzz-backend/   # Railway root directory (Spring Boot + Maven)
├── frontend/frontend/          # Vercel root directory (React + Vite)
└── docs/                       # Audits, Flyway plan, Railway deployment reference
```

## Local Setup

### Backend (`localhost:8080`)
1. Copy `backend/krikbuzz-backend/.env.example` to your local environment / IDE run configuration (never commit real `.env` files).
2. Configure at least `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, and `JWT_SECRET` (minimum 32 bytes).
3. Start the server:
   ```powershell
   cd backend/krikbuzz-backend
   .\mvnw.cmd spring-boot:run
   ```
   On Linux/macOS:
   ```sh
   cd backend/krikbuzz-backend
   sh ./mvnw spring-boot:run
   ```

### Frontend (`localhost:5173`)
1. Copy `frontend/frontend/.env.example` to `frontend/frontend/.env` (optional locally; defaults to `http://localhost:8080/api`).
2. Install dependencies and start Vite:
   ```sh
   cd frontend/frontend
   npm ci
   npm run dev
   ```

## Environment Variables (Placeholders Only)
See full templates in [backend/krikbuzz-backend/.env.example](backend/krikbuzz-backend/.env.example) and [frontend/frontend/.env.example](frontend/frontend/.env.example).

- **Backend required:** `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, `JWT_SECRET`, `FRONTEND_ORIGIN`
- **Backend recommended/optional:** `PORT`, `ADMIN_EMAIL`, `ADMIN_PASSWORD`, `ADMIN_NAME`, `SIMULATOR_AUTO_START`, `SIMULATOR_INTERVAL_MS`, `SIMULATOR_CYCLE_TRANSITION_DELAY_MS`, `DB_POOL_MAX_SIZE`, `WS_MAX_CONNECTIONS`, `AUTH_RATE_LIMIT_*`
- **AI provider configuration (backend-only):** `GEMINI_API_KEY`, `GEMINI_MODEL`, `GROQ_API_KEY`, `GROQ_MODEL`, `MODERATION_FALLBACK_ENABLED`, `COMMENTARY_ENABLED`, `COMMENTARY_MIN_INTERVAL_MS=5000`, `ASK_ENABLED`
- **Frontend build-time:** `VITE_API_BASE_URL` (auto-derives `wss://.../ws`), optional `VITE_WS_BASE_URL`

> Never prefix backend secrets (`GEMINI_API_KEY`, `GROQ_API_KEY`, `JWT_SECRET`, `DB_*`, `ADMIN_*`) with `VITE_`. Never place admin credentials in documentation or client code.

## Running Automated Tests

**Backend (isolated H2 — no Neon credentials needed):**
```sh
cd backend/krikbuzz-backend
./mvnw test
```

**Frontend (tests, lint, production build):**
```sh
cd frontend/frontend
npm test
npm run lint
npm run build
```

## Deployment

Detailed settings live in [docs/railway-deployment.md](docs/railway-deployment.md).

### Railway (Backend — 1 Replica)
- **Root directory:** `backend/krikbuzz-backend`
- **Build command:** `sh ./mvnw -B -DskipTests clean package`
- **Start command:** `java -jar target/krikbuzz-backend-0.0.1-SNAPSHOT.jar` *(see timestamp convention notes in `docs/railway-deployment.md`)*
- **Healthcheck path:** `/api/health`
- **Replicas:** `1` (always-on; do not enable sleep or horizontal scaling)
- Set `SIMULATOR_AUTO_START=true`, `FRONTEND_ORIGIN=https://<your-vercel-app>.vercel.app`, and `COMMENTARY_MIN_INTERVAL_MS=5000`.

### Vercel (Frontend)
- **Root directory:** `frontend/frontend`
- **Framework preset:** `Vite`
- **Install command:** `npm ci`
- **Build command:** `npm run build`
- **Output directory:** `dist`
- Set `VITE_API_BASE_URL=https://<your-railway-service>.up.railway.app/api`.
- SPA rewrites are configured in `frontend/frontend/vercel.json`.

## Health & Readiness Endpoints
- `GET /api/health` — **Liveness probe** (`200 {"status":"ok"}`; zero DB dependency).
- `GET /api/health/ready` — **Readiness probe** (executes `SELECT 1` with a `2s` query timeout; returns `200 {"status":"ready"}` or `503 {"status":"unavailable"}` without exposing internal errors).

## Known Deployment Blockers
1. **Railway trusted-proxy IP verification:** Verify Railway's actual proxy subnet and forwarding header(s) on staging before configuring `server.forward-headers-strategy=native` + `server.tomcat.remoteip.internal-proxies`. Until configured, all visitors behind Railway's proxy share a single auth rate-limit bucket.
2. **One-time Neon Flyway baseline & PG 18.7 validation:** Flyway (`V1__baseline_schema.sql` + `V2__allow_void_prediction_status.sql`) is configured with `ddl-auto=validate` and `baseline-on-migrate=false`. Before deploying against the existing populated Neon database, rehearse a one-time baseline at version `1` + `V2` on a Neon staging branch (see [docs/flyway-migration-readiness.md](docs/flyway-migration-readiness.md)).
3. **Public load test:** Re-run the 50-client `wss://` latency test against the deployed Railway URL after launch.
