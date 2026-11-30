// M3: Unit coverage for seat booking, validation, conflicts, quotas, lifecycle, waitlist, fault bridge, and admin ops.
package com.example.springboot.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BookingServiceTest {
    private static final ZoneId CAMPUS_ZONE = ZoneId.of("Asia/Shanghai");
    private static final Clock FIXED_CLOCK = Clock.fixed(Instant.parse("2026-12-01T02:30:00Z"), CAMPUS_ZONE); // 10:30 UTC+8
    private BookingService service;
    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        service = new BookingService();
        jdbc = mock(JdbcTemplate.class);
        ReflectionTestUtils.setField(service, "jdbc", jdbc);
        ReflectionTestUtils.setField(service, "clock", FIXED_CLOCK);
    }

    @Test
    void rejectsPastBookingDatesBeforeDatabaseWrite() {
        BookingException ex = assertThrows(BookingException.class,
                () -> service.create("stu:student1", 1L, LocalDate.of(2026, 11, 30), "09:00-10:00"));
        assertEquals(400, ex.getStatus());
    }

    @Test
    void rejectsDatesBeyondTheThirtyDayWindowBeforeDatabaseRead() {
        BookingException ex = assertThrows(BookingException.class,
                () -> service.create("stu:student1", 1L, LocalDate.of(2027, 1, 1), "09:00-10:00"));
        assertEquals(400, ex.getStatus());
    }

    @Test
    void rejectsArbitraryTimesAndOnlyAcceptsPublishedFixedSlots() {
        BookingException ex = assertThrows(BookingException.class,
                () -> service.create("stu:student1", 1L, LocalDate.of(2026, 12, 2), "09:30-10:30"));
        assertEquals(400, ex.getStatus());
    }

    @Test
    void campusTimeIsUsedForDateAndElapsedSlotValidation() {
        LocalDate campusToday = LocalDate.of(2026, 12, 1); // 10:30 UTC+8
        assertThrows(BookingException.class,
                () -> service.create("stu:student1", 1L, campusToday, "10:00-11:00"));
    }

    @Test
    void validatesDateAndSlotBeforeWritingAndChecksRoomAvailability() {
        when(jdbc.queryForList(contains("FROM campus_room"), eq(1L))).thenReturn(Collections.emptyList());

        BookingException ex = assertThrows(BookingException.class,
                () -> service.create("stu:student1", 1L, LocalDate.of(2026, 12, 2), "09:00-10:00"));
        assertEquals(404, ex.getStatus());
        verify(jdbc).queryForList(contains("FROM campus_room"), eq(1L));
    }

    @Test
    void translatesDatabaseUniqueKeyConflictIntoAUsableBookingError() {
        stubActiveRoomAndZeroQuotas(1L, "LIB-101", "Library Room 101");
        when(jdbc.update(any(PreparedStatementCreator.class), any(KeyHolder.class)))
                .thenThrow(new DuplicateKeyException("occupied slot"));

        BookingException ex = assertThrows(BookingException.class,
                () -> service.create("stu:student1", 1L, LocalDate.of(2026, 12, 2), "09:00-10:00"));
        assertEquals(409, ex.getStatus());
    }

    @Test
    void rejectsBookingMaintenanceOrDisabledSeat() {
        when(jdbc.queryForList(contains("FROM campus_room"), eq(1L)))
                .thenReturn(Collections.singletonList(roomMap(1L, "LIB-101", "Library Room 101")));
        Map<String, Object> maintSeat = new LinkedHashMap<>();
        maintSeat.put("seatId", 5L);
        maintSeat.put("seatCode", "S05");
        maintSeat.put("status", "MAINTENANCE");
        when(jdbc.queryForList(contains("FROM campus_seat WHERE seat_id = ? AND room_id = ?"), eq(5L), eq(1L)))
                .thenReturn(Collections.singletonList(maintSeat));

        BookingException ex = assertThrows(BookingException.class,
                () -> service.create("stu:student1", 1L, 5L, LocalDate.of(2026, 12, 2), "09:00-10:00"));
        assertEquals(409, ex.getStatus());
        assertTrue(ex.getMessage().contains("maintenance"));
    }

    @Test
    void rejectsSameAccountOverlappingSlotWithConflict() {
        when(jdbc.queryForList(contains("FROM campus_room"), eq(1L)))
                .thenReturn(Collections.singletonList(roomMap(1L, "LIB-101", "Library Room 101")));
        when(jdbc.queryForObject(contains("time_slot = ? AND status IN"),
                eq(Integer.class), eq("stu:student1"), any(LocalDate.class), eq("09:00-10:00")))
                .thenReturn(1);

        BookingException ex = assertThrows(BookingException.class,
                () -> service.create("stu:student1", 1L, LocalDate.of(2026, 12, 2), "09:00-10:00"));
        assertEquals(409, ex.getStatus());
    }

    @Test
    void enforcesDailyAndTotalActiveBookingQuotasAndCreditSuspension() {
        BookingRuleCreditService creditService = mock(BookingRuleCreditService.class);
        ReflectionTestUtils.setField(service, "ruleCreditService", creditService);
        when(creditService.getRuleConfig()).thenReturn(defaultRulesMap());
        org.mockito.Mockito.doThrow(BookingException.forbidden("Suspended"))
                .when(creditService).assertNotBanned("stu:banned");

        BookingException banEx = assertThrows(BookingException.class,
                () -> service.create("stu:banned", 1L, LocalDate.of(2026, 12, 2), "09:00-10:00"));
        assertEquals(403, banEx.getStatus());

        ReflectionTestUtils.setField(service, "ruleCreditService", null);
        when(jdbc.queryForList(contains("FROM campus_room"), eq(1L)))
                .thenReturn(Collections.singletonList(roomMap(1L, "LIB-101", "Library Room 101")));
        when(jdbc.queryForObject(contains("time_slot = ? AND status IN"),
                eq(Integer.class), anyString(), any(LocalDate.class), anyString()))
                .thenReturn(0);
        when(jdbc.queryForObject(contains("booking_date = ? AND status IN"),
                eq(Integer.class), eq("stu:student1"), any(LocalDate.class), any(LocalDate.class), anyString()))
                .thenReturn(4);

        BookingException dailyEx = assertThrows(BookingException.class,
                () -> service.create("stu:student1", 1L, LocalDate.of(2026, 12, 2), "09:00-10:00"));
        assertEquals(400, dailyEx.getStatus());
        assertTrue(dailyEx.getMessage().contains("Daily booking limit"));

        when(jdbc.queryForObject(contains("booking_date = ? AND status IN"),
                eq(Integer.class), eq("stu:student1"), any(LocalDate.class), any(LocalDate.class), anyString()))
                .thenReturn(1);
        when(jdbc.queryForObject(contains("WHERE account_id = ? AND status IN"),
                eq(Integer.class), eq("stu:student1"), any(LocalDate.class), any(LocalDate.class), anyString()))
                .thenReturn(10);

        BookingException totalEx = assertThrows(BookingException.class,
                () -> service.create("stu:student1", 1L, LocalDate.of(2026, 12, 2), "09:00-10:00"));
        assertEquals(400, totalEx.getStatus());
        assertTrue(totalEx.getMessage().contains("Active booking limit"));
    }

    @Test
    void lifecycleCheckInTempLeaveAndCheckOutTransitions() {
        BookingRuleCreditService creditService = mock(BookingRuleCreditService.class);
        BookingNotificationBridge bridge = mock(BookingNotificationBridge.class);
        ReflectionTestUtils.setField(service, "ruleCreditService", creditService);
        ReflectionTestUtils.setField(service, "notificationBridge", bridge);
        when(creditService.getRuleConfig()).thenReturn(defaultRulesMap());

        LocalDate today = LocalDate.of(2026, 12, 1); // 10:30 UTC+8
        Map<String, Object> upcomingBooked = bookingRow(50L, 1L, "LIB-101", "Library Room 101", today, "10:00-11:00", "BOOKED");
        upcomingBooked.put("seatId", 2L);
        upcomingBooked.put("seatCode", "S02");
        Map<String, Object> tooEarlyBooked = bookingRow(51L, 1L, "LIB-101", "Library Room 101", today, "14:00-15:00", "BOOKED");

        when(jdbc.queryForList(contains("WHERE b.booking_id = ? AND b.account_id = ?"), eq(51L), eq("stu:alice")))
                .thenReturn(Collections.singletonList(tooEarlyBooked));
        BookingException earlyEx = assertThrows(BookingException.class, () -> service.checkIn("stu:alice", 51L));
        assertEquals(400, earlyEx.getStatus());

        // At 10:30, 10:00-11:00 grace (15m -> 10:15) already expired
        when(jdbc.queryForList(contains("WHERE b.booking_id = ? AND b.account_id = ?"), eq(50L), eq("stu:alice")))
                .thenReturn(Collections.singletonList(upcomingBooked));
        BookingException lateEx = assertThrows(BookingException.class, () -> service.checkIn("stu:alice", 50L));
        assertEquals(400, lateEx.getStatus());

        // Set clock to 10:05 UTC+8 (inside check-in window for 10:00-11:00)
        ReflectionTestUtils.setField(service, "clock", Clock.fixed(Instant.parse("2026-12-01T02:05:00Z"), CAMPUS_ZONE));
        when(jdbc.update(contains("SET status = 'CHECKED_IN', checked_in_at"), eq(50L), eq("stu:alice"))).thenReturn(1);
        Map<String, Object> checkedInRow = bookingRow(50L, 1L, "LIB-101", "Library Room 101", today, "10:00-11:00", "CHECKED_IN");
        when(jdbc.queryForMap(contains("WHERE b.booking_id = ?"), eq(50L))).thenReturn(checkedInRow);
        Map<String, Object> checkedIn = service.checkIn("stu:alice", 50L);
        assertEquals("CHECKED_IN", checkedIn.get("status"));
        assertEquals(true, checkedIn.get("canTempLeave"));

        // Temp leave -> Check out
        when(jdbc.queryForList(contains("WHERE b.booking_id = ? AND b.account_id = ?"), eq(50L), eq("stu:alice")))
                .thenReturn(Collections.singletonList(checkedInRow));
        when(jdbc.update(contains("SET status = 'TEMP_LEAVE'"), any(Timestamp.class), any(Timestamp.class), eq(50L), eq("stu:alice")))
                .thenReturn(1);
        Map<String, Object> tempRow = bookingRow(50L, 1L, "LIB-101", "Library Room 101", today, "10:00-11:00", "TEMP_LEAVE");
        tempRow.put("tempLeaveUntil", Timestamp.valueOf(LocalDateTime.of(2026, 12, 1, 10, 35)));
        when(jdbc.queryForMap(contains("WHERE b.booking_id = ?"), eq(50L))).thenReturn(tempRow);
        Map<String, Object> left = service.tempLeave("stu:alice", 50L);
        assertEquals("TEMP_LEAVE", left.get("status"));

        when(jdbc.queryForList(contains("WHERE b.booking_id = ? AND b.account_id = ?"), eq(50L), eq("stu:alice")))
                .thenReturn(Collections.singletonList(tempRow));
        when(jdbc.update(contains("SET status = 'COMPLETED', checked_out_at"), eq(50L), eq("stu:alice"))).thenReturn(1);
        Map<String, Object> completedRow = bookingRow(50L, 1L, "LIB-101", "Library Room 101", today, "10:00-11:00", "COMPLETED");
        when(jdbc.queryForMap(contains("WHERE b.booking_id = ?"), eq(50L))).thenReturn(completedRow);
        Map<String, Object> out = service.checkOut("stu:alice", 50L);
        assertEquals("COMPLETED", out.get("status"));
        verify(creditService).applyCompletionReward("stu:alice", 50L);
    }

    @Test
    void reportSeatFaultCreatesM4TicketMarksMaintenanceAndNotifies() {
        BookingRepairBridge repairBridge = mock(BookingRepairBridge.class);
        BookingNotificationBridge notificationBridge = mock(BookingNotificationBridge.class);
        ReflectionTestUtils.setField(service, "repairBridge", repairBridge);
        ReflectionTestUtils.setField(service, "notificationBridge", notificationBridge);

        Map<String, Object> seatRow = new LinkedHashMap<>();
        seatRow.put("seatId", 7L);
        seatRow.put("roomId", 1L);
        seatRow.put("seatCode", "S07");
        seatRow.put("status", "AVAILABLE");
        seatRow.put("roomCode", "LIB-101");
        seatRow.put("roomName", "Library Room 101");
        when(jdbc.queryForList(contains("FROM campus_seat s JOIN campus_room r"), eq(7L)))
                .thenReturn(Collections.singletonList(seatRow));
        when(repairBridge.createSeatRepairTicket("stu:alice", "LIB-101", "Library Room 101", "S07",
                "Broken power socket", "No electricity on seat S07")).thenReturn(88L);

        Map<String, Object> result = service.reportSeatFault(
                "stu:alice", 7L, "Broken power socket", "No electricity on seat S07");

        assertEquals("MAINTENANCE", result.get("status"));
        assertEquals(88L, result.get("repairTicketId"));
        verify(jdbc).update(contains("SET status = 'MAINTENANCE', repair_ticket_id = ?"), eq(88L), eq(7L));
        verify(notificationBridge).notifyBookingEvent(eq("stu:alice"), contains("LIB-101 S07"), contains("#88"));
    }

    @Test
    void minorSeatFaultKeepsSeatAvailableAndNotifiesWithWarning() {
        BookingNotificationBridge notificationBridge = mock(BookingNotificationBridge.class);
        ReflectionTestUtils.setField(service, "notificationBridge", notificationBridge);

        Map<String, Object> seatRow = new LinkedHashMap<>();
        seatRow.put("seatId", 9L);
        seatRow.put("roomId", 1L);
        seatRow.put("seatCode", "S09");
        seatRow.put("status", "AVAILABLE");
        seatRow.put("roomCode", "LIB-101");
        seatRow.put("roomName", "Library Room 101");
        when(jdbc.queryForList(contains("FROM campus_seat s JOIN campus_room r"), eq(9L)))
                .thenReturn(Collections.singletonList(seatRow));

        Map<String, Object> result = service.reportSeatFault(
                "stu:alice", 9L, "MINOR", "Loose desk edge", "Slight wobble on edge");

        assertEquals("AVAILABLE", result.get("status"));
        assertEquals("MINOR", result.get("severity"));
        verify(jdbc, never()).update(contains("SET status = 'MAINTENANCE'"), any(), any());
        verify(notificationBridge).notifyBookingEvent(eq("stu:alice"), contains("LIB-101 S09"), contains("warning badge"));
    }

    @Test
    void rejectsCancellationOfStartedOrCompletedBookingsAndMarksEndedAsCompleted() {
        LocalDate today = LocalDate.of(2026, 12, 1); // 10:30 UTC+8
        Map<String, Object> startedRow = bookingRow(11L, 1L, "LIB-101", "Library Room 101", today, "10:00-11:00", "BOOKED");
        Map<String, Object> endedRow = bookingRow(12L, 1L, "LIB-101", "Library Room 101", today, "08:00-09:00", "BOOKED");

        when(jdbc.queryForList(contains("WHERE b.booking_id = ? AND b.account_id = ?"), eq(11L), eq("stu:student1")))
                .thenReturn(Collections.singletonList(startedRow));
        when(jdbc.queryForList(contains("WHERE b.booking_id = ? AND b.account_id = ?"), eq(12L), eq("stu:student1")))
                .thenReturn(Collections.singletonList(endedRow));

        BookingException startedEx = assertThrows(BookingException.class, () -> service.cancel("stu:student1", 11L));
        assertEquals(400, startedEx.getStatus());

        BookingException endedEx = assertThrows(BookingException.class, () -> service.cancel("stu:student1", 12L));
        assertEquals(400, endedEx.getStatus());

        when(jdbc.queryForList(contains("WHERE b.account_id = ? ORDER BY"), eq("stu:student1")))
                .thenReturn(Arrays.asList(
                        bookingRow(11L, 1L, "LIB-101", "Library Room 101", today, "10:00-11:00", "BOOKED"),
                        bookingRow(12L, 1L, "LIB-101", "Library Room 101", today, "08:00-09:00", "BOOKED")));
        List<Map<String, Object>> history = service.listMine("stu:student1");
        assertEquals("BOOKED", history.get(0).get("status"));
        assertEquals(false, history.get(0).get("cancellable"));
        assertEquals("COMPLETED", history.get(1).get("status"));
        assertEquals(false, history.get(1).get("cancellable"));
    }

    @Test
    void availabilityAlwaysReturnsEveryFixedSlotAndMarksElapsedAndOwnSlots() {
        when(jdbc.queryForObject(contains("FROM campus_room WHERE room_id = ? AND active = 1"), eq(Integer.class), eq(1L)))
                .thenReturn(1);
        Map<String, Object> occupied = new LinkedHashMap<>();
        occupied.put("time_slot", "14:00-15:00");
        occupied.put("account_id", "stu:student1");
        occupied.put("seat_id", null);
        occupied.put("status", "BOOKED");
        when(jdbc.queryForList(contains("FROM room_booking"), eq(1L), any(LocalDate.class)))
                .thenReturn(Collections.singletonList(occupied));
        Map<String, Object> otherRoomBusy = new LinkedHashMap<>();
        otherRoomBusy.put("timeSlot", "15:00-16:00");
        otherRoomBusy.put("roomId", 2L);
        otherRoomBusy.put("roomName", "Engineering Room 201");
        when(jdbc.queryForList(contains("JOIN campus_room r ON r.room_id = b.room_id"),
                eq("stu:student1"), any(LocalDate.class), any(LocalDate.class), anyString()))
                .thenReturn(Arrays.asList(
                        new LinkedHashMap<String, Object>() {{
                            put("timeSlot", "14:00-15:00");
                            put("roomId", 1L);
                            put("roomName", "Library Room 101");
                        }},
                        otherRoomBusy));

        Map<String, Object> result = service.getAvailability(1L, LocalDate.of(2026, 12, 1), "stu:student1");

        assertEquals(BookingService.TIME_SLOTS, result.get("timeSlots"));
        assertEquals(Arrays.asList("08:00-09:00", "09:00-10:00", "10:00-11:00"), result.get("unavailableSlots"));
        assertEquals(Collections.singletonList("14:00-15:00"), result.get("myBookedSlots"));
        assertEquals(2, result.get("dailyUsed"));
        assertEquals(4, result.get("dailyLimit"));
    }

    @Test
    void newBookingsPersistTheRoleQualifiedOwnerAndPublishNotification() {
        BookingNotificationBridge bridge = mock(BookingNotificationBridge.class);
        ReflectionTestUtils.setField(service, "notificationBridge", bridge);
        stubActiveRoomAndZeroQuotas(1L, "LIB-101", "Library Room 101");
        doAnswer(invocation -> {
            KeyHolder kh = invocation.getArgument(1);
            kh.getKeyList().add(Collections.singletonMap("GENERATED_KEY", 5L));
            return 1;
        }).when(jdbc).update(any(PreparedStatementCreator.class), any(KeyHolder.class));

        LocalDate date = LocalDate.of(2026, 12, 2);
        when(jdbc.queryForMap(contains("WHERE b.booking_id = ?"), eq(5L)))
                .thenReturn(bookingRow(5L, 1L, "LIB-101", "Library Room 101", date, "09:00-10:00", "BOOKED"));

        Map<String, Object> created = service.create("admin:shared", 1L, date, "09:00-10:00");

        assertEquals(5L, created.get("bookingId"));
        assertEquals(true, created.get("cancellable"));
        verify(bridge).notifyBookingEvent(eq("admin:shared"), eq("Room Booking · Confirmed"), contains("LIB-101"));
    }

    @Test
    void selfCancelAdminCancelAndViolationPublishNotificationsAndNotifyWaitlist() {
        BookingNotificationBridge bridge = mock(BookingNotificationBridge.class);
        BookingRuleCreditService creditService = mock(BookingRuleCreditService.class);
        ReflectionTestUtils.setField(service, "notificationBridge", bridge);
        ReflectionTestUtils.setField(service, "ruleCreditService", creditService);
        when(creditService.getRuleConfig()).thenReturn(defaultRulesMap());

        LocalDate futureDate = LocalDate.of(2026, 12, 3);
        Map<String, Object> ownedRow = bookingRow(20L, 1L, "LIB-101", "Library Room 101", futureDate, "14:00-15:00", "BOOKED");
        ownedRow.put("accountId", "stu:alice");

        when(jdbc.queryForList(contains("WHERE b.booking_id = ? AND b.account_id = ?"), eq(20L), eq("stu:alice")))
                .thenReturn(Collections.singletonList(ownedRow));
        when(jdbc.update(contains("SET status = 'CANCELLED'"), eq(20L), eq("stu:alice"))).thenReturn(1);
        Map<String, Object> waiter = new LinkedHashMap<>();
        waiter.put("waitlistId", 90L);
        waiter.put("accountId", "stu:waiter1");
        when(jdbc.queryForList(contains("FROM booking_waitlist"), eq(1L), eq(futureDate), eq("14:00-15:00")))
                .thenReturn(Collections.singletonList(waiter));
        when(jdbc.update(contains("UPDATE booking_waitlist SET status = 'NOTIFIED'"), eq(90L))).thenReturn(1);

        service.cancel("stu:alice", 20L);
        verify(bridge).notifyBookingEvent(eq("stu:alice"), eq("Room Booking · Cancelled"), contains("released"));
        verify(bridge).notifyBookingEvent(eq("stu:waiter1"), eq("Room Booking · Waitlist Seat Available"), contains("LIB-101"));

        when(jdbc.queryForList(contains("WHERE b.booking_id = ?"), eq(21L)))
                .thenReturn(Collections.singletonList(bookingRowWithAccount(21L, "stu:bob", 1L, "LIB-101", "Library Room 101", futureDate, "15:00-16:00", "BOOKED")));
        when(jdbc.update(contains("WHERE booking_id = ? AND status IN ('BOOKED', 'CHECKED_IN', 'TEMP_LEAVE')"), eq(21L))).thenReturn(1);

        service.adminCancelBooking("admin:root", 21L, "Maintenance");
        verify(bridge).notifyBookingEvent(eq("stu:bob"), eq("Room Booking · Cancelled by Administrator"), contains("Maintenance"));

        when(jdbc.update(contains("SET status = 'NO_SHOW'"), eq("Unattended seat"), eq(21L))).thenReturn(1);
        service.adminMarkViolation("admin:root", 21L, "Unattended seat");
        verify(creditService).applyViolationPenalty(eq("stu:bob"), eq(21L), contains("Unattended seat"));
    }

    @Test
    void paginatedQueriesRejectInvalidFilterAndPageAndComputeSummary() {
        assertThrows(BookingException.class, () -> service.listMinePage("stu:alice", "INVALID", 1, 10));
        assertThrows(BookingException.class, () -> service.listMinePage("stu:alice", null, 0, 10));
        assertThrows(BookingException.class, () -> service.listMinePage("stu:alice", null, 1, 100));

        Map<String, Object> countBooked = new LinkedHashMap<>();
        countBooked.put("status", "BOOKED");
        countBooked.put("cnt", 2L);
        Map<String, Object> countCancelled = new LinkedHashMap<>();
        countCancelled.put("status", "CANCELLED");
        countCancelled.put("cnt", 1L);
        when(jdbc.queryForList(contains("GROUP BY status"), eq("stu:alice")))
                .thenReturn(Arrays.asList(countBooked, countCancelled));
        when(jdbc.queryForList(contains("LIMIT ? OFFSET ?"), eq("stu:alice"), eq(10), eq(0)))
                .thenReturn(Collections.singletonList(
                        bookingRow(31L, 1L, "LIB-101", "Library Room 101", LocalDate.of(2026, 12, 5), "11:00-12:00", "BOOKED")));

        Map<String, Object> page = service.listMinePage("stu:alice", "ALL", 1, 10);
        assertEquals(3L, page.get("total"));
        @SuppressWarnings("unchecked")
        Map<String, Long> summary = (Map<String, Long>) page.get("summary");
        assertEquals(3L, summary.get("all"));
        assertEquals(2L, summary.get("active"));
        assertEquals(1L, summary.get("history"));
        assertEquals(2L, summary.get("booked"));
        assertEquals(1L, summary.get("cancelled"));
        assertFalse(((List<?>) page.get("records")).isEmpty());
        verify(jdbc, never()).update(contains("DELETE"));

        when(jdbc.update(contains("SET archived_by_user = 1"), eq("stu:alice"))).thenReturn(1);
        assertEquals(1, service.clearMyHistory("stu:alice"));
        verify(jdbc).update(contains("SET archived_by_user = 1"), eq("stu:alice"));
    }

    @Test
    void rejectsMalformedAccountIdsBeforeQueryingOrWriting() {
        BookingException ex = assertThrows(BookingException.class,
                () -> service.create("shared", 1L, LocalDate.of(2026, 12, 2), "09:00-10:00"));
        assertEquals(401, ex.getStatus());
    }

    private void stubActiveRoomAndZeroQuotas(Long roomId, String code, String name) {
        when(jdbc.queryForList(contains("FROM campus_room"), eq(roomId)))
                .thenReturn(Collections.singletonList(roomMap(roomId, code, name)));
        when(jdbc.queryForObject(anyString(), eq(Integer.class), any(), any(), any())).thenReturn(0);
        when(jdbc.queryForObject(anyString(), eq(Integer.class), any(), any(), any(), any())).thenReturn(0);
    }

    private Map<String, Object> defaultRulesMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("dailyLimit", 4);
        m.put("maxActiveBookings", 10);
        m.put("advanceDays", 30);
        m.put("checkinGraceMinutes", 15);
        m.put("tempLeaveMinutes", 30);
        m.put("noShowPenalty", 20);
        m.put("minCreditScore", 60);
        m.put("banDays", 3);
        return m;
    }

    private Map<String, Object> roomMap(Long id, String code, String name) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("roomId", id);
        map.put("roomCode", code);
        map.put("roomName", name);
        return map;
    }

    private Map<String, Object> bookingRow(
            Long bookingId, Long roomId, String roomCode, String roomName,
            LocalDate date, String slot, String status) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("bookingId", bookingId);
        row.put("roomId", roomId);
        row.put("roomCode", roomCode);
        row.put("roomName", roomName);
        row.put("date", Date.valueOf(date));
        row.put("timeSlot", slot);
        row.put("status", status);
        return row;
    }

    private Map<String, Object> bookingRowWithAccount(
            Long bookingId, String accountId, Long roomId, String roomCode, String roomName,
            LocalDate date, String slot, String status) {
        Map<String, Object> row = bookingRow(bookingId, roomId, roomCode, roomName, date, slot, status);
        row.put("accountId", accountId);
        return row;
    }
}
