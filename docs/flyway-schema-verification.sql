-- ============================================================================
-- Krikbuzz Live — Phase 8.6.4.1 Read-Only Neon Schema Verification Pack
-- ============================================================================
-- STRICTLY READ-ONLY: SELECT / WITH / pg_catalog / information_schema only.
-- Contains NO state-changing statements, NO sequence advancement, and NO PII
-- (never selects emails, password hashes, names, or chat message text).
-- Run each numbered section separately in the Neon SQL Editor.
-- ============================================================================


-- ----------------------------------------------------------------------------
-- Section A — Server and database information
-- ----------------------------------------------------------------------------
SELECT
    version() AS postgresql_version,
    current_database() AS database_name,
    current_schema() AS current_schema,
    current_setting('TimeZone') AS session_timezone;


-- ----------------------------------------------------------------------------
-- Section B — Complete column inventory (all 8 tables)
-- ----------------------------------------------------------------------------
SELECT
    c.table_name,
    c.ordinal_position,
    c.column_name,
    c.data_type,
    c.udt_name,
    c.character_maximum_length,
    c.numeric_precision,
    c.numeric_scale,
    c.is_nullable,
    c.column_default,
    c.is_identity,
    c.identity_generation,
    c.is_generated,
    c.generation_expression
FROM information_schema.columns AS c
WHERE c.table_schema = 'public'
  AND c.table_name IN (
      'matches',
      'balls',
      'users',
      'role_change_audits',
      'predictions',
      'chat_messages',
      'ball_commentary',
      'match_cycle_results'
  )
ORDER BY c.table_name, c.ordinal_position;


-- ----------------------------------------------------------------------------
-- Section C — Constraints (PK, FK, UNIQUE, CHECK, EXCLUSION)
-- ----------------------------------------------------------------------------
SELECT
    rel.relname AS table_name,
    con.conname AS constraint_name,
    CASE con.contype
        WHEN 'p' THEN 'PRIMARY KEY'
        WHEN 'f' THEN 'FOREIGN KEY'
        WHEN 'u' THEN 'UNIQUE'
        WHEN 'c' THEN 'CHECK'
        WHEN 'x' THEN 'EXCLUSION'
        ELSE con.contype::text
    END AS constraint_type,
    pg_get_constraintdef(con.oid) AS constraint_definition,
    (
        SELECT string_agg(att.attname, ', ' ORDER BY ord.n)
        FROM unnest(con.conkey) WITH ORDINALITY AS ord(attnum, n)
        JOIN pg_attribute AS att
          ON att.attrelid = con.conrelid
         AND att.attnum = ord.attnum
    ) AS local_columns,
    ref_rel.relname AS referenced_table,
    (
        SELECT string_agg(ref_att.attname, ', ' ORDER BY ord.n)
        FROM unnest(con.confkey) WITH ORDINALITY AS ord(attnum, n)
        JOIN pg_attribute AS ref_att
          ON ref_att.attrelid = con.confrelid
         AND ref_att.attnum = ord.attnum
    ) AS referenced_columns,
    CASE con.confdeltype
        WHEN 'a' THEN 'NO ACTION'
        WHEN 'r' THEN 'RESTRICT'
        WHEN 'c' THEN 'CASCADE'
        WHEN 'n' THEN 'SET NULL'
        WHEN 'd' THEN 'SET DEFAULT'
        ELSE NULL
    END AS on_delete_action,
    CASE con.confupdtype
        WHEN 'a' THEN 'NO ACTION'
        WHEN 'r' THEN 'RESTRICT'
        WHEN 'c' THEN 'CASCADE'
        WHEN 'n' THEN 'SET NULL'
        WHEN 'd' THEN 'SET DEFAULT'
        ELSE NULL
    END AS on_update_action,
    con.condeferrable AS is_deferrable,
    con.condeferred AS is_initially_deferred,
    con.convalidated AS is_validated
FROM pg_constraint AS con
JOIN pg_class AS rel
  ON rel.oid = con.conrelid
JOIN pg_namespace AS nsp
  ON nsp.oid = rel.relnamespace
