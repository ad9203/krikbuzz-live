# Phase 0 — Repository Audit & Implementation Baseline

Date: 2026-12-24
Workspace: `D:\krikbuzz-live`

## 1. Repository Layout & Git State

| Item | Observed State | Notes / Discrepancy vs Handoff |
| --- | --- | --- |
| Backend path | `backend/krikbuzz-backend/` | Nested one level deeper than `backend/` |
| Frontend path | `frontend/frontend/` | Nested one level deeper than `frontend/` |
| Docs path | `docs/` | Existed, was empty |
| Root `.gitignore` | **Added** | Covers secrets, logs, build artifacts, `node_modules/`, IDE metadata, and OS files |
| Git branch | `main` | Renamed from `master` |
| Git commits | Initial baseline commit created in Phase 0 | `docs: record implementation baseline and repository audit` |
| Git remote | `origin` = `https://github.com/ad9203/krikbuzz-live.git` | Configured; **not pushed yet** per user instruction |
| Secrets scan | **Clean** | No hardcoded passwords, API keys, JWT secrets, or DB URLs found in non-build files; `application.properties` uses `${DB_URL}`, `${DB_USERNAME}`, `${DB_PASSWORD}` |

Note on `.gitignore` coverage:
- `backend/krikbuzz-backend/.gitignore` ignores `target/`, `.classpath`, `.project`, `.settings/`, `.vscode/`, etc., but does **not** explicitly ignore `.env`, `application-local.properties`, or `application-secret.properties`.
- `frontend/frontend/.gitignore` ignores `node_modules/`, `dist/`, `.env`, `.env.*`, `application-local.properties`, `application-secret.properties`, etc.
- Recommendation before the initial commit: add a root `.gitignore` covering secrets (`.env`, `.env.*`, `!.env.example`, `application-local.properties`, `application-secret.properties`), build artifacts, `node_modules/`, IDE metadata, and OS files.

## 2. Backend Baseline (`backend/krikbuzz-backend`)

- **Framework**: Spring Boot `4.2.1` (Java `21`, Maven wrapper present).
  - *Compatibility note*: Spring Boot 4.x uses modular starters (e.g., `spring-boot-starter-webmvc`, `spring-boot-starter-data-jpa-test`), Spring Framework 7, and Jakarta EE 11. Any future dependency (JWT, OpenAPI, etc.) must be checked for Spring Boot 4 compatibility.
- **Base package**: `krikbuzz_backend` (matches handoff rule).
- **Dependencies already present**:
  - Runtime/compile: `spring-boot-starter-data-jpa`, `spring-boot-starter-security`, `spring-boot-starter-validation`, `spring-boot-starter-webmvc`, `spring-boot-starter-websocket`, `postgresql` (runtime), `lombok` (optional).
  - Test: `spring-boot-starter-data-jpa-test`, `spring-boot-starter-security-test`, `spring-boot-starter-validation-test`, `spring-boot-starter-webmvc-test`, `spring-boot-starter-websocket-test`.
