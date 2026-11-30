package com.example.springboot.config;

import com.example.springboot.service.BookingService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.util.StreamUtils;

import javax.sql.DataSource;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Exercises real startup DDL in private disposable schemas, never the application database. */
@EnabledIfEnvironmentVariable(named = "M3_MYSQL_TEST_URL", matches = ".+")
class M3SchemaInitializerMySqlIntegrationTest {
    private static final String OWNER_VERSION = "001_booking_account_owner";
    private Connection connection;
    private DataSource dataSource;
    private JdbcTemplate jdbc;
    private String schema;

    @BeforeEach
    void setUp() throws Exception {
        connection = DriverManager.getConnection(System.getenv("M3_MYSQL_TEST_URL"),
                System.getenv("M3_MYSQL_TEST_USER"), System.getenv("M3_MYSQL_TEST_PASSWORD"));
        dataSource = new SingleConnectionDataSource(connection, true);
        jdbc = new JdbcTemplate(dataSource);
        schema = "m3_initializer_test_" + UUID.randomUUID().toString().replace("-", "");
        jdbc.execute("CREATE DATABASE `" + schema + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
        connection.setCatalog(schema);
        jdbc.execute("CREATE TABLE student(username VARCHAR(50) PRIMARY KEY)");
        jdbc.execute("CREATE TABLE admin(username VARCHAR(50) PRIMARY KEY)");
        jdbc.execute("CREATE TABLE dorm_manager(username VARCHAR(50) PRIMARY KEY)");
    }

    @AfterEach
    void tearDown() throws Exception {
        if (connection == null) return;
        try {
            // The identifier is generated locally, checked, and cannot name the business database.
            if (schema != null && schema.matches("m3_initializer_test_[0-9a-f]{32}")) {
                jdbc.execute("DROP DATABASE IF EXISTS `" + schema + "`");
            }
        } finally {
            connection.close();
        }
    }

    @Test
    void classpathContainsBothReadableSqlResources() throws Exception {
        for (String script : new String[]{"smartcampus_m3.sql", "m3_booking_owner_migration.sql", "m3_booking_enhancements_migration.sql", "m3_seat_lifecycle_migration.sql"}) {
            ClassPathResource resource = new ClassPathResource("db/m3/" + script);
            assertTrue(resource.exists(), "Missing packaged SQL resource: " + resource.getPath());
            try (InputStream input = resource.getInputStream()) {
                String sql = StreamUtils.copyToString(input, StandardCharsets.UTF_8);
                assertTrue(sql.contains("room_booking"), "The packaged script should contain the real booking DDL");
                assertTrue(sql.contains("account_id"), "The packaged script should contain the owner schema");
            }
        }
    }

    @Test
    void firstStartupCreatesM3TablesAndSupportsBookingCancellationAndRebooking() throws Exception {
        assertFalse(tableExists("campus_room"));
        assertFalse(tableExists("room_booking"));
        jdbc.update("INSERT INTO student VALUES ('fresh')");

        initialize();

        assertTrue(tableExists("campus_room"));
        assertTrue(tableExists("room_booking"));
        assertEquals(3, jdbc.queryForObject("SELECT COUNT(*) FROM campus_room", Integer.class));
        assertOwnerSchemaAndVersion();
        BookingService service = service();
        Long roomId = roomId("LIB-101");
        LocalDate date = tomorrow();
        Map<String, Object> booking = service.create("stu:fresh", roomId, date, "09:00-10:00");
        Long bookingId = ((Number) booking.get("bookingId")).longValue();

        assertEquals(1, service.listMine("stu:fresh").size());
        assertEquals("stu:fresh", jdbc.queryForObject("SELECT account_id FROM room_booking WHERE booking_id = ?", String.class, bookingId));
        assertThrows(IllegalArgumentException.class, () -> service.cancel("admin:fresh", bookingId));
        service.cancel("stu:fresh", bookingId);
        assertEquals("CANCELLED", service.listMine("stu:fresh").get(0).get("status"));
        service.create("stu:fresh", roomId, date, "09:00-10:00");
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM room_booking WHERE status = 'BOOKED'", Integer.class));
    }

    @Test
    void oldSchemaUpgradeBindsOnlyUniqueOwnersAndPreservesAmbiguityAndManualBindings() throws Exception {
        createLegacyM3Tables();
        jdbc.update("INSERT INTO student VALUES ('unique-student'), ('shared')");
        jdbc.update("INSERT INTO admin VALUES ('unique-admin'), ('shared')");
        jdbc.update("INSERT INTO dorm_manager VALUES ('unique-manager')");
        Long roomId = roomId("LIB-101");
        String[] users = {"unique-student", "unique-admin", "unique-manager", "shared", "orphan"};
        for (int i = 0; i < users.length; i++) {
            jdbc.update("INSERT INTO room_booking(room_id, username, booking_date, time_slot) VALUES (?, ?, ?, ?)",
                    roomId, users[i], tomorrow(), BookingService.TIME_SLOTS.get(i));
        }
        List<Map<String, Object>> before = originalBookingColumns();

        initialize();

        assertOwnerSchemaAndVersion();
        assertEquals(before, originalBookingColumns(), "Upgrade must preserve every original booking field and occupied slot");
        assertEquals("stu:unique-student", accountFor("unique-student"));
        assertEquals("admin:unique-admin", accountFor("unique-admin"));
        assertEquals("dormManager:unique-manager", accountFor("unique-manager"));
        assertNull(accountFor("shared"));
        assertNull(accountFor("orphan"));
        assertEquals(5, jdbc.queryForObject("SELECT COUNT(*) FROM room_booking WHERE status = 'BOOKED'", Integer.class));
        assertEquals(0, service().listMine("stu:shared").size());
        assertEquals(0, service().listMine("admin:shared").size());
        assertThrows(IllegalArgumentException.class,
                () -> service().create("stu:shared", roomId, tomorrow(), BookingService.TIME_SLOTS.get(3)));

        jdbc.update("UPDATE room_booking SET account_id = 'admin:shared' WHERE username = 'shared' AND account_id IS NULL");
        initialize();
        assertEquals("admin:shared", accountFor("shared"));
        assertEquals(1, service().listMine("admin:shared").size());
        assertEquals(before, originalBookingColumns());
    }

    @Test
    void restartPreservesRoomConfigurationBookingsAndUnresolvedOwnersAfterAccountDeletion() throws Exception {
        createLegacyM3Tables();
        jdbc.update("INSERT INTO student VALUES ('shared')");
        jdbc.update("INSERT INTO admin VALUES ('shared')");
        jdbc.update("INSERT INTO room_booking(room_id, username, booking_date, time_slot) VALUES (?, 'shared', ?, '09:00-10:00')",
                roomId("LIB-101"), tomorrow());
        initialize();
        assertNull(accountFor("shared"));

        jdbc.update("UPDATE campus_room SET room_name = 'Operator configured room', capacity = 17, active = 0 WHERE room_code = 'LIB-101'");
        jdbc.update("INSERT INTO campus_room(room_code, room_name, capacity, active) VALUES ('CUSTOM-900', 'Custom room', 23, 0)");
        jdbc.update("DELETE FROM campus_room WHERE room_code = 'LIB-102'");
        jdbc.update("DELETE FROM admin WHERE username = 'shared'");
        Map<String, Object> configuredRoom = jdbc.queryForMap("SELECT * FROM campus_room WHERE room_code = 'LIB-101'");
        Map<String, Object> customRoom = jdbc.queryForMap("SELECT * FROM campus_room WHERE room_code = 'CUSTOM-900'");
        List<Map<String, Object>> bookings = jdbc.queryForList("SELECT * FROM room_booking ORDER BY booking_id");

        initialize();
        initialize();

        assertEquals(configuredRoom, jdbc.queryForMap("SELECT * FROM campus_room WHERE room_code = 'LIB-101'"));
        assertEquals(customRoom, jdbc.queryForMap("SELECT * FROM campus_room WHERE room_code = 'CUSTOM-900'"));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM campus_room WHERE room_code = 'LIB-102'", Integer.class),
                "A room deliberately deleted by the operator must not be recreated on restart");
        assertEquals(3, jdbc.queryForObject("SELECT COUNT(*) FROM campus_room", Integer.class));
        assertEquals(bookings, jdbc.queryForList("SELECT * FROM room_booking ORDER BY booking_id"));
        assertNull(accountFor("shared"), "Deleting one same-name role later cannot establish the historical creator");
        assertEquals(1, installedVersionCount());
    }