LEFT JOIN pg_class AS ref_rel
  ON ref_rel.oid = con.confrelid
WHERE nsp.nspname = 'public'
  AND rel.relname IN (
      'matches',
      'balls',
      'users',
      'role_change_audits',
      'predictions',
      'chat_messages',
      'ball_commentary',
      'match_cycle_results'
  )
ORDER BY rel.relname, constraint_type, con.conname;


-- ----------------------------------------------------------------------------
-- Section D — Indexes (exact indexdef, uniqueness, columns, sort order, predicate)
-- ----------------------------------------------------------------------------
SELECT
    tbl.relname AS table_name,
    idx_cls.relname AS index_name,
    idx.indisunique AS is_unique,
    idx.indisprimary AS is_primary,
    pg_get_expr(idx.indpred, idx.indrelid) AS partial_predicate,
    (
        SELECT string_agg(
            pg_get_indexdef(idx.indexrelid, pos.ordinal::int, true)
            || CASE
                   WHEN pos.ordinal <= idx.indnkeyatts THEN
                       CASE WHEN (idx.indoption[pos.ordinal - 1] & 1) = 1 THEN ' DESC' ELSE ' ASC' END
                   ELSE ' (INCLUDE)'
               END,
            ', ' ORDER BY pos.ordinal
        )
        FROM generate_series(1, idx.indnatts) AS pos(ordinal)
    ) AS indexed_columns_with_order,
    pidx.indexdef
FROM pg_index AS idx
JOIN pg_class AS tbl
  ON tbl.oid = idx.indrelid
JOIN pg_class AS idx_cls
  ON idx_cls.oid = idx.indexrelid
JOIN pg_namespace AS nsp
  ON nsp.oid = tbl.relnamespace
JOIN pg_indexes AS pidx
  ON pidx.schemaname = nsp.nspname
 AND pidx.tablename = tbl.relname
 AND pidx.indexname = idx_cls.relname
WHERE nsp.nspname = 'public'
  AND tbl.relname IN (
      'matches',
      'balls',
      'users',
      'role_change_audits',
      'predictions',
      'chat_messages',
      'ball_commentary',
      'match_cycle_results'
  )
ORDER BY tbl.relname, idx_cls.relname;


-- ----------------------------------------------------------------------------
-- Section E — Identity and sequence metadata (read-only; never advances sequences)
-- ----------------------------------------------------------------------------
-- Note: pg_sequences.last_value is read-only catalog state. On restricted roles,
-- last_value may return NULL (unavailable without sequence SELECT privilege).
WITH id_columns AS (
    SELECT
        c.table_name,
        c.column_name,
        c.data_type AS column_data_type,
        c.is_identity,
        c.identity_generation,
        c.column_default,
        pg_get_serial_sequence('public.' || quote_ident(c.table_name), c.column_name) AS qualified_sequence_name
    FROM information_schema.columns AS c
    WHERE c.table_schema = 'public'
      AND c.table_name IN (
          'matches',
          'balls',
          'users',
          'role_change_audits',
          'predictions',
          'chat_messages',
          'ball_commentary',
          'match_cycle_results'
      )
      AND c.column_name = 'id'
)
SELECT
    ic.table_name,
    ic.column_name,
    ic.column_data_type,
    CASE
        WHEN ic.is_identity = 'YES' THEN 'IDENTITY (' || COALESCE(ic.identity_generation, 'UNKNOWN') || ')'
        WHEN ic.qualified_sequence_name IS NOT NULL THEN 'SERIAL / SEQUENCE-BACKED'
        ELSE 'APPLICATION-ASSIGNED (NO SEQUENCE)'
    END AS id_strategy,
    ic.column_default,
    s.schemaname AS sequence_schema,
    s.sequencename AS sequence_name,
    s.data_type AS sequence_data_type,
    s.start_value,
    s.increment_by,
    s.min_value,
    s.max_value,
    s.cycle AS is_cyclic,
    s.cache_size,
    s.last_value AS sequence_last_value_readonly
