# Krikbuzz Live — Production Cutover Runbook (Phase 8.6.5 / 8.6.5.1)

> **Status:** Planning & preflight audit only. **No Neon connection, SQL execution, migration, backup, branch creation, Railway deployment, or Vercel deployment has been performed.** Every write action below requires explicit operator approval at the gates listed in Section 10.

---

## 1. Current Verified Baseline

| Item | Verified State | Evidence / Notes |
| --- | --- | --- |
| Git branch | `feature/phase-8-4-2-match-lifecycle` | Verified pre-runbook (`main` untouched at `b05b62317100736d17a2391a1162d1490228db7f`) |
| Git HEAD | `7f74a719f82835b29193300807e6305546f4d549` | `fix(time): make persisted timestamps timezone deterministic` |
| Uncommitted work | Phase 8.6.4.2 Flyway implementation + verification docs | **Must be committed & pushed (with separate approval) before Railway/Vercel can deploy them** |
| Backend tests | `156/156` passed + JAR packaged (`BUILD SUCCESS`) | Phase 8.6.4.2 offline suite (H2 `create-drop` + Flyway `V1`/`V2` tests) |
| Frontend checks | `38/38` tests, ESLint exit `0`, Vite build `1.32 s` | Phase 8.6.4.2 |
| Local PG `18.7` rehearsal | `ALL_REHEARSAL_CHECKS_PASSED` + `FULL_CATALOG_PARITY_PASS` | Phases 8.6.4.3.1 & 8.6.4.3.2 on `127.0.0.1:5432` (`colDiffs=0`, `unexpectedConDiffs=0`, Hibernate `ddl-auto=validate` passed) |
| Flyway dependencies | `spring-boot-starter-flyway:4.2.1`, `flyway-database-postgresql:12.11.0`, `flyway-core:12.11.0` | Spring Boot `4.2.1` BOM-managed |
| `V1__baseline_schema.sql` | Exact original Neon schema (`8` tables, `92` cols, `8` PK, `5` UNIQUE incl. `uk_users_email`, `9` FK `NO ACTION`, `8` CHECK, `26` indexes, `7` `IDENTITY`) | Preserves `timestamp without time zone` (IST) and legacy `predictions_status_check` (`PENDING`, `SETTLED` only; **no `VOID`**) |
| `V2__allow_void_prediction_status.sql` | Drops `predictions_status_check` (no `IF EXISTS`) and re-adds it allowing `PENDING`, `SETTLED`, `VOID` | Zero DML; fails loudly if constraint missing |
| `application.properties` | `spring.flyway.enabled=true`, `spring.flyway.baseline-on-migrate=false`, `spring.flyway.locations=classpath:db/migration`, `spring.jpa.hibernate.ddl-auto=validate` | Fails fast against an unbaselined existing DB; never auto-baselines Neon |
| `application-test.properties` | `spring.flyway.enabled=false`, `spring.jpa.hibernate.ddl-auto=create-drop` | Keeps normal H2 tests isolated |
| Frontend API / WS URL | `VITE_API_BASE_URL` → auto-derives `WS_BASE_URL` (`https:` → `wss:`, `/api` → `/ws`) | Verified in [api.js](../frontend/frontend/src/services/api.js#L6-L21) |

### Fresh DB vs Existing DB Behavior
- **Fresh empty database:** `baseline-on-migrate=false` → Flyway executes `V1__baseline_schema.sql` then `V2__allow_void_prediction_status.sql`, then Hibernate runs `ddl-auto=validate`.
- **Existing populated Neon database:** **STOP if started directly without baselining first.** Because `baseline-on-migrate=false` and `flyway_schema_history` does not yet exist on Neon, Spring Boot will **refuse to run migrations automatically** (preventing `V1` from attempting to recreate existing tables). Execute the explicit separated baseline and `V2` procedures in Sections 4–5 first.

---

## 2. Neon Backup & Recovery Checklist (Manual Verification Required)

> **Unverified assumption:** Backup/PITR settings and branch quotas are **not** visible from this repository. Do **not** assume backups or PITR are enabled until verified directly in the Neon Console.

- [ ] **Current plan & PITR / history retention:** Confirm in Neon Console → Project Settings → Storage / History whether point-in-time recovery (PITR) is enabled and note the exact retention window (e.g., 24h / 7d / 30d).
- [ ] **Neon branch quota:** Confirm the project can create at least one temporary **staging branch** forked from the production branch.
- [ ] **Verify recovery point before cutover:** Record the exact production **branch name**, **database name**, **UTC timestamp**, and (if available) **LSN / restore point** right before pausing writes.
- [ ] **Confirm staging branch testability:** Create a staging branch from production (only after Gate G2 approval) and confirm you can inspect its tables read-only and rehearse the separated baseline + `V2` procedure without touching production.
- [ ] **Recovery procedure if `V2` fails:**
  - `V2` consists of two transactional DDL statements (`DROP CONSTRAINT` + `ADD CONSTRAINT`) inside PostgreSQL's transaction boundary — if it fails, PostgreSQL rolls back `V2` automatically leaving the original `predictions_status_check` intact.
  - Still verify `pg_constraint` for `predictions_status_check` and `flyway_schema_history` before retrying.
- [ ] **Data-loss implication of branch/PITR restore:** Restoring production to an earlier timestamp or branch **discards every write committed after that recovery point** (balls, results, chat messages, predictions, user signups). Therefore, **stop any local Eclipse simulator and keep `SIMULATOR_AUTO_START=false` during the cutover window** so zero writes occur between snapshot and verification.

---

## 3. Neon Pre-Migration Checks (Read-Only)

Run these read-only checks against the **target Neon database** immediately before cutover (confirming no schema drift since the Phase 8.6.4.1 audit):

| Step | Action | Mode | Evidence Required | Stop Condition |
| --- | --- | --- | --- | --- |
| 3.1 | Confirm target Neon project, branch, database name, and `version()` | Read-only | Matches intended production DB, `PostgreSQL 18.7`, schema `public` | Wrong project, branch, DB name, or unexpected PG version |
| 3.2 | Re-run Sections B, C, D, E, F of [flyway-schema-verification.sql](flyway-schema-verification.sql) | Read-only | `8` tables, `92` cols, `8` PK, `5` UNIQUE (incl. `uk_users_email`), `9` FK (`NO ACTION`), `8` CHECK (`predictions_status_check` missing `VOID`), `26` indexes, `7` `IDENTITY` cols | **Any** difference from Phase 8.6.4.1 audit |
| 3.3 | Check whether `public.flyway_schema_history` already exists (`to_regclass('public.flyway_schema_history')`) | Read-only | Returns **`NULL`** (no existing Flyway history) | Non-null result (inspect existing history; **do not** drop it) |
| 3.4 | Re-run Sections G & H of [flyway-schema-verification.sql](flyway-schema-verification.sql) | Read-only | Row counts recorded as pre-cutover snapshot; `0` FK orphans; `0` invalid cycle/innings/enum rows; scoreboard reconciled | Any orphan FK rows, invalid prediction statuses, or unreconciled match summary |
| 3.5 | Confirm local Eclipse backend / simulator is **stopped** and no writers are active (`pg_stat_activity` count for app user) | Read-only | Zero active simulator/writer sessions | Active writers still inserting rows |

---

## 4. Existing Neon Database Baseline Procedure (Staging Branch First, Then Production)

> **Never execute these steps without explicit Gate G2/G3 approval.** Rehearse steps 4.1–5.2 on a **Neon staging branch first** before repeating on production. **Do not start the normal Spring Boot application to perform the baseline.** Use a dedicated Flyway `baseline` operation that stops immediately after creating the baseline entry.

### Mandatory Separated Sequence
- **A.** Explicit Flyway **`baseline`** at version `1` (dedicated operation only — never enable `baseline-on-migrate=true` during application startup).
- **B.** **Stop.** Do not chain or auto-trigger `migrate`.
- **C.** Read-only verification confirming **exactly one** successful `BASELINE` entry in `public.flyway_schema_history`.
- **D.** **Separate explicit approval** before executing `V2`.
- **E.** Execute Flyway **`migrate`** (`V2` only, with `baseline-on-migrate=false`).
- **F.** Read-only verification confirming successful `V2` in `public.flyway_schema_history`.

| Step | Action | Mode | Evidence Required | Stop Condition |
| --- | --- | --- | --- | --- |
| 4.1 | Record pre-migration recovery point (branch timestamp/LSN) and confirm staging branch exists | Neon Console (metadata/branch) | Recovery timestamp + staging branch ID recorded | Backup/PITR unverified or branch creation fails |
| 4.2 | **(A → B)** Execute a **dedicated** Flyway `baseline` operation explicitly at version `1` (standalone Flyway CLI or isolated one-shot Java call invoking `Flyway.baseline()` only), then **stop** | **Writes** (`CREATE TABLE flyway_schema_history` + `1` row) | Logs show `Successfully baselined schema with version: 1`; **neither `V1__baseline_schema.sql` nor `V2` executed** | Any error, timeout, or unexpected SQL/migration executed |
| 4.3 | **(C)** Query `SELECT installed_rank, version, description, type, script, success FROM public.flyway_schema_history ORDER BY installed_rank;` | Read-only | Exactly `1` row: `rank=1`, `version='1'`, `type='BASELINE'`, `script='<< Flyway Baseline >>'`, `success=true` | Missing row, extra rows, `success=false`, or `type='SQL'` |
| 4.4 | Confirm all 8 tables, row counts, and `predictions_status_check` are untouched | Read-only | Row counts match Step 3.4 exactly; `predictions_status_check` still allows only `PENDING`, `SETTLED` | Any table/row/constraint changed unexpectedly |

---

## 5. `V2` Execution Procedure *(Step D → E → F — Separate Approval Required)*

| Step | Action | Mode | Evidence Required | Stop Condition |
| --- | --- | --- | --- | --- |
| 5.1 | **(D → E)** Only after Step 4.3 passes and separate approval is granted, run Flyway **`migrate`** (`V2__allow_void_prediction_status.sql` only) with `baseline-on-migrate=false` | **Writes** (`ALTER TABLE predictions` + `1` history row) | Logs show `Current version of schema "public": 1`, `Migrating schema "public" to version "2 - allow void prediction status"`, `Successfully applied 1 migration` | More than `1` migration runs, constraint not found, or lock timeout |
| 5.2 | **(F)** Query `public.flyway_schema_history` | Read-only | `2` rows: `rank=1` `BASELINE` `v1` (`success=true`), `rank=2` `SQL` `V2__allow_void_prediction_status.sql` (`success=true`) | Any failed row (`success=false`) or checksum anomaly |

---

## 6. Post-Migration Verification

| Step | Action | Mode | Evidence Required | Stop Condition |
| --- | --- | --- | --- | --- |
| 6.1 | Inspect `pg_constraint` for `predictions_status_check` | Read-only | `CHECK (((status)::text = ANY ((ARRAY['PENDING'::character varying, 'SETTLED'::character varying, 'VOID'::character varying])::text[])))`, `convalidated=true` | Missing `'VOID'` or `convalidated=false` |
| 6.2 | Verify full catalog parity (Sections B, C, D, E) | Read-only | `8` tables, `92` cols, `8` PK, `5` UNIQUE (incl. `uk_users_email`), `9` FK, `8` CHECK, `26` indexes, `7` `IDENTITY` cols; zero unexpected diffs vs Step 3.2 | Any missing/altered index, FK, CHECK, or timestamp column type |
| 6.3 | Verify exact row counts & sample IST timestamps | Read-only | Every table count matches Step 3.4; `matches.created_at` / `balls.created_at` unchanged (`timestamp without time zone`) | Row count drift or timestamp shift |
| 6.4 | Verify `pg_sequences.last_value` for all 7 sequences | Read-only | Every `last_value` equals Step 3.2 (never reset) | Any sequence reset or regression |
| 6.5 | On **staging branch only**, test `VOID` insert inside a rolled-back transaction (confirm `VOID` accepted and `'CANCELLED'` rejected). **Note:** PostgreSQL sequence/identity increments are **not rolled back** with a transaction — a rolled-back `VOID` insert (and any rejected insert that evaluates the identity default) can consume an identity value on staging. This is normal, acceptable staging behavior and must **not** be mistaken for data corruption. | Rolled-back test TX on staging only | `VOID` succeeds; invalid value raises `23514` check violation | Either check fails |
| 6.6 | Start backend against **staging branch first** (then production after Gate G4) with `ddl-auto=validate` and `baseline-on-migrate=false` | Application boot | Hibernate logs `Initialized JPA EntityManagerFactory` with zero schema-validation errors; `GET /api/health` → `200 {"status":"ok"}`; `GET /api/health/ready` → `200 {"status":"ready"}` | Any Flyway/Hibernate validation error or `503` readiness |

---

## 7. Railway Deployment Preflight Checklist (Backend)

### Service Settings
- **Root Directory:** `backend/krikbuzz-backend`
- **Build Command:** `sh ./mvnw -B -DskipTests clean package` *(note: `mvnw` mode is `100755`)*
- **Start Command:** `java -jar target/krikbuzz-backend-0.0.1-SNAPSHOT.jar` *(Java `21`; do **not** add `-Duser.timezone=UTC` expecting it to convert historical IST timestamps)*
- **Healthcheck Path:** `/api/health` *(liveness, no DB dependency)*; manual post-deploy probe: `/api/health/ready` (`2s` DB timeout)
- **Replicas:** **EXACTLY `1`** (always-on, sleep disabled) — `DemoSimulatorService`, `BallWebSocketHub`, and all 3 rate limiters hold in-memory state.

### Environment Variables Inventory (Placeholders Only)
| Variable | Value / Default | Secret? | Notes |
| --- | --- | --- | --- |
| `PORT` | *(Railway-injected)* | No | Bound via `server.port=${PORT:8080}` |
| `DB_URL` | `jdbc:postgresql://<NEON_HOST>/<DB>?sslmode=require` | **Yes** | Target production Neon DB (**only after** baseline + `V2`) |
| `DB_USERNAME` | `<NEON_USER>` | **Yes** | |
| `DB_PASSWORD` | `<NEON_PASSWORD>` | **Yes** | |
| `DB_POOL_MAX_SIZE` | `8` | No | Conservative HikariCP cap for 1 replica |
| `DB_POOL_MIN_IDLE` | `1` | No | Default |
| `DB_POOL_CONNECTION_TIMEOUT_MS` | `10000` | No | Default |
| `DB_POOL_MAX_LIFETIME_MS` | `1800000` | No | Default (30 min) |
| `SHUTDOWN_TIMEOUT` | `15s` | No | Graceful HTTP + simulator shutdown |
| `JWT_SECRET` | `<RANDOM_64_BYTE_SECRET>` | **Yes** | Minimum 32 bytes; rotating invalidates active JWTs |
| `JWT_EXPIRATION_MS` | `86400000` | No | 24 hours |
| `ADMIN_EMAIL` / `ADMIN_PASSWORD` / `ADMIN_NAME` | `<OPERATOR_ADMIN_*>` | **Yes** | Idempotent bootstrap (only creates if missing) |
| `FRONTEND_ORIGIN` | `https://<VERCEL_DOMAIN>` | No | Exact origin, **no trailing slash** (CORS + WS) |
| `SIMULATOR_ENABLED` | `true` | No | Master switch |
| `SIMULATOR_AUTO_START` | `false` during cutover → **`true`** after Step 6.6 | No | Prevents writes before post-migration verification |
| `SIMULATOR_INTERVAL_MS` | `2500` | No | Keeps cadence `< 3s` |
| `SIMULATOR_CYCLE_TRANSITION_DELAY_MS` | `5000` | No | Result banner hold |
| `SIMULATOR_OVERS_PER_INNINGS` | `20` | No | T20 length |
| `TZ` | *(leave unset)* | No | Persisted `LocalDateTime` explicitly uses `Asia/Kolkata` via `PersistedTimestampConfig` |
| `WS_MAX_CONNECTIONS` | `200` | No | Excess rejected with close code `1013` |
| `AUTH_RATE_LIMIT_MAX` / `_WINDOW_SECONDS` / `_MAX_KEYS` | `20` / `60` / `10000` | No | See proxy blocker below |
| `GEMINI_API_KEY` / `GEMINI_MODEL` | `<GEMINI_KEY>` / `<ACTIVE_MODEL>` | **Yes** (key) | Backend only |
| `GROQ_API_KEY` / `GROQ_MODEL` | `<GROQ_KEY>` / `openai/gpt-oss-safeguard-20b` | **Yes** (key) | Secondary fallback |
| `MODERATION_FALLBACK_ENABLED` | `true` | No | Fail-closed `503` |
| `COMMENTARY_ENABLED` / `COMMENTARY_MIN_INTERVAL_MS` | `true` / `5000` | No | Quota protection throttle |
| `ASK_ENABLED` | `true` | No | `5/60s` per FAN |
| `JPA_SHOW_SQL` / `JPA_FORMAT_SQL` | `false` / `false` | No | Keep off in production |

### Unresolved Railway-Specific Settings / Blockers
1. **Trusted proxy / `AuthRateLimiter` (HIGH):** `AuthRateLimiter` keys strictly on `HttpServletRequest.getRemoteAddr()`. Behind Railway's reverse proxy, all external clients share one `20/60s` bucket per endpoint until Railway's actual proxy subnet and forwarding header are verified on staging and `server.forward-headers-strategy=native` + `server.tomcat.remoteip.internal-proxies` are configured (never trust arbitrary `X-Forwarded-For`).
2. **Uncommitted Flyway branch:** Phase 8.6.4.2 changes must be committed and pushed to the deployable branch before Railway builds.
3. **Neon pooler vs direct endpoint (verify):** Confirm whether `DB_URL` uses Neon's direct endpoint (recommended for Flyway DDL/advisory locks) rather than a transaction-mode PgBouncer pooler (Flyway advisory locks require session-level connections).

---

## 8. Vercel Deployment Preflight Checklist (Frontend)

- **Root Directory:** `frontend/frontend`
- **Framework Preset:** `Vite`
- **Install Command:** `npm ci`
- **Build Command:** `npm run build`
- **Output Directory:** `dist`
- **SPA Rewrite:** [vercel.json](../frontend/frontend/vercel.json) rewrites `/(.*)` → `/index.html`
- **Environment Variable (public build-time only):**
  - `VITE_API_BASE_URL=https://<RAILWAY_SERVICE_DOMAIN>/api`
  - `WS_BASE_URL` is auto-derived (`wss://<RAILWAY_SERVICE_DOMAIN>/ws`); `VITE_WS_BASE_URL` optional.
- **CORS / WS alignment:** Railway `FRONTEND_ORIGIN` must match the exact Vercel origin (`https://<VERCEL_DOMAIN>`, no trailing slash).
- **Secret isolation check:** Confirm **zero** backend secrets (`GEMINI_API_KEY`, `GROQ_API_KEY`, `JWT_SECRET`, `DB_*`, `ADMIN_*`) exist in Vercel project settings or any `VITE_*` variable.
- **Known UI caveat:** `FanChatPanel.jsx` parses offset-less IST `createdAt` in browser local time (deferred pending pre-baseline `chat_messages` provenance); non-IST users see raw IST clock times for chat.

---

## 9. Rollback Procedures

*(Never delete `flyway_schema_history` or manually edit migration checksums.)*

| Scenario | Safe Rollback Procedure |
| --- | --- |
| **A. Failed Flyway `V2` before backend deployment** | PostgreSQL rolls back the failed DDL transaction automatically. Confirm `predictions_status_check` still allows `PENDING`/`SETTLED` and inspect `flyway_schema_history`. Fix root cause in a new approved revision (or fix environment lock/permission); never edit `V1`. |
| **B. Failed Railway backend deployment after `V2` succeeds** | `V2` is **backward-compatible** (widening `CHECK` to permit `VOID` does not break code that only writes `PENDING`/`SETTLED`). Roll back Railway to the previous deployment (keeping `SIMULATOR_AUTO_START=false` if needed). Do **not** revert `V2` unless `VOID` rows are confirmed absent and a forward `V3` migration is approved. |
| **C. Application startup failure due to Hibernate `ddl-auto=validate`** | Keep traffic off the new revision (previous deployment stays live / healthcheck prevents promotion). Compare the exact entity-column mismatch from logs against Neon `information_schema` — fix either the entity mapping or author a forward `V3` migration; **never** flip production back to `ddl-auto=update` or edit applied `V1`/`V2`. |
| **D. Failed WebSocket or simulator behavior post-deploy** | Set `SIMULATOR_AUTO_START=false` and call ADMIN simulator `stop` (or pause Railway deployment). Check `FRONTEND_ORIGIN`, `wss://` derivation, `WS_MAX_CONNECTIONS`, and replica count (`1`). Roll back Railway image if a code regression is found; DB remains intact because `V2` is additive. |
| **E. Accidental schema or data corruption** | Immediately stop Railway backend / simulator (`replicas=0` or `SIMULATOR_AUTO_START=false`). Restore Neon from the **pre-cutover recovery point / branch** recorded in Step 4.1 (accepting loss of writes committed after the recovery point). Re-audit schema and replay approved steps from scratch. |

---

## 10. Explicit Approval Gates

No production action below may proceed without explicit user sign-off at each gate:

- **G1 — Commit & Push Phase 8.6.4.2:** Review and authorize committing/pushing Flyway files + docs (resolving `git` state cleanly before Railway/Vercel can build).
- **G2 — Neon Backup & Staging Branch Rehearsal:** User confirms Neon PITR/backup status in Console, creates staging branch, and authorizes running the separated baseline (`A–C`) and separately approved `V2` (`D–F`) + `ddl-auto=validate` on the **staging branch only**.
- **G3 — Production Neon Baseline (`A–C`), then Separate Approval for `V2` (`D–F`):** After staging passes every Step 6 check, authorize stopping writers, baselining production Neon at version `1`, verifying the single `BASELINE` row, and **separately** approving `V2`.
- **G4 — Railway & Vercel Deployment:** Authorize deploying Railway (`1` replica, `SIMULATOR_AUTO_START=false` initially) + Vercel, verifying `/api/health/ready`, CORS, `wss://`, and auth rate-limiting proxy headers, and finally enabling `SIMULATOR_AUTO_START=true`.
- **G5 — Future UTC / `timestamptz` Migration (Out of Scope):** Separate future project phase after pre-baseline timestamp provenance is confirmed.
