# Phase 2 — Safe Flyway Baseline & Migration Plan

## Current Status
- `spring.jpa.hibernate.ddl-auto` remains **`update`** in `application.properties`.
- **No destructive DDL** (`DROP`, `TRUNCATE`, recreate) is permitted against Neon.
- Live Neon `information_schema` output has not yet been provided to this workspace, so Flyway is **planned, not yet activated**.
- Switch `ddl-auto` from `update` → `validate` **only after** Step 4 below passes against a verified copy / staging Neon branch and the production Neon DB.

## Reviewed Entity-to-Schema Mapping

### `matches` (`krikbuzz_backend.entity.Match`)
| Column | Java Type | Nullable | Notes |
| --- | --- | --- | --- |
| `id` | `String` (len 50) | NO (PK) | Match ID (e.g., `'demo'`) |
| `team_a` | `String` | NO | |
| `team_b` | `String` | NO | |
| `status` | `String` | NO | e.g., `'LIVE'` |
| `current_innings` | `Integer` | YES (default 1 in app) | Audit actual Neon nullability |
| `total_runs` | `Integer` | YES (default 0 in app) | Reconciled with `balls` |
| `wickets` | `Integer` | YES (default 0 in app) | Reconciled with `balls` |
| `legal_balls` | `Integer` | YES (default 0 in app) | Reconciled with `balls` |
| `created_at` | `LocalDateTime` | YES | Audit `timestamp` vs `timestamptz` |

### `balls` (`krikbuzz_backend.entity.Ball`)
| Column | Java Type | Nullable | Notes |
| --- | --- | --- | --- |
| `id` | `Long` (`IDENTITY`) | NO (PK) | |
| `match_id` | `String` (len 50) | NO | FK `fk_balls_match` → `matches(id)` |
| `seq` | `Long` | NO | Unique `(match_id, seq)` via `uk_match_seq` |
| `innings` | `Integer` | NO | Indexed `(match_id, innings)` via `idx_balls_match_innings` |
| `over_number` | `Integer` | NO | |
| `batter_runs` | `Integer` | NO | |
| `extra_runs` | `Integer` | NO | |
| `total_runs` | `Integer` | NO | |
| `wicket` | `boolean` | NO | |
| `legal_delivery` | `boolean` | NO | |
| `extra_type` | `String` | YES | `null`, `WIDE`, `NO_BALL`, `BYE`, `LEG_BYE` |
| `commentary` | `String` (len 500) | YES | |
| `created_at` | `LocalDateTime` | NO | Audit `timestamp` vs `timestamptz` |

### `users` (`krikbuzz_backend.entity.User` — Phase 2)
| Column | Java Type | Nullable | Notes |
| --- | --- | --- | --- |
| `id` | `Long` (`IDENTITY`) | NO (PK) | |
| `email` | `String` (len 255) | NO | Stored lowercased; unique `uk_users_email` |
| `password_hash` | `String` (len 100) | NO | BCrypt hash; never returned in DTOs |
| `name` | `String` (len 120) | NO | |
| `role` | `String` (len 20) | NO | `FAN` or `ADMIN` |
| `created_at` | `LocalDateTime` | NO | |

### `role_change_audits` (`krikbuzz_backend.entity.RoleChangeAudit` — Phase 2)
| Column | Java Type | Nullable | Notes |
| --- | --- | --- | --- |
| `id` | `Long` (`IDENTITY`) | NO (PK) | |
| `actor_user_id` | `Long` | NO | FK `fk_role_audit_actor` → `users(id)` |
| `actor_email` | `String` (len 255) | NO | Snapshot of acting admin email |
| `target_user_id` | `Long` | NO | FK `fk_role_audit_target` → `users(id)`; indexed `idx_role_audit_target` |
| `target_email` | `String` (len 255) | NO | Snapshot of target user email |
| `previous_role` | `String` (len 20) | NO | `FAN` or `ADMIN` |
| `new_role` | `String` (len 20) | NO | `FAN` or `ADMIN` |
| `changed_at` | `LocalDateTime` | NO | Indexed `idx_role_audit_changed_at` |

## Step-by-Step Safe Cutover Procedure

1. **Run read-only audit on Neon**: Execute [phase-1-neon-schema-audit.sql](phase-1-neon-schema-audit.sql) in the Neon SQL Editor and confirm:
   - Exact column types & nullability for `matches` and `balls`.
   - Zero orphan rows in `balls`.
   - Whether `fk_balls_match`, `uk_match_seq`, and `idx_balls_match_innings` already exist.
   - `matches` summary equals `balls` aggregate for `demo` (`7/0`, `4` legal balls).
2. **Add Flyway dependencies (Spring Boot 4 compatible)**:
   - `spring-boot-starter-flyway` (or `flyway-core` + `flyway-database-postgresql` aligned with Spring Boot `4.2.1` BOM).
3. **Author idempotent baseline & versioned migrations**:
   - `V1__baseline_matches_and_balls.sql` — exact DDL matching Neon's audited `matches` and `balls` tables, `uk_match_seq`, `fk_balls_match`, and `idx_balls_match_innings` (using `CREATE TABLE IF NOT EXISTS` / `CREATE INDEX IF NOT EXISTS`).
   - `V2__create_users_table.sql` — creates `users` table with `uk_users_email`.
   - Configure `spring.flyway.baseline-on-migrate=true` and `spring.flyway.baseline-version=1` **for the existing Neon database** so `V1` is recorded as baseline without recreating or wiping `matches` / `balls`, and only `V2+` runs!
4. **Verify against a Neon branch / fresh H2 DB**:
   - Fresh DB: runs `V1` → `V2` cleanly with `ddl-auto=validate`.
   - Cloned Neon branch with existing `matches`/`balls`: baselines at `V1`, runs `V2`, preserves `demo` (`seq 1–4`, `7/0`, `0.4 ov`), and passes Hibernate `validate`.
5. **Switch `ddl-auto` to `validate`**:
   - Only after Step 4 succeeds, change `spring.jpa.hibernate.ddl-auto=validate` in `application.properties` and remove `baseline-on-migrate=true` once all environments have `flyway_schema_history`.

## Later-Phase Tables Added (Include in Flyway Baseline Cutover)
- `predictions` (Phase 6 — `uk_prediction_match_cycle_innings_over_user`)
- `chat_messages` (Phase 7 + Phase 8.4.3 — `cycle` integer NOT NULL DEFAULT 1, `fk_chat_match`, `fk_chat_user`, `idx_chat_match_created`, `idx_chat_match_cycle_created`)
- `ball_commentary` (Phase 8.1 — `uk_ball_commentary_match_seq`, `fk_ball_commentary_match`, `idx_ball_commentary_match_status`, `idx_ball_commentary_status_claimed`)
- `match_cycle_results` (Phase 8.4.2 — `uk_match_cycle_result_match_cycle`, `fk_match_cycle_result_match`, `idx_match_cycle_result_match_cycle_desc`, `idx_match_cycle_result_match_completed`)
- `matches.current_cycle` (Phase 3) and `balls.cycle` (Phase 3)