FROM id_columns AS ic
LEFT JOIN pg_sequences AS s
  ON ic.qualified_sequence_name IS NOT NULL
 AND (
     (quote_ident(s.schemaname) || '.' || quote_ident(s.sequencename)) = ic.qualified_sequence_name
     OR (s.schemaname || '.' || s.sequencename) = ic.qualified_sequence_name
 )
ORDER BY ic.table_name;


-- ----------------------------------------------------------------------------
-- Section F — Enum and status CHECK constraint compatibility
-- ----------------------------------------------------------------------------
WITH expected_enums(table_name, column_name, expected_values) AS (
    VALUES
        ('users', 'role', 'FAN, ADMIN'),
        ('role_change_audits', 'previous_role', 'FAN, ADMIN'),
        ('role_change_audits', 'new_role', 'FAN, ADMIN'),
        ('predictions', 'status', 'PENDING, SETTLED, VOID'),
        ('ball_commentary', 'status', 'PENDING, COMPLETED, FAILED'),
        ('match_cycle_results', 'outcome', 'WIN, TIE'),
        ('match_cycle_results', 'margin_type', 'WICKETS, RUNS, NONE'),
        ('match_cycle_results', 'end_reason', 'TARGET_REACHED, ALL_OUT, OVERS_COMPLETED')
),
check_constraints AS (
    SELECT
        rel.relname AS table_name,
        att.attname AS column_name,
        con.conname AS constraint_name,
        pg_get_constraintdef(con.oid) AS constraint_definition
    FROM pg_constraint AS con
    JOIN pg_class AS rel
      ON rel.oid = con.conrelid
    JOIN pg_namespace AS nsp
      ON nsp.oid = rel.relnamespace
    LEFT JOIN pg_attribute AS att
      ON att.attrelid = con.conrelid
     AND att.attnum = ANY(con.conkey)
    WHERE nsp.nspname = 'public'
      AND con.contype = 'c'
)
SELECT
    e.table_name,
    e.column_name,
    e.expected_values,
    cc.constraint_name,
    cc.constraint_definition,
    CASE
        WHEN e.table_name = 'predictions' AND e.column_name = 'status' THEN
            CASE
                WHEN cc.constraint_definition IS NULL THEN 'NO CHECK CONSTRAINT FOUND'
                WHEN cc.constraint_definition LIKE '%VOID%' THEN 'ALLOWS VOID'
                ELSE 'MISSING VOID (MISMATCH)'
            END
        WHEN cc.constraint_definition IS NULL THEN 'NO CHECK CONSTRAINT FOUND'
        ELSE 'CHECK PRESENT — COMPARE VALUES'
    END AS compatibility_note
FROM expected_enums AS e
LEFT JOIN check_constraints AS cc
  ON cc.table_name = e.table_name
 AND cc.column_name = e.column_name
ORDER BY e.table_name, e.column_name, cc.constraint_name;


-- ----------------------------------------------------------------------------
-- Section G — Table existence and row counts (approximate and exact)
-- ----------------------------------------------------------------------------
-- G1: Table existence + approximate row counts from pg_class statistics
WITH expected_tables(table_name) AS (
    VALUES
        ('matches'),
        ('balls'),
        ('users'),
        ('role_change_audits'),
        ('predictions'),
        ('chat_messages'),
        ('ball_commentary'),
        ('match_cycle_results')
)
SELECT
    e.table_name,
    (c.oid IS NOT NULL) AS table_exists,
    CASE
        WHEN c.oid IS NULL THEN NULL
        ELSE c.reltuples::bigint
    END AS approx_row_count_pg_stats
FROM expected_tables AS e
LEFT JOIN pg_namespace AS nsp
  ON nsp.nspname = 'public'
LEFT JOIN pg_class AS c
  ON c.relnamespace = nsp.oid
 AND c.relname = e.table_name
 AND c.relkind = 'r'
ORDER BY e.table_name;

