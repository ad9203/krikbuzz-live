# Krikbuzz Live — System Architecture

This document describes the architecture, data model, real-time protocols, AI reliability controls, security model, deployment topology, and known trade-offs of **Krikbuzz Live** as submitted.

For setup instructions, live URLs, and the judge walkthrough, see [README.md](README.md).

---

## 1. System Overview

```text
                  ┌──────────────────────────────────────────┐
                  │        React 19 + Vite 8 SPA             │
                  │  Vercel (https://krikbuzz-live-k3jn...)  │
                  └──────────────┬───────────────┬───────────┘
                     HTTPS REST  │               │  WSS (/ws?matchId=demo&since=N)
                                 ▼               ▼
┌────────────────────────────────────────────────────────────────────────────┐
│         Spring Boot 4.2.1 (Java 21) — Railway (EXACTLY 1 REPLICA)          │
│                                                                            │
│  REST Controllers (Match, Ball, Prediction, Chat, Ask, Auth, Admin, Health)│
│  ├── SecurityConfig + JwtAuthenticationFilter (HS256 + live DB role check) │
│  ├── AuthRateLimiter (in-memory 20/60s per remoteAddr)                     │
│  ├── DemoSimulatorService (in-memory single-threaded T20 ball scheduler)   │
│  ├── BallWebSocketHub (in-memory fan-out, max 200 conns, bounded queues)   │
│  ├── AI Pipelines (Shared HttpClient + Per-Provider Circuit Breakers)      │
│  │     ├── Moderation (Gemini -> Groq, fail-closed 503 / 422)              │
│  │     ├── Commentary (async DB-claimed, Gemini -> Groq, 5s throttle)      │
│  │     └── Ask the Match (stateless fact-grounded Q&A, Gemini -> Groq)     │
│  └── Flyway (V1 baseline + V2 VOID status) + Hibernate validate-only       │
└───────────────────────────┬─────────────────────────────┬──────────────────┘
                            │ JDBC (TLS, HikariCP <= 8)   │ HTTPS (Backend-only)
                            ▼                             ▼
              ┌──────────────────────────┐   ┌───────────────────────────────┐
              │  Neon PostgreSQL 18.7    │   │  Google Gemini (primary)      │
              │  (Flyway-managed schema) │   │  Groq API (secondary fallback)│
              └──────────────────────────┘   └───────────────────────────────┘
```

---

## 2. Backend & Frontend Components

### Backend (`backend/krikbuzz-backend/src/main/java/krikbuzz_backend/`)
| Package | Responsibility |
| --- | --- |
| `controller` | `MatchController`, `BallController`, `PredictionController`, `ChatController`, `AskMatchController`, `AuthController`, `AdminUserController`, `HealthController` |
| `service` | Core domain logic (`BallService`, `PredictionService`, `ChatService`, `ChatRateLimiter`, `AskRateLimiter`, `AuthService`, `BallCommentaryService`, etc.) |
| `simulator` | `DemoSimulatorService` and `BallEventGenerator` (single-threaded T20 delivery loop, pause/resume/step, restart recovery) |
| `realtime` | `BallWebSocketHub` and `LiveBallWebSocketHandler` (atomic slot admission, bounded per-session queues, replay) |
| `security` | `JwtService`, `JwtAuthenticationFilter`, `AuthenticatedUser`, `AuthRateLimiter` |
| `ai` | `AiHttpClientConfig` (shared `HttpClient`, `2s` connect timeout) and `ProviderCircuitBreaker` |
| `moderation`, `commentary`, `ask` | Gemini primary + Groq fallback provider adapters and routing services |
| `config` | `SecurityConfig`, `GlobalExceptionHandler`, `PersistedTimestampConfig`, `WebSocketConfig`, `DataInitializer` |
| `entity` / `repository` | JPA entities and Spring Data repositories over PostgreSQL (H2 PG-mode in tests) |
| `dto` / `validation` | Request/response records and strict input validation (including email & strong password rules) |

### Frontend (`frontend/frontend/src/`)
- **State-based navigation (`activeView: "live" | "admin"`):** Single-page layout with Vercel rewrite (`/(.*)` → `/index.html`).
- **Live Match UI:** `ScoreboardCard`, `RunChaseTracker`, `RecentBallsStrip`, `BallFeed`, `ResultBanner`, `ConnectionBadge`, `LeaderboardCard`.
- **Interactive Panels:** `AuthBar`, `PredictionsPanel`, `FanChatPanel`, `AskMatchPanel`.
- **Admin Console:** `AdminDashboard` (visible only to `ADMIN`, 5-second visibility-scoped status polling, inline Stop confirmation, Step enabled only when paused).
- **Pure-Node unit tests:** `src/utils/*.test.js` and `src/services/*.test.js` (zero heavy test-runner dependencies).