- **Source files (16 main, 1 test)**:
  - `KrikbuzzBackendApplication.java`
  - `config/DataInitializer.java` — idempotent seed for match `"demo"` (India vs Australia, `LIVE`, innings 1, 0/0, 0 legal balls).
  - `config/SecurityConfig.java` — CORS for `http://localhost:5173`, CSRF disabled, permits `DispatcherType.ERROR`, `/api/health`, `/api/matches`, `/api/matches/**`; all other routes require authentication.
  - `controller/HealthController.java` — `GET /api/health` -> `{"status":"ok"}`.
  - `controller/MatchController.java` — `GET /api/matches` -> `List<MatchResponse>`.
  - `controller/BallController.java` — `GET /api/matches/{matchId}/balls?since=0`, `POST /api/matches/{matchId}/balls`.
  - `dto/`: `MatchResponse`, `BallResponse`, `BallHistoryResponse`, `CreateBallRequest`.
  - `entity/Match.java` — `matches` table (`id`, `team_a`, `team_b`, `status`, `current_innings`, `total_runs`, `wickets`, `legal_balls`, `created_at`).
  - `entity/Ball.java` — `balls` table (`id`, `match_id`, `seq`, `innings`, `over_number`, `batter_runs`, `extra_runs`, `total_runs`, `wicket`, `legal_delivery`, `extra_type`, `commentary`, `created_at`) with unique constraint `uk_match_seq` on `(match_id, seq)`.
  - `repository/MatchRepository.java` — includes `findByIdForUpdate` (`PESSIMISTIC_WRITE`).
  - `repository/BallRepository.java` — `findByMatchIdOrderBySeqAsc`, `findByMatchIdAndSeqGreaterThanOrderBySeqAsc`, `findTopByMatchIdOrderBySeqDesc`.
  - `service/MatchService.java`, `service/BallService.java`.
  - `src/test/java/krikbuzz_backend/KrikbuzzBackendApplicationTests.java` — single `contextLoads()` test.
- **Configuration** (`src/main/resources/application.properties`):
  - `server.port=8080`
  - `spring.datasource.url=${DB_URL}`
  - `spring.datasource.username=${DB_USERNAME}`
  - `spring.datasource.password=${DB_PASSWORD}`
  - `spring.jpa.hibernate.ddl-auto=update`
  - `spring.jpa.show-sql=true`
  - `spring.jpa.open-in-view=false`

### Backend Discrepancies & Issues Identified

1. **Scoreboard not updated on ball creation (Phase 1 priority)**: `BallService.createBall` locks `Match` via `findByIdForUpdate`, computes `nextSeq` and `totalRuns`, saves `Ball`, and returns `BallResponse` — it never updates `Match.totalRuns`, `Match.wickets`, `Match.legalBalls`, or `Match.currentInnings`.
2. **No FK mapping in `Ball` entity**: `Ball.matchId` is a plain `String`, not a `@ManyToOne` foreign key reference. Actual PostgreSQL FK state in Neon is **unverified** in this environment (DB env vars unset).
3. **Cricket scoring validation incomplete**:
   - `totalRuns` is calculated solely as `batterRuns + extraRuns`.
   - `extraType` is neither validated nor coupled to `legalDelivery` / `extraRuns` / `batterRuns` rules (wides, no-balls, byes, leg-byes).
   - No guard against `wickets > 10`, invalid innings transition, or inconsistent `overNumber`.
   - `CreateBallRequest` has no Bean Validation annotations (`@Valid`, `@NotNull`, `@Min`, etc.).
4. **No run rate / overs fields on `MatchResponse`**: `MatchResponse` returns raw `legalBalls` (and no `overs` / `runRate`). Note: preserve all existing fields when evolving DTOs.
5. **Security posture (expected until Phase 2)**: `POST /api/matches/{matchId}/balls` is currently `permitAll()` under `/api/matches/**`, and sessions are not yet stateless JWT.
6. **Hygiene**: `BallService.getBallsAfter` contains a debug `System.out.println` and commented-out code; no `@RestControllerAdvice` error handler exists; `ddl-auto=update` is used without versioned migrations (Flyway/Liquibase).
7. **No test datasource / profile**: `KrikbuzzBackendApplicationTests` boots the full context against `${DB_URL}` and fails when env vars are unset.

## 3. Frontend Baseline (`frontend/frontend`)

- **Stack**: React `19.3.1`, Vite `8.4.5`, ESLint `10.17.0`, Axios `1.22.0`, `lucide-react` `1.94.0` (unused), `react-router-dom` `7.18.8` (unused).
- **Files**:
  - `src/services/api.js` — Axios client hardcoded to `http://localhost:8080/api`.
  - `src/services/matchService.js` — `getAllMatches()` calling `GET /matches`.
  - `src/App.jsx` — match list with loading, error, empty states, score (`totalRuns/wickets`), innings, and computed overs (`Math.floor(legalBalls / 6).{legalBalls % 6}`).
  - `src/App.css` — dark-themed card layout.
  - `index.html` — default title `"frontend"`, references `/favicon.svg` (file missing; `public/` is empty).
  - `README.md` — default Vite template.
  - No frontend test runner configured.