    @Test
    void anExistingCustomRoomTableDoesNotReceiveDemoRoomsOnFirstInitializerRun() throws Exception {
        jdbc.execute("CREATE TABLE campus_room (room_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, room_code VARCHAR(30) NOT NULL UNIQUE, room_name VARCHAR(100) NOT NULL, capacity INT NOT NULL DEFAULT 1, active TINYINT(1) NOT NULL DEFAULT 1) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci");
        jdbc.update("INSERT INTO campus_room(room_code, room_name, capacity, active) VALUES ('CUSTOM-ONLY', 'Existing configured room', 17, 0)");
        List<Map<String, Object>> rooms = jdbc.queryForList("SELECT * FROM campus_room ORDER BY room_id");

        initialize();
        initialize();

        assertEquals(rooms, jdbc.queryForList("SELECT * FROM campus_room ORDER BY room_id"));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM campus_room WHERE room_code IN ('LIB-101', 'LIB-102', 'ENG-201')", Integer.class));
        assertOwnerSchemaAndVersion();
    }

    @Test
    void partiallyUpgradedSchemaKeepsManualOwnerAndAddsMissingAccountIndex() throws Exception {
        createLegacyM3Tables();
        jdbc.execute("ALTER TABLE room_booking ADD COLUMN account_id VARCHAR(80) NULL AFTER room_id");
        jdbc.update("INSERT INTO student VALUES ('manual')");
        jdbc.update("INSERT INTO admin VALUES ('manual')");
        jdbc.update("INSERT INTO room_booking(room_id, username, account_id, booking_date, time_slot) VALUES (?, 'manual', 'admin:manual', ?, '09:00-10:00')",
                roomId("LIB-101"), tomorrow());
        List<Map<String, Object>> bookings = jdbc.queryForList("SELECT * FROM room_booking ORDER BY booking_id");

        initialize();

        assertOwnerSchemaAndVersion();
        assertEquals("admin:manual", accountFor("manual"));
        assertEquals(bookings, jdbc.queryForList("SELECT * FROM room_booking ORDER BY booking_id"));
    }