---

## 3. Data Model & Flyway Schema Ownership

Flyway (`spring.flyway.enabled=true`, `baseline-on-migrate=false`) owns schema evolution; Hibernate runs strictly in **`ddl-auto=validate`** mode (`open-in-view=false`).

### Verified Tables (8 tables, 92 columns, 26 indexes, 9 FKs, 8 CHECKs)
| Table | Purpose |
| --- | --- |
| `matches` | Application-assigned match ID (`demo`), current cycle, innings, score, wickets, legal balls, target, status |
| `balls` | Sequenced deliveries with monotonic global `seq`, `cycle`, `innings`, `over_number`, batter/extra runs, wicket flag |
| `users` | Accounts with BCrypt password hashes, normalized unique `email`, `role` (`FAN` / `ADMIN`) |
| `role_change_audits` | Audit records for privileged role changes |
| `predictions` | Per-user over predictions (`cycle`, `innings`, `over_number`, bucket, `status`, points, actual runs/bucket) |
| `chat_messages` | Cycle-scoped moderated fan chat messages |
| `ball_commentary` | Async AI commentary rows keyed by `(match_id, seq)` with claim/status lease fields |
| `match_cycle_results` | Durable summary of every completed match cycle (winner, margin/tie, final sequence, completion time) |

### Migrations (`backend/krikbuzz-backend/src/main/resources/db/migration/`)
- **`V1__baseline_schema.sql`:** Exact baseline capturing all 8 existing Neon PostgreSQL 18.7 tables, identity columns, foreign keys, check constraints, and indexes (including `timestamp without time zone` IST convention).
- **`V2__allow_void_prediction_status.sql`:** Replaces `predictions_status_check` (failing loudly if absent) to permit `'PENDING'`, `'SETTLED'`, and `'VOID'`.

On the existing populated Neon staging database, Flyway was explicitly baselined at version `1` first, verified read-only, and then migrated forward with `V2`.

---

## 4. Real-Time WebSocket Delivery & Replay

- **Endpoint:** `/ws?matchId=demo&since=<lastSeq>` (frontend derives `wss://` automatically from `VITE_API_BASE_URL`).
- **Commit-safe ordering:** Events are published via `AFTER_COMMIT` hooks so connected clients never receive uncommitted state or race ahead of the database.
- **Gap-free, duplicate-free replay:** On connect/reconnect, the hub streams persisted deliveries with `seq > since` while buffering concurrent live events, deduplicating by monotonic global `seq`.
- **Connection & backpressure limits:**
  - Atomic global connection cap (`WS_MAX_CONNECTIONS=200`); excess connections are rejected with WebSocket close code **`1013` (Try Again Later)** without consuming a slot.
  - Per-session bounded outbound queue (`256` messages) and writer thread pool (`4` threads) isolate slow clients from fast viewers.
  - Replay snapshot exceptions clean up `activeSessions` and release the hub slot deterministically.
- **Cycle isolation on UI:** When `cycle_started` arrives, visible commentary resets to the active cycle and late events from older cycles are discarded while historical rows stay intact in PostgreSQL.

---

## 5. T20 Match Lifecycle & Predictions

- **Innings progression:** Each innings tracks legal deliveries, extras (wides/no-balls increment runs without advancing legal balls), wickets, and overs (`20` overs T20 default).
- **Termination rules:** Innings 1 ends at 20 overs or 10 wickets; innings 2 ends at 20 overs, 10 wickets, or when chasing runs exceed the target (tie / win-by-runs / win-by-wickets computed accurately and persisted in `match_cycle_results`).
- **Rollover hold:** After cycle completion, `DemoSimulatorService` holds for `5000 ms` (`SIMULATOR_CYCLE_TRANSITION_DELAY_MS`) before starting the next cycle, preserving global `seq` continuity across cycles and surviving restarts using persisted timestamps.
- **Prediction lifecycle:**
  - Authenticated `FAN` users submit predictions (`0-5`, `6-10`, `11+`) under transactional match locking.
  - Completed overs settle to `SETTLED` with earned points.
  - When an innings ends early (e.g., chase won or all out in over 18), unplayed future overs in that innings (`over_number > lastPlayedOver`) are atomically transitioned to **`VOID`** (`points = 0`, `actualRuns = null`, `actualBucket = null`) inside the same transaction before settling the final partially played over.
  - Leaderboard aggregates exclude `VOID` noise cleanly while preserving full personal prediction history.

---

## 6. AI Reliability & Safety

All AI provider calls run **exclusively on the backend** via shared Java `HttpClient` instances (`AiHttpClientConfig`) with explicit timeouts and per-provider circuit breakers (`ProviderCircuitBreaker`):

