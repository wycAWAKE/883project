package com.example.springboot.service;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Opt-in integration coverage. Every test owns an isolated, disposable schema. */
@EnabledIfEnvironmentVariable(named = "M3_MYSQL_TEST_URL", matches = ".+")
class BookingOwnershipMySqlIntegrationTest {
    private Connection connection;
    private JdbcTemplate jdbc;
    private BookingService service;
    private String schema;

    @BeforeEach
    void setUp() throws Exception {
        connection = DriverManager.getConnection(System.getenv("M3_MYSQL_TEST_URL"),
                System.getenv("M3_MYSQL_TEST_USER"), System.getenv("M3_MYSQL_TEST_PASSWORD"));
        jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
        schema = "m3_ownership_test_" + UUID.randomUUID().toString().replace("-", "");
        jdbc.execute("CREATE DATABASE `" + schema + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
        connection.setCatalog(schema);
        jdbc.execute("CREATE TABLE student(username VARCHAR(50) PRIMARY KEY)");
        jdbc.execute("CREATE TABLE admin(username VARCHAR(50) PRIMARY KEY)");
        jdbc.execute("CREATE TABLE dorm_manager(username VARCHAR(50) PRIMARY KEY)");
        applyScript("smartcampus_m3.sql");
        service = new BookingService();
        ReflectionTestUtils.setField(service, "jdbc", jdbc);
    }

    @AfterEach
    void tearDown() throws Exception {
        if (connection == null) return;
        try {
            // Only the random schema created above can be removed.
            if (schema != null && schema.matches("m3_ownership_test_[0-9a-f]{32}")) {
                jdbc.execute("DROP DATABASE IF EXISTS `" + schema + "`");
            }
        } finally {
            connection.close();
        }
    }

    @Test
    void migrationBackfillsOnlyUniqueOwnersAndKeepsAmbiguousBookingsOccupied() throws Exception {
        // Reproduce the actual old schema, including its old username index.
        jdbc.execute("ALTER TABLE room_booking DROP INDEX idx_room_booking_account, DROP COLUMN account_id");
        jdbc.execute("CREATE INDEX idx_room_booking_owner ON room_booking(username, booking_date)");
        jdbc.update("INSERT INTO student VALUES ('unique'), ('shared')");
        jdbc.update("INSERT INTO admin VALUES ('shared')");
        LocalDate date = LocalDate.now(ZoneId.of("Asia/Shanghai")).plusDays(1);
        for (int i = 0; i < 3; i++) {
            jdbc.update("INSERT INTO room_booking(room_id, username, booking_date, time_slot) VALUES (1, ?, ?, ?)",
                    new String[]{"unique", "shared", "orphan"}[i], date, BookingService.TIME_SLOTS.get(i));
        }

        applyScript("m3_booking_owner_migration.sql");
        applyScript("m3_booking_owner_migration.sql");

        List<Map<String, Object>> rows = jdbc.queryForList("SELECT account_id, status FROM room_booking ORDER BY booking_id");
        assertEquals("stu:unique", rows.get(0).get("account_id"));
        assertNull(rows.get(1).get("account_id"));
        assertNull(rows.get(2).get("account_id"));
        assertEquals(3, jdbc.queryForObject("SELECT COUNT(*) FROM room_booking WHERE status = 'BOOKED'", Integer.class));
        assertEquals(0, service.listMine("stu:shared").size());
        assertEquals(0, service.listMine("admin:shared").size());
        assertThrows(IllegalArgumentException.class, () -> service.cancel("stu:shared", 2L));
        assertThrows(IllegalArgumentException.class, () -> service.create("admin:shared", 1L, date, BookingService.TIME_SLOTS.get(1)));

        // A verified manual binding survives reruns and restores normal ownership.
        jdbc.update("UPDATE room_booking SET account_id = 'admin:shared' WHERE booking_id = 2 AND account_id IS NULL");
        applyScript("m3_booking_owner_migration.sql");
        assertEquals(1, service.listMine("admin:shared").size());
        assertEquals(0, service.listMine("stu:shared").size());
        service.cancel("admin:shared", 2L);
        assertEquals("CANCELLED", jdbc.queryForObject("SELECT status FROM room_booking WHERE booking_id = 2", String.class));
    }

    @Test
    void sameNameRolesCannotReadOrCancelEachOthersBookingsAndOwnCancellationReleasesSlot() {
        LocalDate date = LocalDate.now(ZoneId.of("Asia/Shanghai")).plusDays(1);
        Map<String, Object> studentBooking = service.create("stu:shared", 1L, date, "09:00-10:00");
        service.create("admin:shared", 1L, date, "10:00-11:00");
        service.create("dormManager:shared", 1L, date, "11:00-12:00");
        Long bookingId = ((Number) studentBooking.get("bookingId")).longValue();

        assertEquals(1, service.listMine("stu:shared").size());
        assertEquals(1, service.listMine("admin:shared").size());
        assertEquals(1, service.listMine("dormManager:shared").size());
        assertThrows(IllegalArgumentException.class, () -> service.cancel("admin:shared", bookingId));
        assertThrows(IllegalArgumentException.class, () -> service.cancel("dormManager:shared", bookingId));
        assertEquals("BOOKED", jdbc.queryForObject("SELECT status FROM room_booking WHERE booking_id = ?", String.class, bookingId));

        service.cancel("stu:shared", bookingId);
        service.create("admin:shared", 1L, date, "09:00-10:00");
        assertEquals(1, service.listMine("stu:shared").size());
        assertEquals("CANCELLED", service.listMine("stu:shared").get(0).get("status"));
        assertEquals(2, service.listMine("admin:shared").size());
    }

    private void applyScript(String name) {
        Path path = Paths.get("..", "database", name);
        if (!path.toFile().exists()) path = Paths.get("database", name);
        ScriptUtils.executeSqlScript(connection, new FileSystemResource(path));
    }
}
