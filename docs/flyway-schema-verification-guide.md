# Phase 8.6.4.1 — Neon Schema Verification Execution Guide

Use this guide with [flyway-schema-verification.sql](flyway-schema-verification.sql) to capture the exact read-only schema details required before authoring `V1__baseline_schema.sql` and `V2__allow_void_prediction_status.sql`.

> **Safety:** Every query in [flyway-schema-verification.sql](flyway-schema-verification.sql) is strictly read-only (`SELECT` / `WITH` over `pg_catalog`, `information_schema`, and aggregate counts). No query modifies tables, advances sequences, or returns personal user data (emails, names, password hashes, or chat message text).

## Step-by-Step Instructions

1. **Open the Neon SQL Editor**
   - Sign in to your Neon Console and select the Krikbuzz Live project, branch, and database you intend to migrate.
   - Do **not** copy or share your connection string, host credentials, or password.

2. **Run each numbered section separately**
   - Copy and run one section at a time (`Section A` through `Section H`, including sub-queries `G1`/`G2` and `H1`–`H5`).
   - Running sections separately ensures the Neon SQL Editor shows each complete result set without overwriting earlier output.

3. **Copy each result under its matching section heading**
   - Paste outputs labeled `Section A`, `Section B`, `Section C`, `Section D`, `Section E`, `Section F`, `Section G1/G2`, and `Section H1–H5`.
   - Prefer CSV or Markdown table format so constraint names, defaults, and `indexdef` strings are preserved verbatim.

4. **Check for errors or permission issues**
   - If **`Section E` (`sequence_last_value_readonly`)** returns `NULL` or a permission error on your role, record that exact message (do **not** run `nextval` or `setval` to probe it).
   - If **`Section G1`** shows `table_exists = false` for any table, skip `G2` / `H` references to that missing table and report which table was absent.
   - If any catalog query reports a PostgreSQL version mismatch (e.g., an older column name), paste the exact error message and `Section A` output.

5. **Share results for migration review**
   - Outputs from Sections A–H contain schema metadata and aggregate counts only and may be shared safely without exposing credentials, secrets, or personal user information.
   - Do **not** run any Flyway migration, `ALTER`, or `DROP` statement after pasting the results; wait for Phase 8.6.4.2 review and explicit approval.