- **Connect timeout:** `2000 ms` (separate from per-request response timeouts).
- **Circuit breaker:** Opens after `2` consecutive provider-unavailability failures for a `30s` cooldown so requests route straight to the healthy fallback instead of stalling on a degraded provider.
- **Fan Chat Moderation:** Gemini (`gemini-3.5-flash-lite`, `MINIMAL` thinking, `3500 ms`) → Groq (`openai/gpt-oss-safeguard-20b`, `3500 ms`). **Fail-closed:** abusive messages return `422`; total outage returns `503` without broadcasting unmoderated text.
- **Ball-by-Ball Commentary:** Asynchronous executor with idempotent DB claiming (`status` + `claimed_at` stale lease recovery), Gemini → Groq (`openai/gpt-oss-20b`), `6000 ms` timeout, and `COMMENTARY_MIN_INTERVAL_MS=5000` throttle. Live ball persistence and WebSocket delivery never block on AI latency.
- **Ask the Match:** Stateless `FAN`-only Q&A grounded strictly in persisted match data, Gemini (`gemini-3.5-flash-lite`, `4000 ms`) → Groq (`openai/gpt-oss-20b`, `4000 ms`), limited to `5 Q / 60s` per user.

---

## 7. Security, Privacy & Data Handling

- **Authentication:** HS256 JWT (`>= 32`-byte secret) issued on `/api/auth/login` and `/api/auth/signup` (strong email/password validation; client-supplied roles ignored — always created as `FAN`).
- **Live authorization:** `JwtAuthenticationFilter` loads the live `User` row from PostgreSQL on every authenticated request, ensuring account deletions and role demotions take effect immediately. `/api/auth/me` constructs `UserResponse` directly from the authenticated principal (avoiding a duplicate DB query).
- **Endpoint guards:** Spring Security restricts `/api/admin/**`, `simulate`, and manual ball writes to `ADMIN`; predictions, chat `POST`, and Ask `POST` to `FAN`; public read endpoints and health probes remain open.
- **Rate limiting:**
  - `AuthRateLimiter`: rolling `20 / 60s` per endpoint (`login` / `signup`), bounded `10000` keys, currently keyed strictly on `request.getRemoteAddr()` (ignores arbitrary spoofed headers).
  - `ChatRateLimiter`: `5 / 10s` per authenticated `userId`.
  - `AskRateLimiter`: `5 / 60s` per authenticated `userId`.
- **Error & secret safety:** `server.error.include-stacktrace=never`, `include-message=never`, `include-exception=false`. No API keys, DB credentials, JWT secrets, or internal user IDs are exposed in frontend bundles, chat history, or error payloads.
- **Health probes:**
  - `GET /api/health` — zero-DB liveness check.
  - `GET /api/health/ready` — executes `SELECT 1` with a `2s` query timeout; returns `200` or `503` without revealing DB errors or hostnames.

---

## 8. API Endpoints & Access Control

**Authorization rules:**
- **Public:** No JWT required.
- **Authenticated (FAN & ADMIN):** Any valid JWT (`GET /api/auth/me`).
- **FAN only:** Enforced with `hasRole('FAN')`. Anonymous → `401`, `ADMIN` → `403`.
- **ADMIN only:** Enforced with `hasRole('ADMIN')`. Anonymous → `401`, `FAN` → `403`.
- Roles do **not** inherit — `ADMIN` cannot call `FAN`-only routes and vice versa.

### REST Endpoints (19 total)

