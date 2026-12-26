# Phase 8.6.4.0 — Flyway Migration Readiness Audit

> **Status:** Flyway `V1` / `V2` migration files, Boot `4.2.1` dependencies, configuration (`ddl-auto=validate`, `baseline-on-migrate=false`), and offline H2 verification tests are implemented locally. **Neon execution and baselining are NOT authorized and have NOT been performed.**

## 1. Executive Summary

- **Baseline verified:** Branch `feature/phase-8-4-2-match-lifecycle`, HEAD `7f74a719f82835b29193300807e6305546f4d549`, clean working tree.
- **Current schema management:** `spring.jpa.hibernate.ddl-auto=update` in [application.properties](../backend/krikbuzz-backend/src/main/resources/application.properties#L27). Tests use `create-drop` on in-memory H2 (`MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE`) in [application-test.properties](../backend/krikbuzz-backend/src/test/resources/application-test.properties#L3-L8).
- **Flyway status:** **Not present** in [pom.xml](../backend/krikbuzz-backend/pom.xml). No `db/migration` scripts exist. Only the read-only audit script [docs/phase-1-neon-schema-audit.sql](phase-1-neon-schema-audit.sql) exists in the repository (covering `matches` and `balls` only).
- **Critical confirmed compatibility gap:** Neon's `predictions.status` check constraint currently permits only `PENDING` and `SETTLED`, while the application enum [PredictionStatus.java](../backend/krikbuzz-backend/src/main/java/krikbuzz_backend/entity/PredictionStatus.java) and `PredictionService.voidUnplayedOvers(...)` require **`VOID`**.
  - Likely root cause: Hibernate 7 auto-generates `CHECK` constraints for `@Enumerated(EnumType.STRING)` columns on initial `CREATE TABLE`, and `ddl-auto=update` does **not** alter existing `CHECK` constraints when new enum constants are added later.
- **Timestamp policy preserved:** All persisted columns remain `timestamp without time zone` storing **IST (`Asia/Kolkata`, UTC+05:30)** wall-clock values via `PersistedTimestampConfig`. No `timestamptz` conversion or historical value shifting is part of this cutover.
- **Readiness verdict:** **Not yet ready to activate Flyway blindly.** Several Neon details (exact `CHECK` constraint names, sequence/identity definitions, `matches` nullable columns, index definitions, and `pg_catalog` defaults) must be confirmed read-only first, and cutover must be rehearsed on a Neon branch before touching production Neon.

---

## 2. Repository Audit Findings

### 2.1 Build, Framework, and Configuration
- **Parent / Runtime:** Spring Boot `4.2.1`, Java `21`, Hibernate ORM `7.4.18.Final` (observed from Surefire logs), PostgreSQL JDBC driver (`org.postgresql:postgresql`, runtime scope), H2 (`com.h2database:h2`, test scope).
- **Flyway dependencies:** Absent from [pom.xml](../backend/krikbuzz-backend/pom.xml).
  - For Spring Boot `4.x`, modular Flyway auto-configuration requires **`spring-boot-starter-flyway`** plus **`org.flywaydb:flyway-database-postgresql`** (exact resolved versions must be taken from the Spring Boot `4.2.1` BOM when authorized — do not hardcode unverified versions).
- **Datasource & JPA settings** ([application.properties](../backend/krikbuzz-backend/src/main/resources/application.properties)):
  - `spring.datasource.url=${DB_URL}`, `username=${DB_USERNAME}`, `password=${DB_PASSWORD}`
  - `spring.jpa.hibernate.ddl-auto=update`
  - `spring.jpa.open-in-view=false`
  - `spring.jackson.time-zone=UTC` (does **not** affect `LocalDateTime` or JDBC writes)
  - No `spring.flyway.*` or `hibernate.jdbc.time_zone` properties configured.
- **Existing SQL / plan docs:**
  - [docs/phase-1-neon-schema-audit.sql](phase-1-neon-schema-audit.sql) — read-only queries for `matches` and `balls` **only** (does not cover the other 6 tables or `pg_constraint` `CHECK` definitions).
  - [docs/phase-2-flyway-plan.md](phase-2-flyway-plan.md) — earlier Phase 2 draft (predates Phases 3–8.6; lists later tables only as a short bullet list).

### 2.2 Repositories & Locking Behavior
All 8 JPA repositories use Spring Data JPA derived queries with **no native SQL (`nativeQuery = true`)**:
- `MatchRepository`: `findByIdForUpdate` (`PESSIMISTIC_WRITE` JPQL).
- `UserRepository`: `findByRoleForUpdate` (`PESSIMISTIC_WRITE` JPQL).
- `BallRepository`: scalar JPQL `summarizeInnings` aggregate.
- `BallCommentaryRepository`: JPQL `@Modifying` conditional `UPDATE` (`tryReclaimExisting`).
- `PredictionRepository`, `ChatMessageRepository`, `MatchCycleResultRepository`, `RoleChangeAuditRepository`: derived query methods only.

### 2.3 Persisted Enums & String-Encoded Codes
| Table.Column | Java Field / Type | Mapping | Allowed Values | Hibernate 7 Check Risk |
| --- | --- | --- | --- | --- |
| `users.role` | `Role` | `@Enumerated(STRING)`, `varchar(20)` | `FAN`, `ADMIN` | Likely auto-generated `CHECK` — exact name **UNVERIFIED** |
| `role_change_audits.previous_role` | `Role` | `@Enumerated(STRING)`, `varchar(20)` | `FAN`, `ADMIN` | Likely auto-generated `CHECK` — exact name **UNVERIFIED** |
| `role_change_audits.new_role` | `Role` | `@Enumerated(STRING)`, `varchar(20)` | `FAN`, `ADMIN` | Likely auto-generated `CHECK` — exact name **UNVERIFIED** |
| `predictions.status` | `PredictionStatus` | `@Enumerated(STRING)`, `varchar(20)` | `PENDING`, `SETTLED`, `VOID` | **CONFIRMED GAP:** Neon allows only `PENDING`, `SETTLED` (name **UNVERIFIED**) |
| `ball_commentary.status` | `CommentaryStatus` | `@Enumerated(STRING)`, `varchar(20)` | `PENDING`, `COMPLETED`, `FAILED` | Likely auto-generated `CHECK` — exact name **UNVERIFIED** |
| `match_cycle_results.outcome` | `MatchOutcome` | `@Enumerated(STRING)`, `varchar(20)` | `WIN`, `TIE` | Likely auto-generated `CHECK` — exact name **UNVERIFIED** |
| `match_cycle_results.margin_type` | `MarginType` | `@Enumerated(STRING)`, `varchar(20)` | `WICKETS`, `RUNS`, `NONE` | Likely auto-generated `CHECK` — exact name **UNVERIFIED** |
| `match_cycle_results.end_reason` | `InningsEndReason` | `@Enumerated(STRING)`, `varchar(30)` | `TARGET_REACHED`, `ALL_OUT`, `OVERS_COMPLETED` | Likely auto-generated `CHECK` — exact name **UNVERIFIED** |
| `balls.extra_type` | `String` | Plain `varchar` (nullable) | `null`, `WIDE`, `NO_BALL`, `BYE`, `LEG_BYE` (`NONE` in `ExtraType` is not persisted) | Not `@Enumerated`; no Hibernate enum `CHECK` expected — **UNVERIFIED** on Neon |
| `predictions.bucket`, `actual_bucket` | `String` | Plain `varchar(10)` | `"0-5"`, `"6-10"`, `"11+"` (codes, **not** enum names) | Not `@Enumerated` — **UNVERIFIED** on Neon |
| `matches.status` | `String` | Plain `varchar` (no explicit length → default `255`) | `"LIVE"` (app-assigned) | Not `@Enumerated` — **UNVERIFIED** on Neon |

### 2.4 Primary Key & ID Generation Strategy
- **`matches.id`:** Caller-assigned `String` (`@Id`, `length = 50`, e.g., `'demo'`). **No sequence or identity.**
- **Other 7 tables (`balls`, `users`, `role_change_audits`, `predictions`, `chat_messages`, `ball_commentary`, `match_cycle_results`):** `@GeneratedValue(strategy = GenerationType.IDENTITY)` on `Long id`.
  - Actual PostgreSQL implementation on Neon (`GENERATED BY DEFAULT AS IDENTITY` vs `SERIAL`/`bigserial` + backing sequence name and current `last_value`) is **UNVERIFIED**.

---

## 3. Existing Neon Schema Findings (From Prior Read-Only Audit)

Confirmed from the prior read-only audit summary provided for this phase:
- Eight tables exist: `matches`, `balls`, `users`, `role_change_audits`, `predictions`, `chat_messages`, `ball_commentary`, `match_cycle_results`.
- All inspected timestamp columns are `timestamp without time zone` (historical values believed to represent IST `Asia/Kolkata` local time).
- `match_cycle_results.result_summary` is `varchar(300)`.
- `ball_commentary.commentary` is `varchar(500)`.
- SQL default `1` confirmed on:
  - `matches.current_cycle`
  - `balls.cycle`
  - `chat_messages.cycle`
  - `predictions.cycle`
- Confirmed unique indexes include:
  - `balls(match_id, seq)`
  - `ball_commentary(match_id, seq)`
  - `match_cycle_results(match_id, cycle)`
  - `predictions(match_id, cycle, innings, over_number, user_id)`
  - `users(email)`
- Existing foreign keys and non-unique indexes were captured previously, though exact Neon constraint/index names are not stored in this repository and remain **UNVERIFIED** here.
- **Confirmed blocker:** Neon `predictions.status` currently allows only `PENDING` and `SETTLED`, rejecting `VOID`.

---

## 4. Application / Schema Compatibility Matrix

| Item | JPA Model | Neon Audit Summary | Status |
| --- | --- | --- | --- |
| 8 table names | Exact snake_case match | All 8 exist | **MATCH** |
| Timestamp column types | `LocalDateTime` (IST clock) | `timestamp without time zone` | **MATCH** (preserve as-is) |
| `match_cycle_results.result_summary` | `length = 300`, NOT NULL | `varchar(300)` | **MATCH** (nullability **UNVERIFIED**) |
| `ball_commentary.commentary` | `length = 500`, nullable | `varchar(500)` | **MATCH** (nullability **UNVERIFIED**) |
| `cycle` / `current_cycle` defaults | `columnDefinition = "integer default 1"` | Default `1` on 4 tables | **MATCH** |
| `predictions.status` allowed values | `PENDING`, `SETTLED`, `VOID` | Only `PENDING`, `SETTLED` allowed | **MISMATCH — BLOCKER** |
| `idx_match_cycle_result_match_cycle_desc` | `@Index(columnList = "match_id, cycle")` (**ASC**, not DESC despite name) | Exact `indexdef` not in repo | **UNVERIFIED** (cosmetic/perf only) |
| `matches.current_innings`, `total_runs`, `wickets`, `legal_balls`, `created_at` | Nullable in JPA | Actual nullability/defaults not in repo | **UNVERIFIED** |
| `matches.team_a`, `team_b`, `status`, `balls.extra_type` | No explicit `length` (Hibernate default `varchar(255)`) | Actual lengths not in repo | **UNVERIFIED** |
| `predictions.points` | NOT NULL, Java default `0`, no SQL default | Actual SQL default not in repo | **UNVERIFIED** |
| `ball_commentary.attempts`, `cycle`, `innings`, `over_number` | NOT NULL, no SQL default | Actual SQL defaults not in repo | **UNVERIFIED** |
| All `CHECK` constraints across enum tables | Not declared in JPA | Only `predictions.status` mismatch reported | **UNVERIFIED** (exact names & expressions needed) |
| Backing `IDENTITY`/sequence types & names (7 tables) | `GenerationType.IDENTITY` (`Long` → `bigint`) | Not recorded in repo | **UNVERIFIED** |
| Exact FK `ON DELETE` / `ON UPDATE` actions & constraint names | JPA `@ForeignKey(name=...)` defaults to `NO ACTION` | Exact Neon `confdeltype`/`conname` not in repo | **UNVERIFIED** |
| `matches` / `balls` legacy constraints | `uk_match_seq`, `fk_balls_match`, `idx_balls_match_innings` | Exact Neon names not in repo | **UNVERIFIED** |

---

## 5. Recommended Safe Migration Strategy

### 5.1 Dependency & Spring Boot 4 Compatibility
- When authorized, add **`spring-boot-starter-flyway`** and **`org.flywaydb:flyway-database-postgresql`** to `pom.xml` (managed by the Spring Boot `4.2.1` parent BOM — no hardcoded arbitrary versions).
- Keep PostgreSQL JDBC driver (`runtime` scope).
- Note on tests: H2 (`MODE=PostgreSQL`) does not implement every PostgreSQL `pg_catalog` or `DO $$ ... $$` syntax feature. Keep test schema creation carefully designed:
  - Prefer ANSI/portable SQL in migrations (`CREATE TABLE`, `ALTER TABLE`, `DROP CONSTRAINT`, `ADD CONSTRAINT`), avoiding PostgreSQL-only PL/pgSQL blocks where possible.
  - Validate real PostgreSQL migration execution against a **Neon staging branch** (not H2 alone).

### 5.2 Versioning & Naming Convention
Standard Flyway versioned files under `backend/krikbuzz-backend/src/main/resources/db/migration/`:
- `V1__baseline_schema.sql` — Exact representation of the existing 8-table Neon schema (created **only after** capturing the full Neon `pg_catalog` dump/audit).
- `V2__allow_void_prediction_status.sql` — Narrowly scoped `CHECK` constraint update permitting `VOID` in `predictions.status`.
- Future schema changes: `V3__...sql`, `V4__...sql` (never edit an already-applied migration; checksum mismatch breaks Flyway startup).

### 5.3 Safe Baseline Strategy for an Already-Populated Neon Database
**Do NOT blindly enable `spring.flyway.baseline-on-migrate=true` globally in production `application.properties`.**

Why blind `baseline-on-migrate=true` is risky:
1. On a misconfigured or empty database pointed to by mistake, or if `baseline-version` is wrong, Flyway can silently record a baseline marker without verifying that all 8 tables actually match `V1`.
2. Leaving `baseline-on-migrate=true` enabled permanently hides future provisioning mistakes (e.g., accidentally pointing at a new empty database that already has a stray table).

**Safe conditions for baselining:**
- **Neon (existing populated DB):**
  1. Verify via read-only audit that all 8 tables, constraints, indexes, and sequences match `V1__baseline_schema.sql`.
  2. Create a Neon **branch / snapshot** backup first.
  3. Perform a **one-time explicit baseline at version `1`** on the Neon branch first (either via a one-off `SPRING_FLYWAY_BASELINE_ON_MIGRATE=true` + `SPRING_FLYWAY_BASELINE_VERSION=1` env override or Flyway CLI `baseline`), verify `flyway_schema_history` records version `1` (`<< Flyway Baseline >>`), and then execute `V2__allow_void_prediction_status.sql`.
  4. Verify Hibernate starts cleanly with `spring.jpa.hibernate.ddl-auto=validate`.
  5. Repeat on production Neon **only after** the branch test succeeds, then immediately remove/leave `baseline-on-migrate=false` permanently.
- **Fresh empty database (new local/CI/staging DB):**
  - `baseline-on-migrate=false` → Flyway executes `V1` followed by `V2`, guaranteeing parity with Neon.

### 5.4 Preventing Hibernate from Modifying the Schema
Once Flyway owns the schema:
- Change `spring.jpa.hibernate.ddl-auto` from `update` → **`validate`** in [application.properties](../backend/krikbuzz-backend/src/main/resources/application.properties#L27).
- Flyway runs **before** Hibernate's `EntityManagerFactory` validates schema mappings in Spring Boot auto-configuration, so startup fails fast if any entity/column/type diverges from the migrations.
- Keep `ddl-auto=create-drop` **only** in [application-test.properties](../backend/krikbuzz-backend/src/test/resources/application-test.properties#L8) if unit/integration tests are excluded from Flyway, **or** switch H2 tests to run Flyway + `validate` once migrations are verified portable.

### 5.5 Rollback & Recovery Limitations
- Flyway Community Edition does **not** execute automatic `U` (undo) migrations.
- PostgreSQL DDL is transactional, so a failing migration rolls back automatically within its transaction (when not containing non-transactional statements like `CREATE INDEX CONCURRENTLY`).
- Recovery from a **bad already-committed** migration requires either:
  1. A new forward fix migration (`V3__...sql`), or
  2. Restoring from the pre-migration **Neon branch / snapshot** (note: restoring loses writes committed after the snapshot, so pause the simulator during production cutover).

---

## 6. Proposed V1 Schema Specification (Offline Design — Do NOT Execute)

> Every item marked **`UNVERIFIED`** must be confirmed against Neon's `information_schema` and `pg_catalog` before authoring the executable `V1__baseline_schema.sql`.

### 6.1 `matches`
| Column | PostgreSQL Type | Nullable | Default | Notes |
| --- | --- | --- | --- | --- |
| `id` | `varchar(50)` | NO (PK) | *(none — app-assigned)* | PK constraint name **UNVERIFIED** |
| `team_a` | `varchar(255)` (**UNVERIFIED** len) | NO | *(none)* | |
| `team_b` | `varchar(255)` (**UNVERIFIED** len) | NO | *(none)* | |
| `status` | `varchar(255)` (**UNVERIFIED** len) | NO | *(none)* | |
| `current_cycle` | `integer` | NO | `1` | Confirmed |
| `current_innings` | `integer` | YES (**UNVERIFIED**) | **UNVERIFIED** | App sets `1` |
| `total_runs` | `integer` | YES (**UNVERIFIED**) | **UNVERIFIED** | App sets `0` |
| `wickets` | `integer` | YES (**UNVERIFIED**) | **UNVERIFIED** | App sets `0` |
| `legal_balls` | `integer` | YES (**UNVERIFIED**) | **UNVERIFIED** | App sets `0` |
| `created_at` | `timestamp without time zone` | YES (**UNVERIFIED**) | **UNVERIFIED** | IST wall-clock |

### 6.2 `balls`
| Column | PostgreSQL Type | Nullable | Default | Notes |
| --- | --- | --- | --- | --- |
| `id` | `bigint` (`IDENTITY` / sequence **UNVERIFIED**) | NO (PK) | Identity/seq **UNVERIFIED** | PK name **UNVERIFIED** |
| `match_id` | `varchar(50)` | NO | *(none)* | FK `fk_balls_match` → `matches(id)` (name/`ON DELETE` **UNVERIFIED**) |
| `seq` | `bigint` | NO | *(none)* | |
| `cycle` | `integer` | NO | `1` | Confirmed |
| `innings` | `integer` | NO | *(none)* | |
| `over_number` | `integer` | NO | *(none)* | |
| `batter_runs` | `integer` | NO | **UNVERIFIED** | Java default `0` |
| `extra_runs` | `integer` | NO | **UNVERIFIED** | Java default `0` |
| `total_runs` | `integer` | NO | **UNVERIFIED** | Java default `0` |
| `wicket` | `boolean` | NO | **UNVERIFIED** | Java default `false` |
| `legal_delivery` | `boolean` | NO | **UNVERIFIED** | Java default `true` |
| `extra_type` | `varchar(255)` (**UNVERIFIED** len) | YES | *(none)* | `null`, `WIDE`, `NO_BALL`, `BYE`, `LEG_BYE` |
| `commentary` | `varchar(500)` | YES | *(none)* | Static fallback |
| `created_at` | `timestamp without time zone` | NO | *(none)* | IST wall-clock |

- Unique: `(match_id, seq)` (confirmed; exact constraint name — expected `uk_match_seq` — **UNVERIFIED**).
- Indexes: `idx_balls_match_innings(match_id, innings)`, `idx_balls_match_cycle_innings(match_id, cycle, innings)` (exact Neon `indexdef` **UNVERIFIED**).

### 6.3 `users`
| Column | PostgreSQL Type | Nullable | Default | Notes |
| --- | --- | --- | --- | --- |
| `id` | `bigint` (`IDENTITY` / seq **UNVERIFIED**) | NO (PK) | **UNVERIFIED** | |
| `email` | `varchar(255)` | NO | *(none)* | Lowercased |
| `password_hash` | `varchar(100)` | NO | *(none)* | BCrypt |
| `name` | `varchar(120)` | NO | *(none)* | |
| `role` | `varchar(20)` | NO | *(none)* | `CHECK` (`FAN`, `ADMIN`) — exact def/name **UNVERIFIED** |
| `created_at` | `timestamp without time zone` | NO | *(none)* | IST wall-clock |

- Unique: `(email)` (confirmed; expected `uk_users_email` — exact name **UNVERIFIED**).

### 6.4 `role_change_audits`
| Column | PostgreSQL Type | Nullable | Default | Notes |
| --- | --- | --- | --- | --- |
| `id` | `bigint` (`IDENTITY` / seq **UNVERIFIED**) | NO (PK) | **UNVERIFIED** | |
| `actor_user_id` | `bigint` | NO | *(none)* | FK `fk_role_audit_actor` → `users(id)` (exact name/`ON DELETE` **UNVERIFIED**) |
| `actor_email` | `varchar(255)` | NO | *(none)* | |
| `target_user_id` | `bigint` | NO | *(none)* | FK `fk_role_audit_target` → `users(id)` (exact name/`ON DELETE` **UNVERIFIED**) |
| `target_email` | `varchar(255)` | NO | *(none)* | |
| `previous_role` | `varchar(20)` | NO | *(none)* | `CHECK` (`FAN`, `ADMIN`) — **UNVERIFIED** |
| `new_role` | `varchar(20)` | NO | *(none)* | `CHECK` (`FAN`, `ADMIN`) — **UNVERIFIED** |
| `changed_at` | `timestamp without time zone` | NO | *(none)* | IST wall-clock |

- Indexes: `idx_role_audit_target(target_user_id)`, `idx_role_audit_changed_at(changed_at)` (**UNVERIFIED**).

### 6.5 `predictions`
| Column | PostgreSQL Type | Nullable | Default | Notes |
| --- | --- | --- | --- | --- |
| `id` | `bigint` (`IDENTITY` / seq **UNVERIFIED**) | NO (PK) | **UNVERIFIED** | |
| `match_id` | `varchar(50)` | NO | *(none)* | FK `fk_predictions_match` → `matches(id)` (**UNVERIFIED**) |
| `user_id` | `bigint` | NO | *(none)* | FK `fk_predictions_user` → `users(id)` (**UNVERIFIED**) |
| `cycle` | `integer` | NO | `1` | Confirmed |
| `innings` | `integer` | NO | *(none)* | |
| `over_number` | `integer` | NO | *(none)* | |
| `bucket` | `varchar(10)` | NO | *(none)* | `"0-5"`, `"6-10"`, `"11+"` |
| `actual_runs` | `integer` | YES | *(none)* | `NULL` when `PENDING` or `VOID` |
| `actual_bucket` | `varchar(10)` | YES | *(none)* | `NULL` when `PENDING` or `VOID` |
| `points` | `integer` | NO | **UNVERIFIED** | Java default `0` |
| `status` | `varchar(20)` | NO | *(none)* | **Existing Neon `CHECK`: `PENDING`, `SETTLED` only** (constraint name **UNVERIFIED**); updated in `V2` |
| `created_at` | `timestamp without time zone` | NO | *(none)* | IST wall-clock |
| `settled_at` | `timestamp without time zone` | YES | *(none)* | IST wall-clock |

- Unique: `(match_id, cycle, innings, over_number, user_id)` (confirmed; expected `uk_prediction_match_cycle_innings_over_user` — **UNVERIFIED**).
- Indexes: `idx_predictions_settle_lookup(match_id, cycle, innings, over_number, status)`, `idx_predictions_match_user(match_id, user_id)`, `idx_predictions_match_status(match_id, status)` (**UNVERIFIED**).

### 6.6 `chat_messages`
| Column | PostgreSQL Type | Nullable | Default | Notes |
| --- | --- | --- | --- | --- |
| `id` | `bigint` (`IDENTITY` / seq **UNVERIFIED**) | NO (PK) | **UNVERIFIED** | |
| `match_id` | `varchar(50)` | NO | *(none)* | FK `fk_chat_match` → `matches(id)` (**UNVERIFIED**) |
| `user_id` | `bigint` | NO | *(none)* | FK `fk_chat_user` → `users(id)` (**UNVERIFIED**) |
| `cycle` | `integer` | NO | `1` | Confirmed |
| `display_name` | `varchar(120)` | NO | *(none)* | |
| `text` | `varchar(500)` | NO | *(none)* | |
| `created_at` | `timestamp without time zone` | NO | *(none)* | IST wall-clock |

- Indexes: `idx_chat_match_created(match_id, created_at, id)`, `idx_chat_match_cycle_created(match_id, cycle, created_at, id)` (**UNVERIFIED**).

### 6.7 `ball_commentary`
| Column | PostgreSQL Type | Nullable | Default | Notes |
| --- | --- | --- | --- | --- |
| `id` | `bigint` (`IDENTITY` / seq **UNVERIFIED**) | NO (PK) | **UNVERIFIED** | |
| `match_id` | `varchar(50)` | NO | *(none)* | FK `fk_ball_commentary_match` → `matches(id)` (**UNVERIFIED**) |
| `seq` | `bigint` | NO | *(none)* | |
| `cycle` | `integer` | NO | **UNVERIFIED** | No SQL default in JPA |
| `innings` | `integer` | NO | **UNVERIFIED** | No SQL default in JPA |
| `over_number` | `integer` | NO | **UNVERIFIED** | No SQL default in JPA |
| `status` | `varchar(20)` | NO | *(none)* | `CHECK` (`PENDING`, `COMPLETED`, `FAILED`) — **UNVERIFIED** |
| `commentary` | `varchar(500)` | YES (**UNVERIFIED**) | *(none)* | Confirmed `varchar(500)` |
| `provider` | `varchar(30)` | YES | *(none)* | |
| `model` | `varchar(100)` | YES | *(none)* | |
| `attempts` | `integer` | NO | **UNVERIFIED** | Java default `0` |
| `claimed_at` | `timestamp without time zone` | YES | *(none)* | IST wall-clock |
| `created_at` | `timestamp without time zone` | NO | *(none)* | IST wall-clock |
| `updated_at` | `timestamp without time zone` | NO | *(none)* | IST wall-clock |

- Unique: `(match_id, seq)` (confirmed; expected `uk_ball_commentary_match_seq` — **UNVERIFIED**).
- Indexes: `idx_ball_commentary_match_status(match_id, status)`, `idx_ball_commentary_status_claimed(status, claimed_at)` (**UNVERIFIED**).

### 6.8 `match_cycle_results`
| Column | PostgreSQL Type | Nullable | Default | Notes |
| --- | --- | --- | --- | --- |
| `id` | `bigint` (`IDENTITY` / seq **UNVERIFIED**) | NO (PK) | **UNVERIFIED** | |
| `match_id` | `varchar(50)` | NO | *(none)* | FK `fk_match_cycle_result_match` → `matches(id)` (**UNVERIFIED**) |
| `cycle` | `integer` | NO | *(none)* | |
| `team_a` | `varchar(255)` | NO | *(none)* | |
| `team_b` | `varchar(255)` | NO | *(none)* | |
| `innings_1_runs` | `integer` | NO | *(none)* | |
| `innings_1_wickets` | `integer` | NO | *(none)* | |
| `innings_1_legal_balls` | `integer` | NO | *(none)* | |
| `innings_2_runs` | `integer` | NO | *(none)* | |
| `innings_2_wickets` | `integer` | NO | *(none)* | |
| `innings_2_legal_balls` | `integer` | NO | *(none)* | |
| `target` | `integer` | NO | *(none)* | |
| `outcome` | `varchar(20)` | NO | *(none)* | `CHECK` (`WIN`, `TIE`) — **UNVERIFIED** |
| `winner_team` | `varchar(255)` | YES | *(none)* | Nullable on `TIE` |
| `margin_type` | `varchar(20)` | NO | *(none)* | `CHECK` (`WICKETS`, `RUNS`, `NONE`) — **UNVERIFIED** |
| `margin_value` | `integer` | NO | *(none)* | |
| `result_summary` | `varchar(300)` | NO (**UNVERIFIED**) | *(none)* | Confirmed `varchar(300)` |
| `end_reason` | `varchar(30)` | NO | *(none)* | `CHECK` (`TARGET_REACHED`, `ALL_OUT`, `OVERS_COMPLETED`) — **UNVERIFIED** |
| `final_seq` | `bigint` | NO | *(none)* | |
| `completed_at` | `timestamp without time zone` | NO | *(none)* | IST wall-clock |

- Unique: `(match_id, cycle)` (confirmed; expected `uk_match_cycle_result_match_cycle` — **UNVERIFIED**).
- Indexes: `idx_match_cycle_result_match_cycle_desc(match_id, cycle)` (ASC vs DESC **UNVERIFIED**), `idx_match_cycle_result_match_completed(match_id, completed_at)` (**UNVERIFIED**).

---

## 7. `VOID` Constraint Correction Design (`V2__allow_void_prediction_status.sql`)

### 7.1 Current Status of Constraint Name
- Exact constraint name and expression on Neon are **UNVERIFIED** (not present in repository source or docs).
- Hibernate typically names it `predictions_status_check` on PostgreSQL, **but do not assume this name**.

### 7.2 Required Discovery Query (Run Read-Only Before Authoring `V2`)
```sql
SELECT
    con.conname AS constraint_name,
    pg_get_constraintdef(con.oid) AS constraint_definition
FROM pg_constraint con
JOIN pg_class rel ON rel.oid = con.conrelid
JOIN pg_namespace nsp ON nsp.oid = rel.relnamespace
WHERE nsp.nspname = 'public'
  AND rel.relname = 'predictions'
  AND con.contype = 'c';
```

### 7.3 Proposed `V2` Shape (Do NOT Execute Yet)
Once the exact constraint name (shown as `<VERIFIED_CHECK_NAME>` below) is confirmed:
```sql
ALTER TABLE predictions
    DROP CONSTRAINT <VERIFIED_CHECK_NAME>;

ALTER TABLE predictions
    ADD CONSTRAINT chk_predictions_status
    CHECK (status IN ('PENDING', 'SETTLED', 'VOID'));
```
- **Why explicit drop + deterministic named add:** Fails loudly if `<VERIFIED_CHECK_NAME>` does not match (avoiding silently leaving the old constraint intact alongside a second constraint!).
- **Data safety:** Adding `'VOID'` is strictly widening — all existing `PENDING` and `SETTLED` rows remain valid without any `UPDATE`.
- **Fresh-DB compatibility note:** In `V1__baseline_schema.sql`, include the original `PENDING`/`SETTLED` constraint **only** if replicating Neon's pre-`V2` state identically, so `V2` behaves identically on both fresh DBs and baselined Neon (and verify `V1 → V2` leaves `chk_predictions_status` allowing `PENDING`, `SETTLED`, `VOID`).

---

## 8. Timestamp Preservation Strategy

- **No changes to timestamp column types:** Keep all 11 persisted timestamp columns as `timestamp without time zone`.
- **No data shifting or bulk updates:** Do **not** run `UPDATE ...`, `AT TIME ZONE`, or `ALTER COLUMN ... TYPE timestamptz` during Flyway cutover.
- **No JPA or frontend changes:** Keep `LocalDateTime` + `PersistedTimestampConfig` (`Asia/Kolkata`) on backend and `parsePersistedIstTimestampMs` (for `match_cycle_results.completedAt`) on frontend.
- **Future UTC migration (separate approved phase):**
  1. Complete read-only provenance check for pre-baseline rows (`matches`, `balls` `seq 1–4`, legacy `chat_messages`).
  2. Snapshot/branch Neon.
  3. Approve a dedicated Flyway migration converting `timestamp without time zone` → `timestamptz` with explicit per-table/per-row conversion rules.
  4. Switch JPA entities to `java.time.Instant`, add `hibernate.jdbc.time_zone=UTC`, remove `PersistedTimestampConfig` IST fallback, and switch frontend `FanChatPanel.jsx` / `matchState.js` to uniform UTC parsing.

---

## 9. Completed Evidence & Verification Status (Phase 8.6.4.2)

Completed Neon read-only evidence (PostgreSQL `18.7`, schema `public`, `8` tables, `92` columns, `1,437` total rows, `8` PKs, `5` UNIQUE constraints, `9` FKs with `NO ACTION`, `8` CHECK constraints, `26` indexes, `7` `BIGINT GENERATED BY DEFAULT AS IDENTITY` sequences, application-assigned `matches.id`):

| Schema / Data Detail | Status | Notes |
| --- | --- | --- |
| All 8 tables & 92 columns (types, lengths, nullability, defaults) | **Verified (Section B)** | Reproduced verbatim in `V1__baseline_schema.sql` |
| All PKs, 5 UNIQUE constraints (incl. `uk_users_email` as table `UNIQUE`), 9 FKs (`NO ACTION`), 8 CHECK constraints | **Verified (Section C)** | PostgreSQL 18 `contype = 'n'` NOT NULL entries mapped to column-level `NOT NULL` |
| All 26 indexes (`idx_match_cycle_result_match_cycle_desc` retained ascending `(match_id, cycle)`) | **Verified (Section D)** | 13 backing PK/UNIQUE indexes + 13 explicit `CREATE INDEX` statements |
| 7 `BIGINT GENERATED BY DEFAULT AS IDENTITY` sequences (`ball_commentary`: 398, `balls`: 859, `chat_messages`: 64, `match_cycle_results`: 2, `predictions`: 4, `role_change_audits`: 2, `users`: 10) | **Verified (Section E)** | Read-only catalog values captured; never reset or modified |
| All 8 enum `CHECK` constraint names & definitions (`predictions_status_check` missing `VOID`) | **Verified (Section F)** | `V1` preserves `PENDING`/`SETTLED`; `V2` drops & re-adds `predictions_status_check` with `VOID` |
| Timestamp columns are `timestamp without time zone` (IST wall-clock) | **Verified (Section B)** | Preserved unchanged in `V1`/`V2`; no `timestamptz` conversion |
| Offline Scenario A (fresh DB `V1 -> V2 -> ddl-auto=validate`) & Scenario B (`baseline@1 -> V2`, row & sequence preservation) | **Tested on H2 `MODE=PostgreSQL`** | `FlywayMigrationVerificationTest` (real PG `18.7` still required on a Neon staging branch) |
| Real PostgreSQL `18.7` execution of `V1`/`V2` + Neon branch baseline cutover | **Pending separate authorization** | Docker / local PostgreSQL are not installed on this workstation |
| Exact historical JVM timezone of pre-baseline rows (`matches`, `balls` `seq 1–4`, legacy `chat_messages`) | **Not verifiable from catalogs** | Provenance documented in Phase 8.6.3.2 |

### Separate Neon Baseline Procedure (Requires Explicit Authorization)
1. Pause the demo simulator and create a Neon snapshot / staging branch.
2. On the **staging branch only**, run a one-time Flyway `baseline` at version `1` (do **not** execute `V1` against existing tables and do **not** leave `baseline-on-migrate=true` permanently enabled).
3. Run `V2__allow_void_prediction_status.sql` and verify `predictions_status_check` allows `PENDING`, `SETTLED`, `VOID` while all row counts, IST timestamps, and identity sequence `last_value` entries remain intact.
4. Start the backend with `ddl-auto=validate` and verify `/api/health/ready` plus a `VOID` prediction insert/delete test on the staging branch.
5. Repeat on production Neon only after staging succeeds, keeping `spring.flyway.baseline-on-migrate=false` permanently in `application.properties`.

---

## 10. Risks & Pre-Migration Checklist

### Key Risks
- **R1 — `V1` drift from actual Neon schema:** If `V1` differs in constraint names, nullability, or defaults, a fresh DB will not match Neon and Hibernate `validate` can fail.
- **R2 — Hidden enum `CHECK` constraint mismatches:** Just like `predictions.status`, any other enum column whose Java enum later gains a value will fail at runtime under `ddl-auto=validate` unless updated via Flyway.
- **R3 — Accidental `baseline-on-migrate` on wrong DB:** Mispointing `DB_URL` while `baseline-on-migrate=true` is enabled could silently mark an incompatible or empty DB as baselined at `V1`.
- **R4 — Concurrent simulator writes during cutover:** Running the demo simulator during production cutover increases rollback complexity if a snapshot restore is needed.
- **R5 — PostgreSQL vs H2 dialect gap:** SQL passing on H2 `MODE=PostgreSQL` does not guarantee identical execution on PostgreSQL (always verify on a Neon branch).

### Pre-Migration Checklist
- [ ] Run comprehensive read-only `information_schema` + `pg_constraint` + `pg_indexes` + `pg_sequences` audit for all 8 tables on Neon.
- [ ] Confirm exact PostgreSQL version on Neon.
- [ ] Verify exact `predictions.status` check constraint name and check all other enum `CHECK` constraints.
- [ ] Create a Neon backup/branch before testing `V1` baseline + `V2`.
- [ ] Test **both** paths: (a) fresh empty DB (`V1 → V2 → ddl-auto=validate`) and (b) cloned Neon branch (`baseline@V1 → V2 → ddl-auto=validate`).
- [ ] Test inserting and reading a `VOID` prediction row on the Neon branch (verify constraint accepts `VOID` and rejects invalid strings).
- [ ] Confirm existing row counts and IST timestamp values are byte-for-byte unchanged after cutover on the branch.
- [ ] Pause simulator during production cutover, apply `baseline@V1` + `V2`, switch `ddl-auto=validate`, verify `/api/health/ready`, then resume simulator.

---

## 11. Actions Requiring Separate Authorization

None of the following were performed in this phase and each requires explicit approval before execution:

1. Running the expanded read-only `pg_catalog` / `information_schema` audit against live Neon.
2. Adding `spring-boot-starter-flyway` and `flyway-database-postgresql` to `backend/krikbuzz-backend/pom.xml`.
3. Creating executable migration files `V1__baseline_schema.sql` and `V2__allow_void_prediction_status.sql`.
4. Configuring `spring.flyway.*` properties or changing `spring.jpa.hibernate.ddl-auto` from `update` to `validate`.
5. Creating a Neon staging branch / snapshot and executing Flyway `baseline` / `migrate`.
6. Running `V2` against production Neon.
7. Any future timestamp conversion from `timestamp without time zone` (IST) to `timestamptz` (UTC).
8. Committing, pushing, merging, or deploying any changes.
