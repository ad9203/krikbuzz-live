-- Phase 1: Neon PostgreSQL Schema Audit (READ-ONLY)
-- Run these queries in the Neon SQL Editor before introducing Flyway
-- or changing spring.jpa.hibernate.ddl-auto from 'update' to 'validate'.

-- 1. Inspect columns, types, nullability, and defaults for matches and balls
SELECT
    table_name,
    ordinal_position,
    column_name,
    data_type,
    character_maximum_length,
    is_nullable,
    column_default
FROM information_schema.columns
WHERE table_schema = 'public'
  AND table_name IN ('matches', 'balls')
ORDER BY table_name, ordinal_position;

-- 2. Inspect primary keys, unique constraints, and foreign keys
SELECT
    tc.table_name,
    tc.constraint_name,
    tc.constraint_type,
    kcu.column_name,
    ccu.table_name AS foreign_table_name,
    ccu.column_name AS foreign_column_name
FROM information_schema.table_constraints AS tc
LEFT JOIN information_schema.key_column_usage AS kcu
  ON tc.constraint_name = kcu.constraint_name
 AND tc.table_schema = kcu.table_schema
LEFT JOIN information_schema.constraint_column_usage AS ccu
  ON ccu.constraint_name = tc.constraint_name
 AND ccu.table_schema = tc.table_schema
WHERE tc.table_schema = 'public'
  AND tc.table_name IN ('matches', 'balls')
ORDER BY tc.table_name, tc.constraint_type, tc.constraint_name, kcu.ordinal_position;

-- 3. Inspect indexes
SELECT tablename, indexname, indexdef
FROM pg_indexes
WHERE schemaname = 'public'
  AND tablename IN ('matches', 'balls')
ORDER BY tablename, indexname;

-- 4. Check for orphan ball rows (must be 0 before enforcing fk_balls_match)
SELECT b.id, b.match_id, b.seq
FROM balls b
LEFT JOIN matches m ON m.id = b.match_id
WHERE m.id IS NULL;

-- 5. Compare match summaries vs persisted ball totals (current innings)
SELECT
    m.id,
    m.current_innings,
    m.total_runs AS match_runs,
    COALESCE(SUM(b.total_runs), 0) AS ball_runs,
    m.wickets AS match_wickets,
    COALESCE(SUM(CASE WHEN b.wicket THEN 1 ELSE 0 END), 0) AS ball_wickets,
    m.legal_balls AS match_legal_balls,
    COALESCE(SUM(CASE WHEN b.legal_delivery THEN 1 ELSE 0 END), 0) AS ball_legal_balls
FROM matches m
LEFT JOIN balls b
  ON b.match_id = m.id
 AND b.innings = m.current_innings
GROUP BY m.id, m.current_innings, m.total_runs, m.wickets, m.legal_balls
ORDER BY m.id;

-- Optional manual repair (same logic performed automatically by DataInitializer/MatchService.reconcileAllMatches):
-- UPDATE matches m
-- SET
--     total_runs = sub.runs,
--     wickets = sub.wkts,
--     legal_balls = sub.legal_balls
-- FROM (
--     SELECT
--         m2.id,
--         COALESCE(SUM(b.total_runs), 0) AS runs,
--         COALESCE(SUM(CASE WHEN b.wicket THEN 1 ELSE 0 END), 0) AS wkts,
--         COALESCE(SUM(CASE WHEN b.legal_delivery THEN 1 ELSE 0 END), 0) AS legal_balls
--     FROM matches m2
--     LEFT JOIN balls b
--       ON b.match_id = m2.id
--      AND b.innings = m2.current_innings
--     GROUP BY m2.id
-- ) sub
-- WHERE m.id = sub.id
--   AND (m.total_runs <> sub.runs OR m.wickets <> sub.wkts OR m.legal_balls <> sub.legal_balls);