    @Test
    void missingOccupiedSlotUniqueConstraintFailsWithoutChangingExistingBookings() throws Exception {
        initializeAndBook();
        jdbc.execute("ALTER TABLE room_booking DROP INDEX uk_room_booking_occupied_slot");
        List<Map<String, Object>> bookings = jdbc.queryForList("SELECT * FROM room_booking ORDER BY booking_id");

        Exception error = assertThrows(Exception.class, this::initialize);

        assertTrue(allMessages(error).contains("occupied_slot"), allMessages(error));
        assertEquals(bookings, jdbc.queryForList("SELECT * FROM room_booking ORDER BY booking_id"));
        assertEquals(1, installedVersionCount());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'room_booking' AND NON_UNIQUE = 0 AND COLUMN_NAME = 'occupied_slot'", Integer.class),
                "Validation should report the incompatible schema without silently rebuilding its constraints");
    }

    @Test
    void ordinaryOccupiedSlotColumnCannotMasqueradeAsTheStoredGeneratedGuard() throws Exception {
        initializeAndBook();
        jdbc.execute("ALTER TABLE room_booking DROP INDEX uk_room_booking_occupied_slot, DROP COLUMN occupied_slot");
        jdbc.execute("ALTER TABLE room_booking ADD COLUMN occupied_slot VARCHAR(100) NULL");
        jdbc.update("UPDATE room_booking SET occupied_slot = CONCAT(room_id, ':', booking_date, ':', time_slot) WHERE status = 'BOOKED'");
        jdbc.execute("CREATE UNIQUE INDEX uk_room_booking_occupied_slot ON room_booking(occupied_slot)");
        List<Map<String, Object>> bookings = jdbc.queryForList("SELECT * FROM room_booking ORDER BY booking_id");

        Exception error = assertThrows(Exception.class, this::initialize);

        assertTrue(allMessages(error).contains("occupied_slot"), allMessages(error));
        assertEquals(bookings, jdbc.queryForList("SELECT * FROM room_booking ORDER BY booking_id"));
        assertEquals(1, installedVersionCount());
        assertFalse(jdbc.queryForObject("SELECT EXTRA FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'room_booking' AND COLUMN_NAME = 'occupied_slot'", String.class).contains("GENERATED"));
    }

    @Test
    void incorrectGeneratedExpressionFailsWithoutChangingExistingBookings() throws Exception {
        initializeAndBook();
        jdbc.execute("ALTER TABLE room_booking DROP INDEX uk_room_booking_occupied_slot, DROP COLUMN occupied_slot");
        jdbc.execute("ALTER TABLE room_booking ADD COLUMN occupied_slot VARCHAR(100) GENERATED ALWAYS AS (CASE WHEN status = 'BOOKED' THEN CONCAT('incorrect:', room_id, ':', booking_date, ':', time_slot) ELSE NULL END) STORED");
        jdbc.execute("CREATE UNIQUE INDEX uk_room_booking_occupied_slot ON room_booking(occupied_slot)");
        List<Map<String, Object>> bookings = jdbc.queryForList("SELECT * FROM room_booking ORDER BY booking_id");
        String expression = jdbc.queryForObject("SELECT GENERATION_EXPRESSION FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'room_booking' AND COLUMN_NAME = 'occupied_slot'", String.class);

        Exception error = assertThrows(Exception.class, this::initialize);

        assertTrue(allMessages(error).contains("occupied_slot"), allMessages(error));
        assertEquals(bookings, jdbc.queryForList("SELECT * FROM room_booking ORDER BY booking_id"));
        assertEquals(expression, jdbc.queryForObject("SELECT GENERATION_EXPRESSION FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'room_booking' AND COLUMN_NAME = 'occupied_slot'", String.class));
        assertEquals(1, installedVersionCount());
    }

    @Test
    void equivalentFullLengthSingleColumnUniqueIndexCanHaveAnOperatorChosenName() throws Exception {
        initializeAndBook();
        jdbc.execute("ALTER TABLE room_booking DROP INDEX uk_room_booking_occupied_slot, ADD UNIQUE INDEX operator_slot_guard(occupied_slot)");
        List<Map<String, Object>> bookings = jdbc.queryForList("SELECT * FROM room_booking ORDER BY booking_id");

        initialize();

        assertEquals(bookings, jdbc.queryForList("SELECT * FROM room_booking ORDER BY booking_id"));
        assertEquals(1, installedVersionCount());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "CREATE UNIQUE INDEX partial_slot_guard ON room_booking(occupied_slot(25))",
            "CREATE UNIQUE INDEX composite_slot_guard ON room_booking(occupied_slot, booking_id)"
    })
    void prefixAndCompositeUniqueIndicesDoNotReplaceTheFullSingleColumnGuard(String incompatibleIndex) throws Exception {
        initializeAndBook();
        jdbc.execute("ALTER TABLE room_booking DROP INDEX uk_room_booking_occupied_slot");
        jdbc.execute(incompatibleIndex);
        List<Map<String, Object>> bookings = jdbc.queryForList("SELECT * FROM room_booking ORDER BY booking_id");

        Exception error = assertThrows(Exception.class, this::initialize);

        assertTrue(allMessages(error).contains("occupied_slot"), allMessages(error));
        assertEquals(bookings, jdbc.queryForList("SELECT * FROM room_booking ORDER BY booking_id"));
        assertEquals(1, installedVersionCount());
    }

    @Test
    void startupWithAutoCommitDisabledCommitsMigrationHistoryForOtherConnections() throws Exception {
        try (Connection startup = openSchemaConnection(); Connection observer = openSchemaConnection()) {
            startup.setAutoCommit(false);
            new M3SchemaInitializer(new SingleConnectionDataSource(startup, true)).afterPropertiesSet();

            JdbcTemplate observerJdbc = new JdbcTemplate(new SingleConnectionDataSource(observer, true));
            assertEquals(1, observerJdbc.queryForObject("SELECT COUNT(*) FROM m3_schema_history WHERE version = ?", Integer.class, OWNER_VERSION),
                    "The installed migration marker must be committed and visible beyond the startup connection");
            assertEquals(3, observerJdbc.queryForObject("SELECT COUNT(*) FROM campus_room", Integer.class));
            assertOwnerSchemaAndVersion();
        }
    }

    @Test
    void independentPhysicalConnectionsCanInitializeTheSameSchemaConcurrently() throws Exception {
        ExecutorService starters = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try (Connection firstConnection = openSchemaConnection();
             Connection secondConnection = openSchemaConnection()) {
            JdbcTemplate firstJdbc = new JdbcTemplate(new SingleConnectionDataSource(firstConnection, true));
            JdbcTemplate secondJdbc = new JdbcTemplate(new SingleConnectionDataSource(secondConnection, true));
            assertNotEquals(firstJdbc.queryForObject("SELECT CONNECTION_ID()", Long.class),
                    secondJdbc.queryForObject("SELECT CONNECTION_ID()", Long.class),
                    "The startup race must use two independent physical database sessions");
            Future<?> first = starters.submit(() -> initializeAfterSignal(firstConnection, ready, start));
            Future<?> second = starters.submit(() -> initializeAfterSignal(secondConnection, ready, start));
            assertTrue(ready.await(10, TimeUnit.SECONDS), "Both independent startup sessions should be ready");
            start.countDown();
            first.get(60, TimeUnit.SECONDS);
            second.get(60, TimeUnit.SECONDS);

            assertOwnerSchemaAndVersion();
            assertEquals(3, jdbc.queryForObject("SELECT COUNT(*) FROM campus_room", Integer.class));
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM room_booking", Integer.class));
            assertEquals(3, jdbc.queryForObject("SELECT COUNT(*) FROM m3_schema_history", Integer.class));
        } finally {
            start.countDown();
            starters.shutdownNow();
            assertTrue(starters.awaitTermination(10, TimeUnit.SECONDS), "Startup test workers must terminate");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"student", "admin", "dorm_manager"})
    void missingBaseRoleTableFailsClearlyAndDoesNotRecordSuccessfulMigration(String missingTable) throws Exception {
        // Start from the old booking schema so a failed prerequisite check cannot
        // silently migrate a booking against an incomplete set of account tables.
        createLegacyM3Tables();
        jdbc.update("INSERT INTO student VALUES ('shared')");
        jdbc.update("INSERT INTO admin VALUES ('shared')");
        jdbc.update("INSERT INTO room_booking(room_id, username, booking_date, time_slot) VALUES (?, 'shared', ?, '09:00-10:00')",
                roomId("LIB-101"), tomorrow());
        List<Map<String, Object>> bookings = originalBookingColumns();
        jdbc.execute("DROP TABLE " + missingTable);

        Exception error = assertThrows(Exception.class, this::initialize);

        assertTrue(allMessages(error).contains(missingTable),
                "Startup failure must identify the missing role table: " + allMessages(error));
        assertEquals(0, installedVersionCount(), "A failed upgrade must not be marked installed");
        assertEquals(bookings, originalBookingColumns());
        if (columnExists("room_booking", "account_id")) assertNull(accountFor("shared"));

        // Once the prerequisite is restored, startup can safely retry the same upgrade.
        jdbc.execute("CREATE TABLE " + missingTable + "(username VARCHAR(50) PRIMARY KEY)");
        if (!"dorm_manager".equals(missingTable)) jdbc.update("INSERT INTO " + missingTable + " VALUES ('shared')");
        initialize();
        assertOwnerSchemaAndVersion();
        assertNull(accountFor("shared"));
    }

    private void initialize() throws Exception {
        try {
            new M3SchemaInitializer(dataSource).afterPropertiesSet();
        } catch (Exception failure) {
            // Metadata only: provide actionable diagnostics for MySQL-version
            // differences without printing users, credentials, or booking data.
            if (tableExists("room_booking")) {
                System.err.println("M3 occupied_slot column metadata: " + jdbc.queryForList(
                        "SELECT COLUMN_NAME, EXTRA, GENERATION_EXPRESSION FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'room_booking' AND COLUMN_NAME = 'occupied_slot'"));
                System.err.println("M3 unique-index metadata: " + jdbc.queryForList(
                        "SELECT INDEX_NAME, NON_UNIQUE, SEQ_IN_INDEX, COLUMN_NAME, SUB_PART FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'room_booking' AND NON_UNIQUE = 0 ORDER BY INDEX_NAME, SEQ_IN_INDEX"));
            }
            throw failure;
        }
    }

    private void initializeAndBook() throws Exception {
        jdbc.update("INSERT INTO student VALUES ('preserved')");
        initialize();
        service().create("stu:preserved", roomId("LIB-101"), tomorrow(), "09:00-10:00");
    }

    private Connection openSchemaConnection() throws Exception {
        Connection separate = DriverManager.getConnection(System.getenv("M3_MYSQL_TEST_URL"),
                System.getenv("M3_MYSQL_TEST_USER"), System.getenv("M3_MYSQL_TEST_PASSWORD"));
        separate.setCatalog(schema);
        return separate;
    }

    private void initializeAfterSignal(Connection separate, CountDownLatch ready, CountDownLatch start) {
        ready.countDown();
        try {
            if (!start.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Timed out waiting to start the migration race");
            new M3SchemaInitializer(new SingleConnectionDataSource(separate, true)).afterPropertiesSet();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Migration race was interrupted", interrupted);
        }
    }

    private void createLegacyM3Tables() {
        ScriptUtils.executeSqlScript(connection, new ClassPathResource("db/m3/smartcampus_m3.sql"));
        jdbc.execute("ALTER TABLE room_booking DROP INDEX idx_room_booking_account, DROP COLUMN account_id");
        jdbc.execute("CREATE INDEX idx_room_booking_owner ON room_booking(username, booking_date)");
    }

    private BookingService service() {
        BookingService service = new BookingService();
        ReflectionTestUtils.setField(service, "jdbc", jdbc);
        return service;
    }

    private LocalDate tomorrow() {
        return LocalDate.now(ZoneId.of("Asia/Shanghai")).plusDays(1);
    }

    private Long roomId(String code) {
        return jdbc.queryForObject("SELECT room_id FROM campus_room WHERE room_code = ?", Long.class, code);
    }

    private String accountFor(String username) {
        return jdbc.queryForObject("SELECT account_id FROM room_booking WHERE username = ?", String.class, username);
    }

    private List<Map<String, Object>> originalBookingColumns() {
        return jdbc.queryForList("SELECT booking_id, room_id, username, booking_date, time_slot, status, created_at, cancelled_at, occupied_slot FROM room_booking ORDER BY booking_id");
    }

    private boolean tableExists(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ?", Integer.class, table) > 0;
    }

    private boolean columnExists(String table, String column) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND COLUMN_NAME = ?", Integer.class, table, column) > 0;
    }

    private int installedVersionCount() {
        if (!tableExists("m3_schema_history")) return 0;
        return jdbc.queryForObject("SELECT COUNT(*) FROM m3_schema_history WHERE version = ?", Integer.class, OWNER_VERSION);
    }

    private void assertOwnerSchemaAndVersion() {
        assertTrue(columnExists("room_booking", "account_id"));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(DISTINCT INDEX_NAME) FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'room_booking' AND INDEX_NAME = 'idx_room_booking_account'", Integer.class));
        assertEquals(1, installedVersionCount());
    }

    private String allMessages(Throwable error) {
        StringBuilder messages = new StringBuilder();
        while (error != null) {
            if (error.getMessage() != null) messages.append(error.getMessage()).append('\n');
            error = error.getCause();
        }
        return messages.toString();
    }
}