## 4. Environment, Build & Test Results

| Check | Command / Scope | Result |
| --- | --- | --- |
| Node / npm | `node -v; npm -v` | `v24.20.0` / `11.19.0` |
| Java | `C:\Program Files\Java\jdk-21.0.11\bin\java.exe -version` | `21.0.11 LTS` (note: Oracle `javapath\java.exe` hung in sandbox; setting `JAVA_HOME` worked) |
| Env vars (`Process`/`User`/`Machine`) | `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, `JWT_SECRET`, `AI_PROVIDER`, `AI_API_KEY`, `FRONTEND_ORIGIN`, `JAVA_HOME` | **All UNSET** |
| Frontend lint | `npm --prefix frontend/frontend run lint` | **PASS** (exit 0) |
| Frontend build | `npm --prefix frontend/frontend run build` | **PASS** (exit 0, 78 modules, 434 ms) |
| Backend compile | `.\mvnw.cmd -o -Daether.syncContext.named.factory=noop test-compile` (with `JAVA_HOME` set) | **PASS** (exit 0, 16 main + 1 test file, 5.301 s) |
| Backend test | `.\mvnw.cmd -o -Daether.syncContext.named.factory=noop test` | **FAIL** — `Tests run: 1, Failures: 0, Errors: 1, Skipped: 0`. `contextLoads` threw `IllegalArgumentException: 'url' must start with "jdbc"` because `DB_URL` is unset. |
| Live backend probe | `GET http://localhost:8080/api/health` | **PASS** (`200`, `{"status":"ok"}`) |
| Live frontend probe | `GET http://localhost:5173/` | **PASS** (dependencies verified installed; `VITE v8.4.5 ready in 180 ms`, HTTP `200`, stopped cleanly after check) |
| Live API & Neon verification | REST checks against running backend | **PASS (read-only & error paths)** — see Section 4.1 below. Mutating valid `POST /api/matches/demo/balls` intentionally skipped to preserve baseline `seq 1–4`. DB FK constraint still unverified via SQL. |

Note: Maven required `-o -Daether.syncContext.named.factory=noop` in this sandbox because `.m2/repository/.locks` was not writable for `FileLockNamedLockFactory`.

### 4.1 Live Endpoint Verification Results (2026-12-24)

| Test | Request | Expected | Actual | Result |
| --- | --- | --- | --- | --- |
| Health check | `GET /api/health` | `200`, `{"status":"ok"}` | `200`, `{"status":"ok"}` | **PASS** |
| Match list + CORS | `GET /api/matches` (`Origin: http://localhost:5173`) | `200`, `demo` match, CORS header | `200`, `Access-Control-Allow-Origin: http://localhost:5173`, `demo` match (`totalRuns:0, wickets:0, legalBalls:0`) | **PASS** |
| Ball history (`since=0`) | `GET /api/matches/demo/balls?since=0` | `200`, ascending `seq` | `200`, 4 balls (`seq` 1, 2, 3, 4; runs `1, 4, 0, 2`) | **PASS** |
| Ball history (default `since`) | `GET /api/matches/demo/balls` | `200`, same as `since=0` | `200`, 4 balls (`seq` 1–4) | **PASS** |
| Incremental replay (`since=3`) | `GET /api/matches/demo/balls?since=3` | `200`, only `seq > 3` | `200`, `[seq=4]` | **PASS** |
| Catch-up empty (`since=4`) | `GET /api/matches/demo/balls?since=4` | `200`, empty array | `200`, `{"balls":[]}` | **PASS** |
| Unknown match | `GET /api/matches/unknown-phase0-check/balls?since=0` | `404` | `404 Not Found` | **PASS** |
| Negative `since` | `GET /api/matches/demo/balls?since=-1` | `400` | `400 Bad Request` | **PASS** |
| POST unknown match | `POST /api/matches/unknown-phase0-check/balls` | `404` | `404 Not Found` | **PASS** |
| POST invalid payload | `POST /api/matches/demo/balls` (`batterRuns: -1`) | `400` | `400 Bad Request` | **PASS** |
| POST valid ball | `POST /api/matches/demo/balls` | `200`, `seq=5` | **SKIPPED** (no DELETE endpoint; avoided mutating baseline `seq 1–4` without approval) | **SKIPPED** |
| Live frontend dev server | `GET http://localhost:5173/` | `200` | `200` (`VITE v8.4.5 ready in 180 ms`, stopped cleanly after check) | **PASS** |
| Data consistency check | Sum of `demo` balls vs `matches` row | `7/0` in `0.4` overs | `balls` sum = **7 runs, 0 wickets, 4 legal balls**; `matches` row = **0 runs, 0 wickets, 0 legal balls** | **MISMATCH (expected pre-Phase 1)** |