| Domain | Method | Path | Access | Status | Notes / Rate Limits |
| --- | --- | --- | --- | --- | --- |
| **Health** | `GET` | `/api/health` | Public | `200` | Liveness probe (`{"status":"ok"}`), no DB dependency |
| **Health** | `GET` | `/api/health/ready` | Public | `200` / `503` | Readiness probe (`SELECT 1`, `2s` query timeout) |
| **Auth** | `POST` | `/api/auth/signup` | Public | `201` | Creates `FAN` account (ignores client `role`); `20 / 60s` per `remoteAddr` |
| **Auth** | `POST` | `/api/auth/login` | Public | `200` | Returns HS256 JWT + user; `20 / 60s` per `remoteAddr` |
| **Auth** | `GET` | `/api/auth/me` | **FAN & ADMIN** | `200` | Returns current authenticated user profile from JWT-loaded DB principal |
| **Matches** | `GET` | `/api/matches` | Public | `200` | Lists all matches and live scoreboard state |
| **Matches** | `GET` | `/api/matches/{matchId}/results?limit=20` | Public | `200` | Durable completed cycle results (default `limit=20`) |
| **Matches** | `POST` | `/api/matches/{matchId}/simulate` | **ADMIN** | `200` | Simulator control body `{"action":"status\|start\|stop\|step"}` (default `status`) |
| **Balls** | `GET` | `/api/matches/{matchId}/balls?since=0` | Public | `200` | Ball history after sequence `since` (default `0`) |
| **Balls** | `POST` | `/api/matches/{matchId}/balls` | **ADMIN** | `200` | Manually persists a delivery event (protected in `SecurityConfig`) |
| **Predictions** | `GET` | `/api/matches/{matchId}/leaderboard` | Public | `200` | Live ranked prediction leaderboard |
| **Predictions** | `POST` | `/api/matches/{matchId}/predictions` | **FAN** | `201` | Submits over prediction (`0-5`, `6-10`, `11+`) |
| **Predictions** | `GET` | `/api/matches/{matchId}/predictions/me` | **FAN** | `200` | Current fan's personal prediction history (`PENDING`, `SETTLED`, `VOID`) |
| **Fan Chat** | `GET` | `/api/matches/{matchId}/chat` | Public | `200` | Recent cycle-scoped chat messages (max 50, no internal user IDs) |
| **Fan Chat** | `POST` | `/api/matches/{matchId}/chat` | **FAN** | `201` | `5 msg / 10s` per user; AI moderated (`422` rejected, `503` fail-closed outage) |
| **Ask AI** | `POST` | `/api/matches/{matchId}/ask` | **FAN** | `200` | Stateless match Q&A grounded in persisted facts; `5 Q / 60s` per user; `503` on outage |
| **Admin Users** | `GET` | `/api/admin/users` | **ADMIN** | `200` | Lists all user accounts |
| **Admin Users** | `POST` | `/api/admin/users/{userId}/promote` | **ADMIN** | `200` | Promotes user to `ADMIN` (recorded in `role_change_audits`) |
| **Admin Users** | `POST` | `/api/admin/users/{userId}/demote` | **ADMIN** | `200` | Demotes user to `FAN` (recorded in `role_change_audits`) |

### WebSocket Endpoint (1 total)

| Protocol | Path | Access | Notes |
| --- | --- | --- | --- |
| `ws://` / `wss://` | `/ws?matchId={matchId}&since={seq}` | Public | Origin-restricted via `FRONTEND_ORIGIN`; gap-free replay after `since`; max `200` connections (excess rejected with close code `1013`) |

---

## 9. Deployment Topology

- **Backend (Railway):** Root `backend/krikbuzz-backend`, Java 21, `sh ./mvnw -B -DskipTests clean package`, `1` always-on replica, **TCP Proxy disabled**, graceful shutdown (`15s`), HikariCP `max-pool-size=8`.
- **Frontend (Vercel):** Root `frontend/frontend`, Vite static build (`dist/`), SPA fallback rewrite in `vercel.json`, `VITE_API_BASE_URL` pointing to the Railway `/api` base (automatically derives `wss://.../ws`).
- **Database (Neon PostgreSQL 18.7):** TLS-verified direct connection (`sslmode=verify-full` on staging) managed by Flyway `V1` + `V2`.
- **CORS & WebSocket Origin:** Locked to the exact Vercel origin via `FRONTEND_ORIGIN` (no trailing slash).

---

## 10. Architectural Trade-Offs & Deferred Items

| Trade-Off | Rationale | Future Evolution |
| --- | --- | --- |
| **Single-replica in-memory hub, simulator & rate limiters** | Eliminates Redis/Kafka operational overhead for a live hackathon demo with predictable latency | Extract simulator leadership, WS pub/sub, and rate limiters to Redis before horizontal scaling |
| **Trusted-proxy auth rate limiting deferred** | Backend security config is frozen after Phase 8.6.20 read-only audit; keeping `getRemoteAddr()` remains spoof-safe though clients behind Railway share one bucket | Implement app-level `ClientIpResolver` (right-to-left CIDR boundary, IPv6 `/64`, HMAC keys) post-hackathon |
| **IST (`Asia/Kolkata`) persisted `LocalDateTime` vs UTC `Instant`** | Preserves consistency with historical Neon `timestamp without time zone` rows via `PersistedTimestampConfig` | Planned migration to Java `Instant` + PostgreSQL `timestamptz` (`UTC`) with backup and provenance check |
| **Fail-closed AI chat moderation** | Guarantees unmoderated abusive messages never enter the public feed | Add optional operator-controlled fallback policy or queue only if UX requires |
| **Cross-region DB latency (local dev ↔ US-East Neon)** | Hosted Railway ↔ Neon sits much closer than local Windows testing | Benchmark hosted p95 REST and `wss://` latency post-submission |