-- G2: Exact row counts (no user fields returned; only run if all 8 tables exist)
SELECT 'matches' AS table_name, COUNT(*) AS exact_row_count FROM public.matches
UNION ALL
SELECT 'balls', COUNT(*) FROM public.balls
UNION ALL
SELECT 'users', COUNT(*) FROM public.users
UNION ALL
SELECT 'role_change_audits', COUNT(*) FROM public.role_change_audits
UNION ALL
SELECT 'predictions', COUNT(*) FROM public.predictions
UNION ALL
SELECT 'chat_messages', COUNT(*) FROM public.chat_messages
UNION ALL
SELECT 'ball_commentary', COUNT(*) FROM public.ball_commentary
UNION ALL
SELECT 'match_cycle_results', COUNT(*) FROM public.match_cycle_results
ORDER BY table_name;


-- ----------------------------------------------------------------------------
-- Section H — Aggregate-only data compatibility checks (zero PII)
-- ----------------------------------------------------------------------------
-- H1: Prediction statuses and counts + whether each matches application enum
SELECT
    status,
    COUNT(*) AS row_count,
    (status IN ('PENDING', 'SETTLED', 'VOID')) AS matches_app_enum
FROM public.predictions
GROUP BY status
ORDER BY status;

-- H2: Distinct value counts across all other @Enumerated(STRING) columns
SELECT 'users.role' AS field_name, role AS value, COUNT(*) AS row_count, (role IN ('FAN', 'ADMIN')) AS matches_app_enum
FROM public.users
GROUP BY role
UNION ALL
SELECT 'role_change_audits.previous_role', previous_role, COUNT(*), (previous_role IN ('FAN', 'ADMIN'))
FROM public.role_change_audits
GROUP BY previous_role
UNION ALL
SELECT 'role_change_audits.new_role', new_role, COUNT(*), (new_role IN ('FAN', 'ADMIN'))
FROM public.role_change_audits
GROUP BY new_role
UNION ALL
SELECT 'ball_commentary.status', status, COUNT(*), (status IN ('PENDING', 'COMPLETED', 'FAILED'))
FROM public.ball_commentary
GROUP BY status
UNION ALL
SELECT 'match_cycle_results.outcome', outcome, COUNT(*), (outcome IN ('WIN', 'TIE'))
FROM public.match_cycle_results
GROUP BY outcome
UNION ALL
SELECT 'match_cycle_results.margin_type', margin_type, COUNT(*), (margin_type IN ('WICKETS', 'RUNS', 'NONE'))
FROM public.match_cycle_results
GROUP BY margin_type
UNION ALL
SELECT 'match_cycle_results.end_reason', end_reason, COUNT(*), (end_reason IN ('TARGET_REACHED', 'ALL_OUT', 'OVERS_COMPLETED'))
FROM public.match_cycle_results
GROUP BY end_reason
ORDER BY field_name, value;

-- H3: Foreign-key orphan aggregate counts (all must be 0)
SELECT 'balls.match_id -> matches.id' AS fk_check, COUNT(*) AS orphan_count
FROM public.balls b LEFT JOIN public.matches m ON m.id = b.match_id WHERE m.id IS NULL
UNION ALL
SELECT 'role_change_audits.actor_user_id -> users.id', COUNT(*)
FROM public.role_change_audits a LEFT JOIN public.users u ON u.id = a.actor_user_id WHERE u.id IS NULL
UNION ALL
SELECT 'role_change_audits.target_user_id -> users.id', COUNT(*)
FROM public.role_change_audits a LEFT JOIN public.users u ON u.id = a.target_user_id WHERE u.id IS NULL
UNION ALL
SELECT 'predictions.match_id -> matches.id', COUNT(*)
FROM public.predictions p LEFT JOIN public.matches m ON m.id = p.match_id WHERE m.id IS NULL
UNION ALL
SELECT 'predictions.user_id -> users.id', COUNT(*)
FROM public.predictions p LEFT JOIN public.users u ON u.id = p.user_id WHERE u.id IS NULL
UNION ALL
SELECT 'chat_messages.match_id -> matches.id', COUNT(*)
FROM public.chat_messages cm LEFT JOIN public.matches m ON m.id = cm.match_id WHERE m.id IS NULL
UNION ALL
SELECT 'chat_messages.user_id -> users.id', COUNT(*)
FROM public.chat_messages cm LEFT JOIN public.users u ON u.id = cm.user_id WHERE u.id IS NULL
UNION ALL
SELECT 'ball_commentary.match_id -> matches.id', COUNT(*)
FROM public.ball_commentary bc LEFT JOIN public.matches m ON m.id = bc.match_id WHERE m.id IS NULL
UNION ALL
SELECT 'match_cycle_results.match_id -> matches.id', COUNT(*)
FROM public.match_cycle_results mcr LEFT JOIN public.matches m ON m.id = mcr.match_id WHERE m.id IS NULL
ORDER BY fk_check;

