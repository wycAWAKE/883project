package com.example.springboot.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Map;

/** Keeps M3's schema deployable without copying a developer's local database. */
@Component
@ConditionalOnProperty(name = "smartcampus.m3.schema.enabled", havingValue = "true", matchIfMissing = true)
public class M3SchemaInitializer implements InitializingBean {
    private static final Logger log = LoggerFactory.getLogger(M3SchemaInitializer.class);
    private static final String OWNER_VERSION = "001_booking_account_owner";
    private final DataSource dataSource;

    public M3SchemaInitializer(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public void afterPropertiesSet() {
        // MySQL DDL, advisory locks, script variables and temporary tables must all
        // use this same physical connection, including when the pool has >1 connection.
        try (Connection connection = dataSource.getConnection()) {
            JdbcTemplate jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            String schema = connection.getCatalog();
            if (schema == null || schema.trim().isEmpty()) {
                throw new IllegalStateException("The datasource URL must select a database.");
            }
            // This is a dedicated startup connection, never an application
            // transaction. Persist the migration marker even for pools configured
            // with autoCommit=false; MySQL DDL already commits independently.
            if (!connection.getAutoCommit()) connection.setAutoCommit(true);
            String lockName = jdbc.queryForObject(
                    "SELECT CONCAT('m3-schema:', LEFT(SHA2(DATABASE(), 256), 54))", String.class);
            Integer acquired = jdbc.queryForObject("SELECT GET_LOCK(?, 30)", Integer.class, lockName);
            if (!Integer.valueOf(1).equals(acquired)) {
                throw new IllegalStateException("Timed out waiting for another M3 schema upgrade.");
            }
            try {
                initialize(connection, jdbc);
                log.info("M3 database schema is ready in {}", schema);
            } finally {
                try {
                    jdbc.queryForObject("SELECT RELEASE_LOCK(?)", Integer.class, lockName);
                } catch (Exception releaseFailure) {
                    log.warn("Could not release M3 schema lock.", releaseFailure);
                }
            }
        } catch (Exception failure) {
            // Stop startup with a useful cause instead of serving a booking page
            // whose queries will fail with a missing-table/column HTTP 500.
            throw new IllegalStateException("M3 database setup failed. Check the configured datasource and "
                    + "initialize the base student/admin/dorm_manager account tables first. The setup account needs "
                    + "CREATE, ALTER, INDEX, SELECT, INSERT, UPDATE and CREATE TEMPORARY TABLES permissions. "
                    + "See database/m3_booking_owner_migration.md for manual setup and diagnostics.", failure);
        }
    }

    private void initialize(Connection connection, JdbcTemplate jdbc) throws SQLException {
        Integer accountTables = jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.TABLES "
                + "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME IN ('student', 'admin', 'dorm_manager')", Integer.class);
        if (!Integer.valueOf(3).equals(accountTables)) {
            throw new IllegalStateException("Missing base account tables: student, admin and dorm_manager are all required. "
                    + "Do not infer booking ownership from an incomplete set of roles.");
        }

        applyScript(connection, "smartcampus_m3.sql");
        jdbc.execute("CREATE TABLE IF NOT EXISTS m3_schema_history ("
                + "version VARCHAR(80) NOT NULL PRIMARY KEY, "
                + "installed_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP"
                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci");

        Integer applied = jdbc.queryForObject("SELECT COUNT(*) FROM m3_schema_history WHERE version = ?",
                Integer.class, OWNER_VERSION);
        if (Integer.valueOf(0).equals(applied)) {
            applyScript(connection, "m3_booking_owner_migration.sql");
        }

        // Validate the columns used by the live API even when a migration was
        // previously recorded. Unsupported/partial schemas fail during startup.
        jdbc.queryForList("SELECT room_id, room_code, room_name, capacity, active FROM campus_room WHERE 1 = 0");
        jdbc.queryForList("SELECT booking_id, room_id, account_id, username, booking_date, time_slot, status, "
                + "created_at, cancelled_at, occupied_slot FROM room_booking WHERE 1 = 0");
        validateOccupancyConstraint(jdbc);
        if (Integer.valueOf(0).equals(applied)) {
            // Record success only after validation. An ambiguous legacy booking
            // must not change owners when a same-name account is later removed.
            jdbc.update("INSERT INTO m3_schema_history(version) VALUES (?)", OWNER_VERSION);
        }
        Integer unresolved = jdbc.queryForObject(
                "SELECT COUNT(*) FROM room_booking WHERE account_id IS NULL AND status = 'BOOKED'", Integer.class);
        if (unresolved != null && unresolved > 0) {
            log.warn("M3 has {} active legacy booking(s) without a verified owner. Their slots remain occupied. "
                    + "Review database/m3_booking_owner_migration.md before completing the upgrade.", unresolved);
        }
    }

    private void validateOccupancyConstraint(JdbcTemplate jdbc) {
        Map<String, Object> column = jdbc.queryForMap("SELECT EXTRA, GENERATION_EXPRESSION "
                + "FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() "
                + "AND TABLE_NAME = 'room_booking' AND COLUMN_NAME = 'occupied_slot'");
        String expression = normalizeGenerationExpression(String.valueOf(column.get("GENERATION_EXPRESSION")));
        String expected = "casewhenstatus='BOOKED'thenconcatroom_id,':',booking_date,':',time_slotelsenullend";
        Integer uniqueKeys = jdbc.queryForObject("SELECT COUNT(*) FROM ("
                + "SELECT INDEX_NAME FROM information_schema.STATISTICS "
                + "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'room_booking' GROUP BY INDEX_NAME "
                + "HAVING MAX(NON_UNIQUE) = 0 AND COUNT(*) = 1 "
                + "AND MAX(COLUMN_NAME) = 'occupied_slot' AND MAX(SUB_PART) IS NULL"
                + ") occupied_keys", Integer.class);
        if (!String.valueOf(column.get("EXTRA")).contains("STORED GENERATED")
                || !expected.equals(expression) || uniqueKeys == null || uniqueKeys < 1) {
            throw new IllegalStateException("M3 room_booking.occupied_slot must be the expected STORED GENERATED "
                    + "active-slot expression with a single-column, full-length UNIQUE index. "
                    + "Repair the schema explicitly; existing bookings have not been removed or cancelled.");
        }
    }

    // MySQL adds backticks, parentheses and charset introducers when storing
    // expressions. Normalize syntax only: changing literal content can turn an
    // expression that never occupies a slot into a false positive.
    static String normalizeGenerationExpression(String sql) {
        // Some MySQL 8 / session SQL-mode combinations expose metadata with
        // every quote delimiter backslash-escaped. Decode that representation
        // only when there are no ordinary quote delimiters in the expression.
        boolean escapedQuote = false;
        boolean ordinaryQuote = false;
        for (int i = 0; i < sql.length(); i++) {
            if (sql.charAt(i) == '\'') {
                if (i > 0 && sql.charAt(i - 1) == '\\') escapedQuote = true;
                else ordinaryQuote = true;
            }
        }
        if (escapedQuote && !ordinaryQuote) sql = sql.replace("\\'", "'");
        StringBuilder normalized = new StringBuilder();
        for (int i = 0; i < sql.length(); i++) {
            char ch = sql.charAt(i);
            if (ch == '\'') {
                normalized.append(ch);
                while (++i < sql.length()) {
                    char literal = sql.charAt(i);
                    normalized.append(literal);
                    if (literal == '\\' && i + 1 < sql.length()) {
                        normalized.append(sql.charAt(++i));
                    } else if (literal == '\'') {
                        if (i + 1 < sql.length() && sql.charAt(i + 1) == '\'') {
                            normalized.append(sql.charAt(++i));
                        } else {
                            break;
                        }
                    }
                }
            } else if (ch == '_') {
                int end = i + 1;
                while (end < sql.length() && Character.isLetterOrDigit(sql.charAt(end))) end++;
                if (end > i + 1 && end < sql.length() && sql.charAt(end) == '\'') {
                    i = end - 1; // Ignore an outside-literal _utf8mb4-style introducer.
                } else {
                    normalized.append(ch);
                }
            } else if (ch != '`' && ch != '(' && ch != ')' && !Character.isWhitespace(ch)) {
                normalized.append(Character.toLowerCase(ch));
            }
        }
        return normalized.toString();
    }

    private void applyScript(Connection connection, String name) {
        ScriptUtils.executeSqlScript(connection, new EncodedResource(
                new ClassPathResource("db/m3/" + name), StandardCharsets.UTF_8));
    }
}