## 5. Missing Dependencies (Upcoming Phases)

| Phase | Dependency / Tooling Needed | Status |
| --- | --- | --- |
| Phase 1 | Test DB (`com.h2database:h2` test scope, or Testcontainers PostgreSQL) | Missing |
| Phase 1 (optional) | Flyway (`flyway-core`, `flyway-database-postgresql`) if replacing `ddl-auto=update` | Not added (decision needed) |
| Phase 2 | JWT support compatible with Spring Boot `4.2.1` (e.g., `jjwt` or `spring-boot-starter-oauth2-resource-server`) | Missing |
| Phase 4 | WebSocket load-test harness (50 concurrent clients + p50/p95/max latency measurement) | Missing |
| Phase 5 | Frontend test tooling (e.g., `vitest`, `@testing-library/react`) — optional/recommended | Missing |
| Phase 8 | AI HTTP client (built-in Java `HttpClient` or Spring `RestClient`; no extra SDK strictly required) | Ready |

Already installed (no action needed): `spring-boot-starter-websocket`, `spring-boot-starter-security`, `spring-boot-starter-validation`, `axios`, `react-router-dom`, `lucide-react`.

## 6. Phase 0 Gate Status

- [x] Repository structure and all existing source files audited
- [x] Git state inspected (`master`, 0 commits, no remote)
- [x] Secret scan clean (no credentials in workspace files)
- [x] Frontend lint & build pass
- [x] Backend compiles cleanly under Java 21
- [ ] Backend test suite passes (`contextLoads` fails without `DB_URL`)
- [x] Live backend endpoints (`/api/health`, `/api/matches`, `/api/matches/demo/balls?since=...`, error paths for `GET`/`POST`) and Neon `demo` data verified (preserving `seq 1–4`)
- [x] Frontend dependencies installed and Vite dev server verified starting on `http://localhost:5173/` (HTTP `200`)
- [x] Root `.gitignore` added, `master` renamed to `main`, remote `origin` configured (not pushed)
- [x] Initial baseline commit: `docs: record implementation baseline and repository audit`

**Phase 0 closed.** Approved Phase 1 decisions: H2 (PostgreSQL mode) for automated tests (no Docker/Testcontainers); Flyway migrations only after auditing Neon schema (`ddl-auto=validate` only after migrations verified); additive `overs` and `runRate` fields on `MatchResponse`.

## 7. Exact Plan for Phase 1 — Data Model Hardening & Scoreboard Correctness

*(Do not execute until Phase 0 blockers/decisions are confirmed.)*

1. **Test infrastructure setup**:
   - Add a dedicated `test` profile (`src/test/resources/application-test.properties`) and test DB dependency (recommended: `com.h2database:h2` in PostgreSQL compatibility mode for fast unit/integration tests; optional Testcontainers PostgreSQL if Docker is available).
   - Ensure `KrikbuzzBackendApplicationTests.contextLoads` passes reliably without hitting Neon.