-- H4: Cycle and innings consistency checks (all invalid counts should be 0)
SELECT 'matches invalid current_cycle (<1 or NULL)' AS check_name, COUNT(*) AS invalid_count
FROM public.matches WHERE current_cycle IS NULL OR current_cycle < 1
UNION ALL
SELECT 'matches invalid current_innings (not 1/2)', COUNT(*)
FROM public.matches WHERE current_innings IS NULL OR current_innings NOT IN (1, 2)
UNION ALL
SELECT 'balls invalid cycle (<1 or NULL)', COUNT(*)
FROM public.balls WHERE cycle IS NULL OR cycle < 1
UNION ALL
SELECT 'balls invalid innings (not 1/2)', COUNT(*)
FROM public.balls WHERE innings IS NULL OR innings NOT IN (1, 2)
UNION ALL
SELECT 'chat_messages invalid cycle (<1 or NULL)', COUNT(*)
FROM public.chat_messages WHERE cycle IS NULL OR cycle < 1
UNION ALL
SELECT 'predictions invalid cycle (<1 or NULL)', COUNT(*)
FROM public.predictions WHERE cycle IS NULL OR cycle < 1
UNION ALL
SELECT 'predictions invalid innings (not 1/2)', COUNT(*)
FROM public.predictions WHERE innings IS NULL OR innings NOT IN (1, 2)
UNION ALL
SELECT 'ball_commentary invalid cycle (<1 or NULL)', COUNT(*)
FROM public.ball_commentary WHERE cycle IS NULL OR cycle < 1
UNION ALL
SELECT 'ball_commentary invalid innings (not 1/2)', COUNT(*)
FROM public.ball_commentary WHERE innings IS NULL OR innings NOT IN (1, 2)
UNION ALL
SELECT 'match_cycle_results invalid cycle (<1 or NULL)', COUNT(*)
FROM public.match_cycle_results WHERE cycle IS NULL OR cycle < 1
ORDER BY check_name;

-- H5: Current match summary reconciliation against current-cycle, current-innings balls
SELECT
    m.id AS match_id,
    m.current_cycle,
    m.current_innings,
    m.total_runs AS match_runs,
    COALESCE(SUM(b.total_runs), 0) AS ball_runs,
    m.wickets AS match_wickets,
    COALESCE(SUM(CASE WHEN b.wicket THEN 1 ELSE 0 END), 0) AS ball_wickets,
    m.legal_balls AS match_legal_balls,
    COALESCE(SUM(CASE WHEN b.legal_delivery THEN 1 ELSE 0 END), 0) AS ball_legal_balls,
    (
        COALESCE(m.total_runs, 0) = COALESCE(SUM(b.total_runs), 0)
        AND COALESCE(m.wickets, 0) = COALESCE(SUM(CASE WHEN b.wicket THEN 1 ELSE 0 END), 0)
        AND COALESCE(m.legal_balls, 0) = COALESCE(SUM(CASE WHEN b.legal_delivery THEN 1 ELSE 0 END), 0)
    ) AS is_reconciled
FROM public.matches AS m
LEFT JOIN public.balls AS b
  ON b.match_id = m.id
 AND b.cycle = m.current_cycle
 AND b.innings = m.current_innings
GROUP BY m.id, m.current_cycle, m.current_innings, m.total_runs, m.wickets, m.legal_balls
ORDER BY m.id;
