package krikbuzz_backend.migration;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.api.MigrationInfoService;
import org.hibernate.cfg.AvailableSettings;
import org.junit.jupiter.api.Test;
import org.springframework.boot.hibernate.SpringImplicitNamingStrategy;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Offline verification of Flyway V1 and V2 migrations using disposable H2 (MODE=PostgreSQL) databases.
 *
 * Scope limitation:
 * - H2 validates portable DDL, constraint enforcement, Flyway baseline/migrate ordering,
 *   row preservation, identity advancement, and Hibernate ddl-auto=validate compatibility.
 * - Real PostgreSQL 18.7-specific behavior (pg_constraint contype='n', canonical ANY(ARRAY[...])
 *   CHECK deparse, pg_sequences catalog metadata, and Neon branch baseline cutover) MUST still be
 *   verified separately on a disposable PostgreSQL 18.7 / Neon staging branch.
 */
class FlywayMigrationVerificationTest {

    private static final Set<String> EXPECTED_TABLES = Set.of(
            "matches",
            "balls",
            "users",
            "role_change_audits",
            "predictions",
            "chat_messages",
            "ball_commentary",
            "match_cycle_results"
    );

    private DataSource newDisposableH2(String prefix) {
        String dbName = prefix + "_" + UUID.randomUUID().toString().replace("-", "");
        DriverManagerDataSource ds = new DriverManagerDataSource();
        ds.setDriverClassName("org.h2.Driver");
        ds.setUrl("jdbc:h2:mem:" + dbName
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1");
        ds.setUsername("sa");
        ds.setPassword("");
        return ds;
    }

    @Test
    void scenarioA_freshDatabaseAppliesV1AndV2AndPassesHibernateValidate() throws Exception {
        DataSource ds = newDisposableH2("flyway_fresh");

        Flyway flyway = Flyway.configure()
                .dataSource(ds)
                .locations("classpath:db/migration")
                .baselineOnMigrate(false)
                .schemas("public")
                .load();

        var result = flyway.migrate();
        assertEquals(2, result.migrationsExecuted, "Expected V1 and V2 to execute on fresh DB");
        assertEquals("2", result.targetSchemaVersion);

        try (Connection conn = ds.getConnection(); Statement stmt = conn.createStatement()) {
            // Verify all 8 tables and exact 92 column count
            Set<String> tables = new TreeSet<>();
            try (ResultSet rs = stmt.executeQuery(
                    "SELECT table_name FROM information_schema.tables "
                            + "WHERE table_schema = 'public' AND table_name <> 'flyway_schema_history'")) {
                while (rs.next()) {
                    tables.add(rs.getString(1));
                }
            }
            assertEquals(new TreeSet<>(EXPECTED_TABLES), tables);

            int totalColumns;
            try (ResultSet rs = stmt.executeQuery(
                    "SELECT COUNT(*) FROM information_schema.columns "
                            + "WHERE table_schema = 'public' AND table_name <> 'flyway_schema_history'")) {
                assertTrue(rs.next());
                totalColumns = rs.getInt(1);
            }
            assertEquals(92, totalColumns);

            // Seed synthetic rows (no real Neon data)
            stmt.executeUpdate(
                    "INSERT INTO public.matches (id, status, team_a, team_b, current_cycle, current_innings, total_runs, wickets, legal_balls, created_at) "
                            + "VALUES ('demo', 'LIVE', 'India', 'Australia', 1, 1, 0, 0, 0, TIMESTAMP '2026-12-25 20:00:00')"
            );
            stmt.executeUpdate(
                    "INSERT INTO public.users (created_at, email, name, password_hash, role) "
                            + "VALUES (TIMESTAMP '2026-12-25 20:00:00', 'synthetic@example.com', 'Synthetic Fan', '$2a$10$syntheticplaceholderhash00000000000000000000000000000', 'FAN')"
            );

            // Verify VOID is permitted after V2
            stmt.executeUpdate(
                    "INSERT INTO public.predictions (bucket, created_at, cycle, innings, match_id, over_number, points, status, user_id) "
                            + "VALUES ('0-5', TIMESTAMP '2026-12-25 20:01:00', 1, 1, 'demo', 0, 0, 'VOID', 1)"
            );
            stmt.executeUpdate(
                    "INSERT INTO public.predictions (bucket, created_at, cycle, innings, match_id, over_number, points, status, user_id) "
                            + "VALUES ('6-10', TIMESTAMP '2026-12-25 20:01:00', 1, 1, 'demo', 1, 0, 'PENDING', 1)"
            );

            // Invalid status must still fail check constraint
            assertThrows(SQLException.class, () -> stmt.executeUpdate(
                    "INSERT INTO public.predictions (bucket, created_at, cycle, innings, match_id, over_number, points, status, user_id) "
                            + "VALUES ('11+', TIMESTAMP '2026-12-25 20:01:00', 1, 1, 'demo', 2, 0, 'CANCELLED', 1)"
            ));

            // Identity auto-generated IDs work
            try (ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM public.predictions WHERE status = 'VOID'")) {
                assertTrue(rs.next());
                assertEquals(1, rs.getInt(1));
            }
        }

        // Verify Hibernate EntityManagerFactory accepts the Flyway-created schema with ddl-auto=validate
        LocalContainerEntityManagerFactoryBean emf = new LocalContainerEntityManagerFactoryBean();
        emf.setDataSource(ds);
        emf.setPackagesToScan("krikbuzz_backend.entity");
        HibernateJpaVendorAdapter adapter = new HibernateJpaVendorAdapter();
        emf.setJpaVendorAdapter(adapter);
        Map<String, Object> props = new HashMap<>();
        props.put(AvailableSettings.HBM2DDL_AUTO, "validate");
        props.put(AvailableSettings.DEFAULT_SCHEMA, "public");
        props.put(AvailableSettings.IMPLICIT_NAMING_STRATEGY, SpringImplicitNamingStrategy.class.getName());
        emf.setJpaPropertyMap(props);
        try {
            emf.afterPropertiesSet();
        } finally {
            emf.destroy();
        }
    }

    @Test
    void scenarioB_existingSchemaBaselineSkipsV1RunsV2AndPreservesRecords() throws Exception {
        DataSource ds = newDisposableH2("flyway_baseline");

        try (Connection conn = ds.getConnection(); Statement stmt = conn.createStatement()) {
            // Simulate existing pre-V2 Neon schema using Spring's real SQL script parser
            ScriptUtils.executeSqlScript(conn, new ClassPathResource("db/migration/V1__baseline_schema.sql"));

            // Insert synthetic pre-existing rows (note: IST wall-clock timestamp)
            stmt.executeUpdate(
                    "INSERT INTO public.matches (id, status, team_a, team_b, current_cycle, current_innings, total_runs, wickets, legal_balls, created_at) "
                            + "VALUES ('demo', 'LIVE', 'India', 'Australia', 1, 1, 7, 0, 4, TIMESTAMP '2026-12-25 18:15:30')"
            );
            stmt.executeUpdate(
                    "INSERT INTO public.users (created_at, email, name, password_hash, role) "
                            + "VALUES (TIMESTAMP '2026-12-25 18:15:30', 'existing@example.com', 'Existing Fan', '$2a$10$syntheticplaceholderhash00000000000000000000000000000', 'FAN')"
            );
            stmt.executeUpdate(
                    "INSERT INTO public.predictions (bucket, created_at, cycle, innings, match_id, over_number, points, status, user_id) "
                            + "VALUES ('6-10', TIMESTAMP '2026-12-25 18:16:00', 1, 1, 'demo', 0, 0, 'PENDING', 1)"
            );

            // Confirm V1 legacy constraint rejects VOID before V2 runs
            assertThrows(SQLException.class, () -> stmt.executeUpdate(
                    "INSERT INTO public.predictions (bucket, created_at, cycle, innings, match_id, over_number, points, status, user_id) "
                            + "VALUES ('0-5', TIMESTAMP '2026-12-25 18:16:05', 1, 1, 'demo', 1, 0, 'VOID', 1)"
            ));
        }

        // Explicitly baseline at version 1 WITHOUT executing V1, then migrate V2
        Flyway flyway = Flyway.configure()
                .dataSource(ds)
                .locations("classpath:db/migration")
                .baselineVersion("1")
                .baselineOnMigrate(false)
                .schemas("public")
                .load();

        flyway.baseline();
        var migrateResult = flyway.migrate();
        assertEquals(1, migrateResult.migrationsExecuted, "Expected ONLY V2 to execute after baseline at V1");
        assertEquals("2", migrateResult.targetSchemaVersion);

        MigrationInfoService info = flyway.info();
        assertEquals(2, info.applied().length);
        assertEquals("1", info.applied()[0].getVersion().getVersion());
        assertEquals("2", info.applied()[1].getVersion().getVersion());

        try (Connection conn = ds.getConnection(); Statement stmt = conn.createStatement()) {
            // Existing synthetic row and exact IST wall-clock timestamp remain intact
            try (ResultSet rs = stmt.executeQuery(
                    "SELECT created_at, total_runs, legal_balls FROM public.matches WHERE id = 'demo'")) {
                assertTrue(rs.next());
                assertEquals(LocalDateTime.of(2026, 12, 25, 18, 15, 30), rs.getTimestamp(1).toLocalDateTime());
                assertEquals(7, rs.getInt(2));
                assertEquals(4, rs.getInt(3));
            }
            try (ResultSet rs = stmt.executeQuery(
                    "SELECT id, status, created_at FROM public.predictions WHERE over_number = 0")) {
                assertTrue(rs.next());
                assertEquals(1L, rs.getLong(1));
                assertEquals("PENDING", rs.getString(2));
                assertEquals(Timestamp.valueOf(LocalDateTime.of(2026, 12, 25, 18, 16, 0)), rs.getTimestamp(3));
            }

            // V2 permits VOID and identity sequence continues cleanly (next id > 1)
            stmt.executeUpdate(
                    "INSERT INTO public.predictions (bucket, created_at, cycle, innings, match_id, over_number, points, status, user_id) "
                            + "VALUES ('0-5', TIMESTAMP '2026-12-25 18:17:00', 1, 1, 'demo', 1, 0, 'VOID', 1)"
            );
            try (ResultSet rs = stmt.executeQuery(
                    "SELECT id FROM public.predictions WHERE status = 'VOID'")) {
                assertTrue(rs.next());
                assertTrue(rs.getLong(1) > 1L, "Identity sequence must advance beyond pre-existing row id");
            }

            // Invalid status still rejected
            assertThrows(SQLException.class, () -> stmt.executeUpdate(
                    "INSERT INTO public.predictions (bucket, created_at, cycle, innings, match_id, over_number, points, status, user_id) "
                            + "VALUES ('11+', TIMESTAMP '2026-12-25 18:17:05', 1, 1, 'demo', 2, 0, 'BAD_STATUS', 1)"
            ));
        }
    }

    @Test
    void v2FailsLoudlyWhenExpectedConstraintIsMissing() throws Exception {
        DataSource ds = newDisposableH2("flyway_missing_constraint");
        try (Connection conn = ds.getConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute("CREATE TABLE public.predictions (id bigint GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, status varchar(20) NOT NULL)");
        }

        Flyway flyway = Flyway.configure()
                .dataSource(ds)
                .locations("classpath:db/migration")
                .baselineVersion("1")
                .baselineOnMigrate(false)
                .schemas("public")
                .load();
        flyway.baseline();

        assertThrows(FlywayException.class, flyway::migrate);
    }
}