2. **Scoring & delivery rules domain model**:
   - Introduce an `ExtraType` enum (or strictly validated values: `NONE`, `WIDE`, `NO_BALL`, `BYE`, `LEG_BYE`).
   - Enforce cricket delivery rules in a pure, testable domain/scoring helper (or inside `BallService`):
     - `WIDE`: `legalDelivery=false`, `batterRuns=0`, `extraRuns>=1` (1+ runs added to team total, does not increment legal balls).
     - `NO_BALL`: `legalDelivery=false`, `extraRuns>=1` (penalty + any batter/extra runs added to team total, does not increment legal balls; validate wicket rules on no-balls if enforced, e.g., run-out/stumping edge case documented).
     - `BYE` / `LEG_BYE`: `legalDelivery=true`, `batterRuns=0`, `extraRuns>=1` (runs added to team total, increments legal balls).
     - Normal delivery (`NONE`/null): `legalDelivery=true`, `extraRuns=0`, `batterRuns>=0`.
   - Compute `totalRuns = batterRuns + extraRuns` authoritatively on the backend.
   - Define consistent wicket capping/validation (e.g., reject further deliveries if innings already has 10 wickets unless innings advances) and clarify `overNumber` derivation/validation (0-indexed vs 1-indexed over matching `legalBalls / 6`).
   - Preserve `seq` allocation (`latestSeq + 1`) for **every** recorded delivery, including wides and no-balls.
3. **Atomic match summary update**:
   - Inside the single `@Transactional` `BallService.createBall` method (while holding `findByIdForUpdate` pessimistic lock):
     - Allocate `nextSeq` and persist `Ball`.
     - Update `Match.totalRuns`, `Match.wickets`, `Match.legalBalls`, and `Match.currentInnings` atomically.
     - Verify rollback restores neither the ball nor the updated match summary on failure.
   - Add derived read-only scoreboard helpers (`overs` formatted as `X.Y`, `runRate` = `totalRuns * 6.0 / legalBalls` rounded consistently, `0.0` when `legalBalls == 0`). Add them to `MatchResponse` only as **additive** fields so existing field names/types stay unchanged.
4. **Schema hardening & hygiene**:
   - Confirm Neon `balls` table FK constraint to `matches(id)`; add FK constraint (`@ManyToOne` or DDL constraint) and appropriate index(es) — keep `uk_match_seq (match_id, seq)` intact.
   - Add Bean Validation annotations on `CreateBallRequest` + `@Valid` on `BallController.createBall`.
   - Add minimal `@RestControllerAdvice` for clean 400/404/409 responses (preserving existing status codes).
   - Remove debug `System.out.println` and commented-out code in `BallService.getBallsAfter`.
5. **Phase 1 automated tests**:
   - Unit tests: legal delivery, wide, no-ball, bye, leg-bye, wicket, boundary, overs calculation (`0.0` -> `0.5` -> `1.0`), run rate (including `0` legal balls), invalid payloads.
   - Repository tests: ordered `seq > since` replay, latest `seq` lookup, unique `(match_id, seq)` constraint violation.
   - Integration tests: atomic ball insert + match summary update, transaction rollback when save/update fails, concurrent `createBall` calls on the same match produce strictly sequential unique `seq` values and exact aggregate totals.
6. **Phase 1 verification & Git**:
   - Re-verify `GET /api/health`, `GET /api/matches`, `GET /api/matches/demo/balls?since=...`, and `POST /api/matches/demo/balls` (confirming `matches` summary updates in sync with `balls`).
   - Run frontend `lint` + `build` and confirm React match list still renders updated scores/overs.
   - Commit on branch `feature/phase-1-scoreboard-consistency` with: `feat(match): keep scoreboard state consistent with persisted ball events`.
