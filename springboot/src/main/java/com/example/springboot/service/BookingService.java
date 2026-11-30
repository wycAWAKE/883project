// M3: Room/seat booking availability, conflict protection, lifecycle check-in/out, waitlist, and M4/M6 bridges.
package com.example.springboot.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import javax.annotation.Resource;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;

@Service
public class BookingService {
    // M3: Campus bookings run in consecutive one-hour slots from 08:00 to 22:00.
    public static final List<String> TIME_SLOTS = Arrays.asList(
            "08:00-09:00", "09:00-10:00", "10:00-11:00", "11:00-12:00",
            "12:00-13:00", "13:00-14:00", "14:00-15:00", "15:00-16:00",
            "16:00-17:00", "17:00-18:00", "18:00-19:00", "19:00-20:00",
            "20:00-21:00", "21:00-22:00");
    private static final ZoneId CAMPUS_ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter HM_FMT = DateTimeFormatter.ofPattern("HH:mm");

    @Resource
    private JdbcTemplate jdbc;

    @Autowired(required = false)
    private PlatformTransactionManager transactionManager;

    @Autowired(required = false)
    private BookingNotificationBridge notificationBridge;

    @Autowired(required = false)
    private BookingRuleCreditService ruleCreditService;

    @Autowired(required = false)
    private BookingRepairBridge repairBridge;

    @Value("${smartcampus.m3.daily-limit:4}")
    private int dailyLimit = 4;

    @Value("${smartcampus.m3.max-active-bookings:10}")
    private int maxActiveBookings = 10;

    private Clock clock = Clock.system(CAMPUS_ZONE);
    private final ConcurrentHashMap<String, ReentrantLock> accountLocks = new ConcurrentHashMap<>();

    public int getDailyLimit() {
        return intRule("dailyLimit", dailyLimit);
    }

    public int getMaxActiveBookings() {
        return intRule("maxActiveBookings", maxActiveBookings);
    }

    public Map<String, Object> getRulesSnapshot() {
        return activeRules();
    }

    public List<Map<String, Object>> listRooms() {
        if (repairBridge != null) repairBridge.syncResolvedSeatRepairs();
        return jdbc.queryForList(
                "SELECT room_id AS roomId, room_code AS roomCode, room_name AS roomName, capacity "
                        + "FROM campus_room WHERE active = 1 ORDER BY room_code");
    }

    public Map<String, Object> getAvailability(Long roomId, LocalDate date) {
        return getAvailability(roomId, date, null);
    }

    public Map<String, Object> getAvailability(Long roomId, LocalDate date, String accountId) {
        Map<String, Object> rules = activeRules();
        validateDate(date, intRule(rules, "advanceDays", 30));
        if (roomId == null) {
            throw BookingException.badRequest("Room is required.");
        }
        processLifecycleTimeouts();
        if (repairBridge != null) repairBridge.syncResolvedSeatRepairs();

        Integer roomCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM campus_room WHERE room_id = ? AND active = 1", Integer.class, roomId);
        if (roomCount == null || roomCount == 0) {
            throw BookingException.notFound("The selected room is unavailable.");
        }

        List<Map<String, Object>> seats = jdbc.queryForList(
                "SELECT seat_id AS seatId, room_id AS roomId, seat_number AS seatNumber, seat_code AS seatCode, "
                        + "has_power AS hasPower, near_window AS nearWindow, status, repair_ticket_id AS repairTicketId "
                        + "FROM campus_seat WHERE room_id = ? ORDER BY seat_number",
                roomId);
        if (!seats.isEmpty()) {
            enrichSeatsWithOpenFaults(roomId, seats);
        }

        List<Map<String, Object>> occupiedRows = jdbc.queryForList(
                "SELECT time_slot, account_id, seat_id, seat_code, status FROM room_booking "
                        + "WHERE room_id = ? AND booking_date = ? AND status IN ('BOOKED', 'CHECKED_IN', 'TEMP_LEAVE')",
                roomId, date);

        Map<String, List<Map<String, Object>>> slotOccupancy = new LinkedHashMap<>();
        for (String slot : TIME_SLOTS) {
            slotOccupancy.put(slot, new ArrayList<>());
        }

        List<String> myBookedSlots = new ArrayList<>();
        Map<String, String> mySeatBySlot = new LinkedHashMap<>();
        Map<String, Boolean> roomLevelOccupiedSlots = new LinkedHashMap<>();
        Map<String, Map<Long, Map<String, Object>>> occupiedSeatsBySlot = new LinkedHashMap<>();

        for (Map<String, Object> row : occupiedRows) {
            String slot = String.valueOf(row.get("time_slot"));
            String owner = row.get("account_id") == null ? null : String.valueOf(row.get("account_id"));
            boolean isMine = accountId != null && accountId.equals(owner);
            if (isMine) {
                if (!myBookedSlots.contains(slot)) {
                    myBookedSlots.add(slot);
                }
                if (row.get("seat_code") != null) {
                    mySeatBySlot.put(slot, String.valueOf(row.get("seat_code")));
                }
            }
            Long seatIdVal = row.get("seat_id") == null ? null : ((Number) row.get("seat_id")).longValue();
            if (seatIdVal == null) {
                roomLevelOccupiedSlots.put(slot, true);
            } else {
                Map<String, Object> occ = new LinkedHashMap<>();
                occ.put("seatId", seatIdVal);
                occ.put("seatCode", row.get("seat_code"));
                occ.put("status", row.get("status"));
                occ.put("isMine", isMine);
                slotOccupancy.computeIfAbsent(slot, ignored -> new ArrayList<>()).add(occ);
                occupiedSeatsBySlot.computeIfAbsent(slot, ignored -> new LinkedHashMap<>()).put(seatIdVal, occ);
            }
        }

        int availableSeatCount = (int) seats.stream()
                .filter(s -> "AVAILABLE".equals(String.valueOf(s.get("status"))))
                .count();

        List<Map<String, Object>> bookedSlots = new ArrayList<>();
        Map<String, Integer> freeBySlot = new LinkedHashMap<>();
        for (String slot : TIME_SLOTS) {
            boolean roomLevel = Boolean.TRUE.equals(roomLevelOccupiedSlots.get(slot));
            Map<Long, Map<String, Object>> occMap = occupiedSeatsBySlot.getOrDefault(slot, Collections.emptyMap());
            int freeCount;
            if (seats.isEmpty()) {
                // Legacy/unit-mock mode with no seat table rows
                boolean anyOccupied = roomLevel || !occMap.isEmpty();
                freeCount = anyOccupied ? 0 : 1;
            } else if (roomLevel) {
                freeCount = 0;
            } else {
                int occupiedAvail = 0;
                for (Map<String, Object> s : seats) {
                    if ("AVAILABLE".equals(String.valueOf(s.get("status")))
                            && occMap.containsKey(((Number) s.get("seatId")).longValue())) {
                        occupiedAvail++;
                    }
                }
                freeCount = Math.max(0, availableSeatCount - occupiedAvail);
            }
            freeBySlot.put(slot, freeCount);

            if (freeCount == 0) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("time_slot", slot);
                item.put("timeSlot", slot);
                item.put("isMine", myBookedSlots.contains(slot));
                bookedSlots.add(item);
            }
        }

        LocalDate today = campusToday();
        LocalTime now = campusNow();
        List<String> unavailableSlots = date.equals(today)
                ? TIME_SLOTS.stream()
                        .filter(slot -> !now.isBefore(startTime(slot)))
                        .collect(Collectors.toList())
                : Collections.emptyList();

        List<Map<String, Object>> userBusySlots = new ArrayList<>();
        int dailyUsed = 0;
        if (accountId != null && !accountId.trim().isEmpty()) {
            accountUsername(accountId);
            String currentHm = now.format(TIME_FORMATTER);
            List<Map<String, Object>> userActiveOnDate = jdbc.queryForList(
                    "SELECT b.time_slot AS timeSlot, b.room_id AS roomId, b.seat_code AS seatCode, r.room_name AS roomName "
                            + "FROM room_booking b JOIN campus_room r ON r.room_id = b.room_id "
                            + "WHERE b.account_id = ? AND b.booking_date = ? "
                            + "AND b.status IN ('BOOKED', 'CHECKED_IN', 'TEMP_LEAVE') "
                            + "AND (b.booking_date > ? OR SUBSTRING(b.time_slot, 7, 5) > ?)",
                    accountId, date, today, currentHm);
            dailyUsed = userActiveOnDate.size();
            for (Map<String, Object> row : userActiveOnDate) {
                Long otherRoomId = ((Number) row.get("roomId")).longValue();
                if (!roomId.equals(otherRoomId)) {
                    Map<String, Object> busy = new LinkedHashMap<>();
                    busy.put("timeSlot", row.get("timeSlot"));
                    busy.put("roomId", otherRoomId);
                    busy.put("roomName", row.get("roomName"));
                    busy.put("seatCode", row.get("seatCode"));
                    userBusySlots.add(busy);
                }
            }
        }

        Map<String, Object> seatCounts = new LinkedHashMap<>();
        seatCounts.put("totalSeats", seats.size());
        seatCounts.put("availableSeats", availableSeatCount);
        seatCounts.put("freeBySlot", freeBySlot);

        Map<String, Object> result = new HashMap<>();
        result.put("date", date.toString());
        result.put("timeSlots", TIME_SLOTS);
        result.put("bookedSlots", bookedSlots);
        result.put("unavailableSlots", unavailableSlots);
        result.put("myBookedSlots", myBookedSlots);
        result.put("mySeatBySlot", mySeatBySlot);
        result.put("userBusySlots", userBusySlots);
        result.put("dailyUsed", dailyUsed);
        result.put("dailyLimit", intRule(rules, "dailyLimit", dailyLimit));
        result.put("advanceDays", intRule(rules, "advanceDays", 30));
        result.put("seats", seats);
        result.put("slotOccupancy", slotOccupancy);
        result.put("seatCounts", seatCounts);
        result.put("rules", rules);
        return result;
    }

    public Map<String, Object> create(String accountId, Long roomId, LocalDate date, String slot) {
        return create(accountId, roomId, null, date, slot);
    }

    public Map<String, Object> create(String accountId, Long roomId, Long seatId, LocalDate date, String slot) {
        String username = accountUsername(accountId);
        Map<String, Object> rules = activeRules();
        validateDate(date, intRule(rules, "advanceDays", 30));
        if (roomId == null) {
            throw BookingException.badRequest("Room is required.");
        }
        if (slot == null || !TIME_SLOTS.contains(slot)) {
            throw BookingException.badRequest("Choose one of the available fixed time slots.");
        }
        if (isSlotStarted(date, slot)) {
            throw BookingException.badRequest("This time slot has already started.");
        }

        ReentrantLock lock = accountLocks.computeIfAbsent(accountId, ignored -> new ReentrantLock());
        lock.lock();
        try {
            if (transactionManager != null) {
                return new TransactionTemplate(transactionManager)
                        .execute(status -> createInTransaction(accountId, username, roomId, seatId, date, slot, rules));
            }
            return createInTransaction(accountId, username, roomId, seatId, date, slot, rules);
        } finally {
            lock.unlock();
        }
    }

    private Map<String, Object> createInTransaction(
            String accountId, String username, Long roomId, Long seatId,
            LocalDate date, String slot, Map<String, Object> rules) {
        if (ruleCreditService != null) {
            ruleCreditService.assertNotBanned(accountId);
        }
        List<Map<String, Object>> activeRooms = jdbc.queryForList(
                "SELECT room_id AS roomId, room_code AS roomCode, room_name AS roomName "
                        + "FROM campus_room WHERE room_id = ? AND active = 1",
                roomId);
        if (activeRooms.isEmpty()) {
            throw BookingException.notFound("The selected room is unavailable.");
        }
        Map<String, Object> room = activeRooms.get(0);

        String seatCode = null;
        if (seatId != null) {
            List<Map<String, Object>> seatRows = jdbc.queryForList(
                    "SELECT seat_id AS seatId, seat_code AS seatCode, status "
                            + "FROM campus_seat WHERE seat_id = ? AND room_id = ?",
                    seatId, roomId);
            if (seatRows.isEmpty()) {
                throw BookingException.notFound("The selected seat does not belong to this room.");
            }
            String seatStatus = String.valueOf(seatRows.get(0).get("status"));
            if ("MAINTENANCE".equals(seatStatus)) {
                throw BookingException.conflict("That seat is currently under maintenance.");
            }
            if (!"AVAILABLE".equals(seatStatus)) {
                throw BookingException.conflict("That seat is currently disabled.");
            }
            seatCode = String.valueOf(seatRows.get(0).get("seatCode"));

            Integer wholeRoomCount = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM room_booking WHERE room_id = ? AND seat_id IS NULL "
                            + "AND booking_date = ? AND time_slot = ? AND status IN ('BOOKED', 'CHECKED_IN', 'TEMP_LEAVE')",
                    Integer.class, roomId, date, slot);
            if (wholeRoomCount != null && wholeRoomCount > 0) {
                throw BookingException.conflict("This room and time slot is already fully reserved.");
            }
        }

        Integer sameSlotCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM room_booking WHERE account_id = ? AND booking_date = ? "
                        + "AND time_slot = ? AND status IN ('BOOKED', 'CHECKED_IN', 'TEMP_LEAVE')",
                Integer.class, accountId, date, slot);
        if (sameSlotCount != null && sameSlotCount > 0) {
            throw BookingException.conflict("You already have an active booking for this time slot.");
        }

        int effDailyLimit = intRule(rules, "dailyLimit", dailyLimit);
        int effMaxActive = intRule(rules, "maxActiveBookings", maxActiveBookings);

        LocalDate today = campusToday();
        String currentHm = campusNow().format(TIME_FORMATTER);
        Integer dailyCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM room_booking WHERE account_id = ? AND booking_date = ? "
                        + "AND status IN ('BOOKED', 'CHECKED_IN', 'TEMP_LEAVE') "
                        + "AND (booking_date > ? OR SUBSTRING(time_slot, 7, 5) > ?)",
                Integer.class, accountId, date, today, currentHm);
        if (dailyCount != null && dailyCount >= effDailyLimit) {
            throw BookingException.badRequest(
                    "Daily booking limit reached (maximum " + effDailyLimit + " slots per day).");
        }

        Integer activeTotalCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM room_booking WHERE account_id = ? "
                        + "AND status IN ('BOOKED', 'CHECKED_IN', 'TEMP_LEAVE') "
                        + "AND (booking_date > ? OR (booking_date = ? AND SUBSTRING(time_slot, 7, 5) > ?))",
                Integer.class, accountId, today, today, currentHm);
        if (activeTotalCount != null && activeTotalCount >= effMaxActive) {
            throw BookingException.badRequest(
                    "Active booking limit reached (maximum " + effMaxActive + " active bookings).");
        }

        final String finalSeatCode = seatCode;
        KeyHolder keyHolder = new GeneratedKeyHolder();
        try {
            jdbc.update(connection -> {
                PreparedStatement ps = connection.prepareStatement(
                        "INSERT INTO room_booking(room_id, seat_id, seat_code, account_id, username, booking_date, time_slot, status) "
                                + "VALUES (?, ?, ?, ?, ?, ?, ?, 'BOOKED')",
                        Statement.RETURN_GENERATED_KEYS);
                ps.setLong(1, roomId);
                if (seatId == null) {
                    ps.setNull(2, Types.BIGINT);
                    ps.setNull(3, Types.VARCHAR);
                } else {
                    ps.setLong(2, seatId);
                    ps.setString(3, finalSeatCode);
                }
                ps.setString(4, accountId);
                ps.setString(5, username);
                ps.setDate(6, Date.valueOf(date));
                ps.setString(7, slot);
                return ps;
            }, keyHolder);
        } catch (DuplicateKeyException e) {
            throw BookingException.conflict(seatId != null
                    ? "That seat and time slot has just been booked. Choose another seat or slot."
                    : "That room and time slot has just been booked. Choose another slot.");
        } catch (DataIntegrityViolationException e) {
            throw BookingException.badRequest("Could not create booking due to a data constraint error.");
        }

        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("Booking insertion did not return a generated booking ID.");
        }

        // Cancel any matching WAITING waitlist entry for this user once they successfully book.
        jdbc.update(
                "UPDATE booking_waitlist SET status = 'CANCELLED' "
                        + "WHERE account_id = ? AND room_id = ? AND booking_date = ? AND time_slot = ? AND status IN ('WAITING', 'NOTIFIED')",
                accountId, roomId, date, slot);

        Map<String, Object> created = jdbc.queryForMap(
                "SELECT b.booking_id AS bookingId, b.room_id AS roomId, b.seat_id AS seatId, b.seat_code AS seatCode, "
                        + "r.room_code AS roomCode, r.room_name AS roomName, b.booking_date AS date, "
                        + "b.time_slot AS timeSlot, b.status, b.created_at AS createdAt, b.cancelled_at AS cancelledAt, "
                        + "b.checked_in_at AS checkedInAt, b.temp_leave_at AS tempLeaveAt, "
                        + "b.temp_leave_until AS tempLeaveUntil, b.checked_out_at AS checkedOutAt, "
                        + "b.violation_reason AS violationReason "
                        + "FROM room_booking b JOIN campus_room r ON r.room_id = b.room_id WHERE b.booking_id = ?",
                key.longValue());
        enrichBookingRow(created, rules);

        String roomName = String.valueOf(room.get("roomName"));
        String roomCode = String.valueOf(room.get("roomCode"));
        String seatLabel = finalSeatCode != null ? " · Seat " + finalSeatCode : "";
        publishNotice(accountId,
                "Room Booking · Confirmed",
                "Your booking for " + roomName + " (" + roomCode + seatLabel + ") on " + date + " (" + slot + ") is confirmed.");
        return created;
    }

    public List<Map<String, Object>> listMine(String accountId) {
        accountUsername(accountId);
        Map<String, Object> rules = activeRules();
        // M3: Keep newly created bookings first, including bookings created in the same second.
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT b.booking_id AS bookingId, b.room_id AS roomId, b.seat_id AS seatId, b.seat_code AS seatCode, "
                        + "r.room_code AS roomCode, r.room_name AS roomName, b.booking_date AS date, "
                        + "b.time_slot AS timeSlot, b.status, b.created_at AS createdAt, b.cancelled_at AS cancelledAt, "
                        + "b.checked_in_at AS checkedInAt, b.temp_leave_at AS tempLeaveAt, "
                        + "b.temp_leave_until AS tempLeaveUntil, b.checked_out_at AS checkedOutAt, "
                        + "b.violation_reason AS violationReason "
                        + "FROM room_booking b JOIN campus_room r ON r.room_id = b.room_id "
                        + "WHERE b.account_id = ? ORDER BY b.created_at DESC, b.booking_id DESC",
                accountId);
        for (Map<String, Object> row : rows) {
            enrichBookingRow(row, rules);
        }
        return rows;
    }

    public Map<String, Object> listMinePage(String accountId, String statusFilter, int page, int pageSize) {
        accountUsername(accountId);
        validatePage(page, pageSize);
        String normalizedStatus = normalizeStatusFilter(statusFilter);
        processLifecycleTimeouts();
        Map<String, Object> rules = activeRules();

        Map<String, Long> summary = emptySummary();
        List<Map<String, Object>> counts = jdbc.queryForList(
                "SELECT status, COUNT(*) AS cnt FROM room_booking WHERE account_id = ? AND archived_by_user = 0 GROUP BY status",
                accountId);
        long allCount = 0L;
        for (Map<String, Object> row : counts) {
            String st = String.valueOf(row.get("status"));
            long cnt = ((Number) row.get("cnt")).longValue();
            allCount += cnt;
            summary.put(st.toLowerCase(Locale.ROOT), cnt);
        }
        long activeCount = summary.getOrDefault("booked", 0L)
                + summary.getOrDefault("checked_in", 0L)
                + summary.getOrDefault("temp_leave", 0L);
        long historyCount = summary.getOrDefault("completed", 0L)
                + summary.getOrDefault("cancelled", 0L)
                + summary.getOrDefault("no_show", 0L);
        summary.put("all", allCount);
        summary.put("active", activeCount);
        summary.put("history", historyCount);

        long total;
        List<Map<String, Object>> records;
        int offset = (page - 1) * pageSize;
        String baseSelect = "SELECT b.booking_id AS bookingId, b.room_id AS roomId, b.seat_id AS seatId, b.seat_code AS seatCode, "
                + "r.room_code AS roomCode, r.room_name AS roomName, b.booking_date AS date, "
                + "b.time_slot AS timeSlot, b.status, b.created_at AS createdAt, b.cancelled_at AS cancelledAt, "
                + "b.checked_in_at AS checkedInAt, b.temp_leave_at AS tempLeaveAt, "
                + "b.temp_leave_until AS tempLeaveUntil, b.checked_out_at AS checkedOutAt, "
                + "b.violation_reason AS violationReason "
                + "FROM room_booking b JOIN campus_room r ON r.room_id = b.room_id ";
        if (normalizedStatus == null) {
            total = allCount;
            records = jdbc.queryForList(
                    baseSelect + "WHERE b.account_id = ? AND b.archived_by_user = 0 ORDER BY b.created_at DESC, b.booking_id DESC LIMIT ? OFFSET ?",
                    accountId, pageSize, offset);
        } else if ("ACTIVE".equals(normalizedStatus)) {
            total = activeCount;
            records = jdbc.queryForList(
                    baseSelect + "WHERE b.account_id = ? AND b.archived_by_user = 0 AND b.status IN ('BOOKED', 'CHECKED_IN', 'TEMP_LEAVE') ORDER BY b.created_at DESC, b.booking_id DESC LIMIT ? OFFSET ?",
                    accountId, pageSize, offset);
        } else if ("HISTORY".equals(normalizedStatus)) {
            total = historyCount;
            records = jdbc.queryForList(
                    baseSelect + "WHERE b.account_id = ? AND b.archived_by_user = 0 AND b.status IN ('COMPLETED', 'CANCELLED', 'NO_SHOW') ORDER BY b.created_at DESC, b.booking_id DESC LIMIT ? OFFSET ?",
                    accountId, pageSize, offset);
        } else {
            total = summary.getOrDefault(normalizedStatus.toLowerCase(Locale.ROOT), 0L);
            records = jdbc.queryForList(
                    baseSelect + "WHERE b.account_id = ? AND b.archived_by_user = 0 AND b.status = ? ORDER BY b.created_at DESC, b.booking_id DESC LIMIT ? OFFSET ?",
                    accountId, normalizedStatus, pageSize, offset);
        }
        for (Map<String, Object> row : records) {
            enrichBookingRow(row, rules);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("records", records);
        result.put("total", total);
        result.put("page", page);
        result.put("pageSize", pageSize);
        result.put("summary", summary);
        return result;
    }

    @Transactional
    public int clearMyHistory(String accountId) {
        accountUsername(accountId);
        processLifecycleTimeouts();
        return jdbc.update(
                "UPDATE room_booking SET archived_by_user = 1 "
                        + "WHERE account_id = ? AND status IN ('COMPLETED', 'CANCELLED', 'NO_SHOW') AND archived_by_user = 0",
                accountId);
    }

    @Transactional
    public void cancel(String accountId, Long bookingId) {
        accountUsername(accountId);
        if (bookingId == null) {
            throw BookingException.badRequest("Booking ID is required.");
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT b.booking_id AS bookingId, b.room_id AS roomId, b.seat_code AS seatCode, "
                        + "b.booking_date AS date, b.time_slot AS timeSlot, b.status, "
                        + "r.room_code AS roomCode, r.room_name AS roomName "
                        + "FROM room_booking b JOIN campus_room r ON r.room_id = b.room_id "
                        + "WHERE b.booking_id = ? AND b.account_id = ?",
                bookingId, accountId);
        if (rows.isEmpty()) {
            throw BookingException.notFound("Booking not found, already cancelled, or not owned by this account.");
        }

        Map<String, Object> booking = rows.get(0);
        String rawStatus = String.valueOf(booking.get("status"));
        LocalDate bookingDate = toLocalDate(booking.get("date"));
        String timeSlot = String.valueOf(booking.get("timeSlot"));

        if ("CANCELLED".equals(rawStatus)) {
            throw BookingException.conflict("This booking has already been cancelled.");
        }
        if ("NO_SHOW".equals(rawStatus)) {
            throw BookingException.badRequest("Expired no-show bookings cannot be cancelled.");
        }
        if ("COMPLETED".equals(rawStatus) || isSlotEnded(bookingDate, timeSlot)) {
            throw BookingException.badRequest("Completed bookings can no longer be cancelled.");
        }
        if ("CHECKED_IN".equals(rawStatus) || "TEMP_LEAVE".equals(rawStatus)) {
            throw BookingException.badRequest("Checked-in bookings cannot be cancelled; use Check out instead.");
        }
        if (isSlotStarted(bookingDate, timeSlot)) {
            throw BookingException.badRequest("Bookings that have already started cannot be cancelled.");
        }

        int changed = jdbc.update(
                "UPDATE room_booking SET status = 'CANCELLED', cancelled_at = CURRENT_TIMESTAMP "
                        + "WHERE booking_id = ? AND account_id = ? AND status = 'BOOKED'",
                bookingId, accountId);
        if (changed == 0) {
            throw BookingException.conflict("Booking not found, already cancelled, or not owned by this account.");
        }

        Long roomId = ((Number) booking.get("roomId")).longValue();
        String roomName = String.valueOf(booking.get("roomName"));
        String roomCode = String.valueOf(booking.get("roomCode"));
        String seatCode = booking.get("seatCode") == null ? null : String.valueOf(booking.get("seatCode"));
        String seatLabel = seatCode != null ? " · Seat " + seatCode : "";
        publishNotice(accountId,
                "Room Booking · Cancelled",
                "You cancelled your booking for " + roomName + " (" + roomCode + seatLabel + ") on "
                        + bookingDate + " (" + timeSlot + "). The slot has been released.");
        notifyWaitlistForSlot(roomId, bookingDate, timeSlot, roomCode, roomName);
    }

    @Transactional
    public Map<String, Object> checkIn(String accountId, Long bookingId) {
        accountUsername(accountId);
        if (bookingId == null) throw BookingException.badRequest("Booking ID is required.");
        Map<String, Object> rules = activeRules();
        int graceMinutes = intRule(rules, "checkinGraceMinutes", 15);

        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT b.booking_id AS bookingId, b.room_id AS roomId, b.seat_id AS seatId, b.seat_code AS seatCode, "
                        + "b.booking_date AS date, b.time_slot AS timeSlot, b.status, b.temp_leave_until AS tempLeaveUntil, "
                        + "r.room_code AS roomCode, r.room_name AS roomName "
                        + "FROM room_booking b JOIN campus_room r ON r.room_id = b.room_id "
                        + "WHERE b.booking_id = ? AND b.account_id = ?",
                bookingId, accountId);
        if (rows.isEmpty()) throw BookingException.notFound("Booking not found.");

        Map<String, Object> booking = rows.get(0);
        String rawStatus = String.valueOf(booking.get("status"));
        LocalDate bookingDate = toLocalDate(booking.get("date"));
        String timeSlot = String.valueOf(booking.get("timeSlot"));
        LocalDateTime nowDt = LocalDateTime.of(campusToday(), campusNow());

        if ("BOOKED".equals(rawStatus)) {
            LocalDateTime startDt = LocalDateTime.of(bookingDate, startTime(timeSlot));
            LocalDateTime earliest = startDt.minusMinutes(15);
            LocalDateTime deadline = startDt.plusMinutes(graceMinutes);
            if (nowDt.isBefore(earliest)) {
                throw BookingException.badRequest("Check-in opens 15 minutes before the slot starts.");
            }
            if (!nowDt.isBefore(deadline)) {
                throw BookingException.badRequest("The check-in grace window has expired.");
            }
            int changed = jdbc.update(
                    "UPDATE room_booking SET status = 'CHECKED_IN', checked_in_at = CURRENT_TIMESTAMP "
                            + "WHERE booking_id = ? AND account_id = ? AND status = 'BOOKED'",
                    bookingId, accountId);
            if (changed == 0) throw BookingException.conflict("Booking status changed; refresh and retry.");
            publishNotice(accountId,
                    "Room Booking · Checked In",
                    "Checked in to " + booking.get("roomName") + " (" + booking.get("roomCode")
                            + (booking.get("seatCode") != null ? " · Seat " + booking.get("seatCode") : "")
                            + ") for " + timeSlot + ".");
        } else if ("TEMP_LEAVE".equals(rawStatus)) {
            Object untilObj = booking.get("tempLeaveUntil");
            if (untilObj != null && !nowDt.isBefore(toLocalDateTime(untilObj))) {
                throw BookingException.badRequest("Temporary leave has expired.");
            }
            int changed = jdbc.update(
                    "UPDATE room_booking SET status = 'CHECKED_IN', temp_leave_at = NULL, temp_leave_until = NULL "
                            + "WHERE booking_id = ? AND account_id = ? AND status = 'TEMP_LEAVE'",
                    bookingId, accountId);
            if (changed == 0) throw BookingException.conflict("Booking status changed; refresh and retry.");
            publishNotice(accountId,
                    "Room Booking · Returned to Seat",
                    "Welcome back! Your seat in " + booking.get("roomName") + " (" + booking.get("roomCode")
                            + (booking.get("seatCode") != null ? " · Seat " + booking.get("seatCode") : "")
                            + ") is active again.");
        } else {
            throw BookingException.conflict("Only booked or temporarily left bookings can check in.");
        }
        return loadBookingById(bookingId, rules);
    }

    @Transactional
    public Map<String, Object> tempLeave(String accountId, Long bookingId) {
        accountUsername(accountId);
        if (bookingId == null) throw BookingException.badRequest("Booking ID is required.");
        Map<String, Object> rules = activeRules();
        int tempLeaveMinutes = intRule(rules, "tempLeaveMinutes", 30);

        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT b.booking_id AS bookingId, b.seat_code AS seatCode, b.booking_date AS date, "
                        + "b.time_slot AS timeSlot, b.status, r.room_code AS roomCode, r.room_name AS roomName "
                        + "FROM room_booking b JOIN campus_room r ON r.room_id = b.room_id "
                        + "WHERE b.booking_id = ? AND b.account_id = ?",
                bookingId, accountId);
        if (rows.isEmpty()) throw BookingException.notFound("Booking not found.");

        Map<String, Object> booking = rows.get(0);
        if (!"CHECKED_IN".equals(String.valueOf(booking.get("status")))) {
            throw BookingException.conflict("Only checked-in bookings can take temporary leave.");
        }
        LocalDate bookingDate = toLocalDate(booking.get("date"));
        String timeSlot = String.valueOf(booking.get("timeSlot"));
        if (isSlotEnded(bookingDate, timeSlot)) {
            throw BookingException.badRequest("This booking slot has already ended.");
        }

        LocalDateTime nowDt = LocalDateTime.of(campusToday(), campusNow()).withNano(0);
        LocalDateTime slotEndDt = LocalDateTime.of(bookingDate, endTime(timeSlot));
        LocalDateTime until = nowDt.plusMinutes(tempLeaveMinutes);
        if (until.isAfter(slotEndDt)) until = slotEndDt;

        int changed = jdbc.update(
                "UPDATE room_booking SET status = 'TEMP_LEAVE', temp_leave_at = ?, temp_leave_until = ? "
                        + "WHERE booking_id = ? AND account_id = ? AND status = 'CHECKED_IN'",
                Timestamp.valueOf(nowDt), Timestamp.valueOf(until), bookingId, accountId);
        if (changed == 0) throw BookingException.conflict("Booking status changed; refresh and retry.");

        publishNotice(accountId,
                "Room Booking · Temporary Leave",
                "Temporary leave started for " + booking.get("roomName") + " (" + booking.get("roomCode")
                        + (booking.get("seatCode") != null ? " · Seat " + booking.get("seatCode") : "")
                        + "). Return before " + until.format(HM_FMT) + " to keep your seat.");
        return loadBookingById(bookingId, rules);
    }

    @Transactional
    public Map<String, Object> checkOut(String accountId, Long bookingId) {
        accountUsername(accountId);
        if (bookingId == null) throw BookingException.badRequest("Booking ID is required.");
        Map<String, Object> rules = activeRules();

        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT b.booking_id AS bookingId, b.room_id AS roomId, b.seat_code AS seatCode, "
                        + "b.booking_date AS date, b.time_slot AS timeSlot, b.status, "
                        + "r.room_code AS roomCode, r.room_name AS roomName "
                        + "FROM room_booking b JOIN campus_room r ON r.room_id = b.room_id "
                        + "WHERE b.booking_id = ? AND b.account_id = ?",
                bookingId, accountId);
        if (rows.isEmpty()) throw BookingException.notFound("Booking not found.");

        Map<String, Object> booking = rows.get(0);
        String rawStatus = String.valueOf(booking.get("status"));
        if (!"CHECKED_IN".equals(rawStatus) && !"TEMP_LEAVE".equals(rawStatus)) {
            throw BookingException.conflict("Only checked-in or temporary-leave bookings can check out.");
        }

        int changed = jdbc.update(
                "UPDATE room_booking SET status = 'COMPLETED', checked_out_at = CURRENT_TIMESTAMP, temp_leave_until = NULL "
                        + "WHERE booking_id = ? AND account_id = ? AND status IN ('CHECKED_IN', 'TEMP_LEAVE')",
                bookingId, accountId);
        if (changed == 0) throw BookingException.conflict("Booking status changed; refresh and retry.");

        if (ruleCreditService != null) {
            ruleCreditService.applyCompletionReward(accountId, bookingId);
        }

        Long roomId = ((Number) booking.get("roomId")).longValue();
        LocalDate bookingDate = toLocalDate(booking.get("date"));
        String timeSlot = String.valueOf(booking.get("timeSlot"));
        String roomCode = String.valueOf(booking.get("roomCode"));
        String roomName = String.valueOf(booking.get("roomName"));
        publishNotice(accountId,
                "Room Booking · Checked Out",
                "You checked out early from " + roomName + " (" + roomCode
                        + (booking.get("seatCode") != null ? " · Seat " + booking.get("seatCode") : "")
                        + ") on " + bookingDate + " (" + timeSlot + ").");
        notifyWaitlistForSlot(roomId, bookingDate, timeSlot, roomCode, roomName);
        return loadBookingById(bookingId, rules);
    }

    @Transactional
    public Map<String, Object> reportSeatFault(String accountId, Long seatId, String title, String description) {
        return reportSeatFault(accountId, seatId, "CRITICAL", title, description);
    }

    @Transactional
    public Map<String, Object> reportSeatFault(
            String accountId, Long seatId, String severity, String title, String description) {
        String reporterUsername = accountUsername(accountId);
        if (seatId == null) throw BookingException.badRequest("Seat ID is required.");
        String cleanSeverity = (severity == null || severity.trim().isEmpty())
                ? "CRITICAL"
                : severity.trim().toUpperCase(Locale.ROOT);
        if (!"MINOR".equals(cleanSeverity) && !"CRITICAL".equals(cleanSeverity)) {
            throw BookingException.badRequest("Fault severity must be MINOR or CRITICAL.");
        }
        String cleanTitle = title == null ? "" : title.trim();
        String cleanDesc = description == null ? "" : description.trim();
        if (cleanTitle.isEmpty() || cleanTitle.length() > 100) {
            throw BookingException.badRequest("Fault title must be 1 to 100 characters.");
        }
        if (cleanDesc.isEmpty() || cleanDesc.length() > 2000) {
            throw BookingException.badRequest("Fault description must be 1 to 2000 characters.");
        }

        List<Map<String, Object>> seats = jdbc.queryForList(
                "SELECT s.seat_id AS seatId, s.room_id AS roomId, s.seat_code AS seatCode, s.status, "
                        + "r.room_code AS roomCode, r.room_name AS roomName "
                        + "FROM campus_seat s JOIN campus_room r ON r.room_id = s.room_id WHERE s.seat_id = ?",
                seatId);
        if (seats.isEmpty()) throw BookingException.notFound("Seat not found.");

        Map<String, Object> seat = seats.get(0);
        String currentSeatStatus = String.valueOf(seat.get("status"));
        if ("CRITICAL".equals(cleanSeverity) && "MAINTENANCE".equals(currentSeatStatus)) {
            throw BookingException.conflict("This seat is already reported and under maintenance.");
        }

        Long roomId = seat.get("roomId") == null ? null : ((Number) seat.get("roomId")).longValue();
        String roomCode = String.valueOf(seat.get("roomCode"));
        String roomName = String.valueOf(seat.get("roomName"));
        String seatCode = String.valueOf(seat.get("seatCode"));

        Long ticketId = null;
        if (repairBridge != null) {
            ticketId = repairBridge.createSeatRepairTicket(accountId, roomCode, roomName, seatCode, cleanTitle, cleanDesc);
        }

        KeyHolder keyHolder = new GeneratedKeyHolder();
        final Long finalRoomId = roomId;
        final Long finalTicketId = ticketId;
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO booking_seat_fault(seat_id, room_id, seat_code, reporter_account_id, "
                            + "reporter_username, severity, title, description, status, m4_ticket_id) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'OPEN', ?)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, seatId);
            if (finalRoomId == null) ps.setNull(2, Types.BIGINT);
            else ps.setLong(2, finalRoomId);
            ps.setString(3, seatCode);
            ps.setString(4, accountId);
            ps.setString(5, reporterUsername);
            ps.setString(6, cleanSeverity);
            ps.setString(7, cleanTitle);
            ps.setString(8, cleanDesc);
            if (finalTicketId == null) ps.setNull(9, Types.BIGINT);
            else ps.setLong(9, finalTicketId);
            return ps;
        }, keyHolder);
        Number faultKey = keyHolder.getKey();
        Long faultId = faultKey == null ? null : faultKey.longValue();

        String nextSeatStatus = currentSeatStatus;
        if ("CRITICAL".equals(cleanSeverity)) {
            jdbc.update(
                    "UPDATE campus_seat SET status = 'MAINTENANCE', repair_ticket_id = ? WHERE seat_id = ?",
                    ticketId, seatId);
            nextSeatStatus = "MAINTENANCE";
            publishNotice(accountId,
                    "Seat Fault Reported · " + roomCode + " " + seatCode,
                    "Fault report \"" + cleanTitle + "\" submitted for " + roomName + " (" + roomCode + " · Seat " + seatCode
                            + "). The seat is temporarily marked as maintenance"
                            + (ticketId != null ? " (M4 Ticket #" + ticketId + ")." : "."));
        } else {
            publishNotice(accountId,
                    "Minor Seat Issue Reported · " + roomCode + " " + seatCode,
                    "Minor issue \"" + cleanTitle + "\" reported for " + roomName + " (" + roomCode + " · Seat " + seatCode
                            + "). The seat remains bookable with a warning badge until an administrator resolves it.");
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("faultId", faultId);
        result.put("seatId", seatId);
        result.put("roomId", roomId);
        result.put("seatCode", seatCode);
        result.put("roomCode", roomCode);
        result.put("roomName", roomName);
        result.put("severity", cleanSeverity);
        result.put("faultStatus", "OPEN");
        result.put("status", nextSeatStatus);
        result.put("repairTicketId", ticketId);
        return result;
    }

    private void enrichSeatsWithOpenFaults(Long roomId, List<Map<String, Object>> seats) {
        List<Map<String, Object>> openFaults = jdbc.queryForList(
                "SELECT fault_id AS faultId, seat_id AS seatId, severity, title, description, status, "
                        + "reporter_username AS reporterUsername, created_at AS createdAt "
                        + "FROM booking_seat_fault WHERE room_id = ? AND status IN ('OPEN', 'IN_PROGRESS') "
                        + "ORDER BY created_at DESC, fault_id DESC",
                roomId);
        Map<Long, List<Map<String, Object>>> minorBySeat = new LinkedHashMap<>();
        Map<Long, String> criticalBySeat = new LinkedHashMap<>();
        for (Map<String, Object> fault : openFaults) {
            if (fault.get("seatId") == null) continue;
            Long seatId = ((Number) fault.get("seatId")).longValue();
            String sev = String.valueOf(fault.get("severity"));
            String title = String.valueOf(fault.get("title"));
            if ("MINOR".equalsIgnoreCase(sev)) {
                Map<String, Object> compact = new LinkedHashMap<>();
                compact.put("faultId", fault.get("faultId"));
                compact.put("title", title);
                compact.put("description", fault.get("description"));
                compact.put("status", fault.get("status"));
                compact.put("reporterUsername", fault.get("reporterUsername"));
                compact.put("createdAt", fault.get("createdAt"));
                minorBySeat.computeIfAbsent(seatId, ignored -> new ArrayList<>()).add(compact);
            } else if ("CRITICAL".equalsIgnoreCase(sev)) {
                criticalBySeat.putIfAbsent(seatId, title);
            }
        }
        for (Map<String, Object> seat : seats) {
            Long seatId = seat.get("seatId") == null ? null : ((Number) seat.get("seatId")).longValue();
            List<Map<String, Object>> minorList = seatId == null
                    ? Collections.emptyList()
                    : minorBySeat.getOrDefault(seatId, Collections.emptyList());
            seat.put("minorFaultCount", minorList.size());
            seat.put("minorFaults", minorList);
            String summary = minorList.isEmpty()
                    ? null
                    : minorList.stream()
                            .map(item -> String.valueOf(item.get("title")))
                            .distinct()
                            .limit(2)
                            .collect(Collectors.joining("; "));
            seat.put("minorFaultSummary", summary);
            seat.put("criticalFaultSummary", seatId == null ? null : criticalBySeat.get(seatId));
        }
    }

    @Transactional
    public Map<String, Object> joinWaitlist(String accountId, Long roomId, LocalDate date, String slot) {
        accountUsername(accountId);
        Map<String, Object> rules = activeRules();
        validateDate(date, intRule(rules, "advanceDays", 30));
        if (roomId == null) throw BookingException.badRequest("Room is required.");
        if (slot == null || !TIME_SLOTS.contains(slot)) {
            throw BookingException.badRequest("Choose one of the available fixed time slots.");
        }
        if (isSlotStarted(date, slot)) {
            throw BookingException.badRequest("Cannot join waitlist for a slot that has already started.");
        }
        if (ruleCreditService != null) ruleCreditService.assertNotBanned(accountId);

        List<Map<String, Object>> rooms = jdbc.queryForList(
                "SELECT room_id AS roomId, room_code AS roomCode, room_name AS roomName "
                        + "FROM campus_room WHERE room_id = ? AND active = 1",
                roomId);
        if (rooms.isEmpty()) throw BookingException.notFound("The selected room is unavailable.");

        Integer ownBooking = jdbc.queryForObject(
                "SELECT COUNT(*) FROM room_booking WHERE account_id = ? AND booking_date = ? AND time_slot = ? "
                        + "AND status IN ('BOOKED', 'CHECKED_IN', 'TEMP_LEAVE')",
                Integer.class, accountId, date, slot);
        if (ownBooking != null && ownBooking > 0) {
            throw BookingException.conflict("You already hold a booking during this time slot.");
        }

        Integer existingWait = jdbc.queryForObject(
                "SELECT COUNT(*) FROM booking_waitlist WHERE account_id = ? AND room_id = ? "
                        + "AND booking_date = ? AND time_slot = ? AND status = 'WAITING'",
                Integer.class, accountId, roomId, date, slot);
        if (existingWait != null && existingWait > 0) {
            throw BookingException.conflict("You are already on the waitlist for this slot.");
        }

        Integer availableSeats = jdbc.queryForObject(
                "SELECT COUNT(*) FROM campus_seat WHERE room_id = ? AND status = 'AVAILABLE'", Integer.class, roomId);
        Integer occupiedSeats = jdbc.queryForObject(
                "SELECT COUNT(*) FROM room_booking WHERE room_id = ? AND booking_date = ? AND time_slot = ? "
                        + "AND status IN ('BOOKED', 'CHECKED_IN', 'TEMP_LEAVE')",
                Integer.class, roomId, date, slot);
        if (availableSeats != null && occupiedSeats != null && availableSeats > occupiedSeats) {
            throw BookingException.conflict("A seat is currently available for this slot — book it directly.");
        }

        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO booking_waitlist(room_id, account_id, booking_date, time_slot, status) "
                            + "VALUES (?, ?, ?, ?, 'WAITING')",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, roomId);
            ps.setString(2, accountId);
            ps.setDate(3, Date.valueOf(date));
            ps.setString(4, slot);
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        return jdbc.queryForMap(
                "SELECT w.waitlist_id AS waitlistId, w.room_id AS roomId, r.room_code AS roomCode, "
                        + "r.room_name AS roomName, w.booking_date AS date, w.time_slot AS timeSlot, "
                        + "w.status, w.created_at AS createdAt "
                        + "FROM booking_waitlist w JOIN campus_room r ON r.room_id = w.room_id WHERE w.waitlist_id = ?",
                key.longValue());
    }

    public List<Map<String, Object>> listMyWaitlist(String accountId) {
        accountUsername(accountId);
        return jdbc.queryForList(
                "SELECT w.waitlist_id AS waitlistId, w.room_id AS roomId, r.room_code AS roomCode, "
                        + "r.room_name AS roomName, w.booking_date AS date, w.time_slot AS timeSlot, "
                        + "w.status, w.created_at AS createdAt, w.notified_at AS notifiedAt "
                        + "FROM booking_waitlist w JOIN campus_room r ON r.room_id = w.room_id "
                        + "WHERE w.account_id = ? AND w.status IN ('WAITING', 'NOTIFIED') "
                        + "AND w.booking_date >= ? ORDER BY w.booking_date ASC, w.time_slot ASC",
                accountId, campusToday());
    }

    @Transactional
    public void leaveWaitlist(String accountId, Long waitlistId) {
        accountUsername(accountId);
        if (waitlistId == null) throw BookingException.badRequest("Waitlist ID is required.");
        int changed = jdbc.update(
                "UPDATE booking_waitlist SET status = 'CANCELLED' "
                        + "WHERE waitlist_id = ? AND account_id = ? AND status IN ('WAITING', 'NOTIFIED')",
                waitlistId, accountId);
        if (changed == 0) {
            throw BookingException.notFound("Waitlist entry not found.");
        }
    }

    public Map<String, Object> listAllBookingsForAdmin(
            String statusFilter, Long roomId, LocalDate date, String search, int page, int pageSize) {
        validatePage(page, pageSize);
        String normalizedStatus = normalizeStatusFilter(statusFilter);
        String trimmedSearch = search == null ? "" : search.trim();
        if (trimmedSearch.length() > 100) {
            throw BookingException.badRequest("Search query must not exceed 100 characters.");
        }

        processLifecycleTimeouts();
        Map<String, Object> rules = activeRules();

        Map<String, Long> summary = emptySummary();
        List<Map<String, Object>> counts = jdbc.queryForList(
                "SELECT status, COUNT(*) AS cnt FROM room_booking GROUP BY status");
        long allCount = 0L;
        for (Map<String, Object> row : counts) {
            String st = String.valueOf(row.get("status"));
            long cnt = ((Number) row.get("cnt")).longValue();
            allCount += cnt;
            summary.put(st.toLowerCase(Locale.ROOT), cnt);
        }
        summary.put("all", allCount);

        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> params = new ArrayList<>();
        if (normalizedStatus != null) {
            where.append(" AND b.status = ?");
            params.add(normalizedStatus);
        }
        if (roomId != null) {
            where.append(" AND b.room_id = ?");
            params.add(roomId);
        }
        if (date != null) {
            where.append(" AND b.booking_date = ?");
            params.add(date);
        }
        if (!trimmedSearch.isEmpty()) {
            String pattern = "%" + trimmedSearch.toLowerCase(Locale.ROOT) + "%";
            where.append(" AND (LOWER(COALESCE(b.account_id, '')) LIKE ? OR LOWER(b.username) LIKE ? "
                    + "OR LOWER(r.room_code) LIKE ? OR LOWER(r.room_name) LIKE ? OR LOWER(COALESCE(b.seat_code, '')) LIKE ?)");
            params.add(pattern);
            params.add(pattern);
            params.add(pattern);
            params.add(pattern);
            params.add(pattern);
        }

        String countSql = "SELECT COUNT(*) FROM room_booking b JOIN campus_room r ON r.room_id = b.room_id" + where;
        Long totalObj = jdbc.queryForObject(countSql, Long.class, params.toArray());
        long total = totalObj == null ? 0L : totalObj;

        List<Object> pageParams = new ArrayList<>(params);
        pageParams.add(pageSize);
        pageParams.add((page - 1) * pageSize);

        String dataSql = "SELECT b.booking_id AS bookingId, b.room_id AS roomId, b.seat_id AS seatId, b.seat_code AS seatCode, "
                + "r.room_code AS roomCode, r.room_name AS roomName, b.account_id AS accountId, b.username, "
                + "b.booking_date AS date, b.time_slot AS timeSlot, b.status, b.created_at AS createdAt, "
                + "b.cancelled_at AS cancelledAt, b.checked_in_at AS checkedInAt, b.temp_leave_at AS tempLeaveAt, "
                + "b.temp_leave_until AS tempLeaveUntil, b.checked_out_at AS checkedOutAt, b.violation_reason AS violationReason "
                + "FROM room_booking b JOIN campus_room r ON r.room_id = b.room_id"
                + where
                + " ORDER BY b.created_at DESC, b.booking_id DESC LIMIT ? OFFSET ?";
        List<Map<String, Object>> records = jdbc.queryForList(dataSql, pageParams.toArray());
        for (Map<String, Object> row : records) {
            enrichBookingRow(row, rules);
            String st = String.valueOf(row.get("status"));
            row.put("adminCancellable", isActiveLifecycleStatus(st));
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("records", records);
        result.put("total", total);
        result.put("page", page);
        result.put("pageSize", pageSize);
        result.put("summary", summary);
        return result;
    }

    @Transactional
    public void adminCancelBooking(String adminAccountId, Long bookingId, String reason) {
        accountUsername(adminAccountId);
        if (bookingId == null) {
            throw BookingException.badRequest("Booking ID is required.");
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT b.booking_id AS bookingId, b.room_id AS roomId, b.seat_code AS seatCode, b.account_id AS accountId, "
                        + "b.booking_date AS date, b.time_slot AS timeSlot, b.status, r.room_code AS roomCode, r.room_name AS roomName "
                        + "FROM room_booking b JOIN campus_room r ON r.room_id = b.room_id WHERE b.booking_id = ?",
                bookingId);
        if (rows.isEmpty()) {
            throw BookingException.notFound("Booking not found.");
        }

        Map<String, Object> booking = rows.get(0);
        String rawStatus = String.valueOf(booking.get("status"));
        LocalDate bookingDate = toLocalDate(booking.get("date"));
        String timeSlot = String.valueOf(booking.get("timeSlot"));

        if ("CANCELLED".equals(rawStatus)) {
            throw BookingException.conflict("This booking has already been cancelled.");
        }
        if ("COMPLETED".equals(rawStatus) || "NO_SHOW".equals(rawStatus) || isSlotEnded(bookingDate, timeSlot)) {
            throw BookingException.badRequest("Completed or closed bookings can no longer be cancelled.");
        }

        int changed = jdbc.update(
                "UPDATE room_booking SET status = 'CANCELLED', cancelled_at = CURRENT_TIMESTAMP, temp_leave_until = NULL "
                        + "WHERE booking_id = ? AND status IN ('BOOKED', 'CHECKED_IN', 'TEMP_LEAVE')",
                bookingId);
        if (changed == 0) {
            throw BookingException.conflict("Booking could not be cancelled because its status changed.");
        }

        String cleanReason = reason == null || reason.trim().isEmpty()
                ? "Cancelled by administrator."
                : reason.trim();
        Long roomId = ((Number) booking.get("roomId")).longValue();
        String roomName = String.valueOf(booking.get("roomName"));
        String roomCode = String.valueOf(booking.get("roomCode"));
        String seatCode = booking.get("seatCode") == null ? null : String.valueOf(booking.get("seatCode"));
        String seatLabel = seatCode != null ? " · Seat " + seatCode : "";
        String targetAccountId = booking.get("accountId") == null ? null : String.valueOf(booking.get("accountId"));

        if (ruleCreditService != null) {
            ruleCreditService.recordAudit(adminAccountId, "FORCE_CANCEL", "BOOKING", String.valueOf(bookingId),
                    "target=" + targetAccountId + ", room=" + roomCode + seatLabel + ", reason=" + cleanReason);
        }
        if (targetAccountId != null && !targetAccountId.trim().isEmpty()) {
            publishNotice(targetAccountId,
                    "Room Booking · Cancelled by Administrator",
                    "An administrator cancelled your booking for " + roomName + " (" + roomCode + seatLabel + ") on "
                            + bookingDate + " (" + timeSlot + "). Reason: " + cleanReason);
        }
        notifyWaitlistForSlot(roomId, bookingDate, timeSlot, roomCode, roomName);
    }

    @Transactional
    public void adminMarkViolation(String adminAccountId, Long bookingId, String reason) {
        accountUsername(adminAccountId);
        if (bookingId == null) throw BookingException.badRequest("Booking ID is required.");
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT b.booking_id AS bookingId, b.room_id AS roomId, b.seat_code AS seatCode, b.account_id AS accountId, "
                        + "b.booking_date AS date, b.time_slot AS timeSlot, b.status, r.room_code AS roomCode, r.room_name AS roomName "
                        + "FROM room_booking b JOIN campus_room r ON r.room_id = b.room_id WHERE b.booking_id = ?",
                bookingId);
        if (rows.isEmpty()) throw BookingException.notFound("Booking not found.");

        Map<String, Object> booking = rows.get(0);
        String rawStatus = String.valueOf(booking.get("status"));
        if (!isActiveLifecycleStatus(rawStatus)) {
            throw BookingException.conflict("Only active bookings can be marked as a no-show violation.");
        }

        String cleanReason = reason == null || reason.trim().isEmpty()
                ? "Marked as vacant / no-show by inspector"
                : reason.trim();
        int changed = jdbc.update(
                "UPDATE room_booking SET status = 'NO_SHOW', violation_reason = ?, temp_leave_until = NULL "
                        + "WHERE booking_id = ? AND status IN ('BOOKED', 'CHECKED_IN', 'TEMP_LEAVE')",
                cleanReason.length() > 120 ? cleanReason.substring(0, 120) : cleanReason, bookingId);
        if (changed == 0) {
            throw BookingException.conflict("Booking status changed; refresh and try again.");
        }

        Long roomId = ((Number) booking.get("roomId")).longValue();
        LocalDate bookingDate = toLocalDate(booking.get("date"));
        String timeSlot = String.valueOf(booking.get("timeSlot"));
        String roomCode = String.valueOf(booking.get("roomCode"));
        String roomName = String.valueOf(booking.get("roomName"));
        String seatCode = booking.get("seatCode") == null ? null : String.valueOf(booking.get("seatCode"));
        String seatLabel = seatCode != null ? " · Seat " + seatCode : "";
        String targetAccountId = booking.get("accountId") == null ? null : String.valueOf(booking.get("accountId"));

        if (ruleCreditService != null) {
            ruleCreditService.recordAudit(adminAccountId, "MARK_VIOLATION", "BOOKING", String.valueOf(bookingId),
                    "target=" + targetAccountId + ", room=" + roomCode + seatLabel + ", reason=" + cleanReason);
            if (targetAccountId != null && !targetAccountId.trim().isEmpty()) {
                ruleCreditService.applyViolationPenalty(
                        targetAccountId, bookingId,
                        "Violation recorded for " + roomCode + seatLabel + " on " + bookingDate + " (" + timeSlot + "): " + cleanReason);
            }
        }
        notifyWaitlistForSlot(roomId, bookingDate, timeSlot, roomCode, roomName);
    }

    public List<Map<String, Object>> listAllRoomsForAdmin() {
        LocalDate today = campusToday();
        String currentHm = campusNow().format(TIME_FORMATTER);
        return jdbc.queryForList(
                "SELECT r.room_id AS roomId, r.room_code AS roomCode, r.room_name AS roomName, "
                        + "r.capacity, r.active, "
                        + "(SELECT COUNT(*) FROM room_booking b WHERE b.room_id = r.room_id "
                        + "AND b.status IN ('BOOKED', 'CHECKED_IN', 'TEMP_LEAVE') "
                        + "AND (b.booking_date > ? OR (b.booking_date = ? AND SUBSTRING(b.time_slot, 7, 5) > ?))) "
                        + "AS activeBookingCount "
                        + "FROM campus_room r ORDER BY r.room_code",
                today, today, currentHm);
    }

    @Transactional
    public Map<String, Object> createRoomForAdmin(String roomCode, String roomName, Integer capacity) {
        String cleanCode = roomCode == null ? "" : roomCode.trim().toUpperCase(Locale.ROOT);
        String cleanName = roomName == null ? "" : roomName.trim();
        if (cleanCode.isEmpty() || cleanCode.length() > 30) {
            throw BookingException.badRequest("Room code must be 1 to 30 characters.");
        }
        if (cleanName.isEmpty() || cleanName.length() > 100) {
            throw BookingException.badRequest("Room name must be 1 to 100 characters.");
        }
        if (capacity == null || capacity < 1 || capacity > 500) {
            throw BookingException.badRequest("Capacity must be between 1 and 500.");
        }

        KeyHolder keyHolder = new GeneratedKeyHolder();
        try {
            jdbc.update(connection -> {
                PreparedStatement ps = connection.prepareStatement(
                        "INSERT INTO campus_room(room_code, room_name, capacity, active) VALUES (?, ?, ?, 1)",
                        Statement.RETURN_GENERATED_KEYS);
                ps.setString(1, cleanCode);
                ps.setString(2, cleanName);
                ps.setInt(3, capacity);
                return ps;
            }, keyHolder);
        } catch (DuplicateKeyException e) {
            throw BookingException.conflict("A room with that code already exists.");
        }

        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("Room insertion did not return a generated room ID.");
        }
        return loadAdminRoom(key.longValue());
    }

    @Transactional
    public Map<String, Object> updateRoomForAdmin(Long roomId, String roomName, Integer capacity, Boolean active) {
        if (roomId == null) {
            throw BookingException.badRequest("Room ID is required.");
        }
        Integer exists = jdbc.queryForObject("SELECT COUNT(*) FROM campus_room WHERE room_id = ?", Integer.class, roomId);
        if (exists == null || exists == 0) {
            throw BookingException.notFound("Room not found.");
        }
        if (roomName == null && capacity == null && active == null) {
            throw BookingException.badRequest("Provide at least one room field to update.");
        }

        StringBuilder sql = new StringBuilder("UPDATE campus_room SET ");
        List<Object> params = new ArrayList<>();
        if (roomName != null) {
            String cleanName = roomName.trim();
            if (cleanName.isEmpty() || cleanName.length() > 100) {
                throw BookingException.badRequest("Room name must be 1 to 100 characters.");
            }
            sql.append("room_name = ?, ");
            params.add(cleanName);
        }
        if (capacity != null) {
            if (capacity < 1 || capacity > 500) {
                throw BookingException.badRequest("Capacity must be between 1 and 500.");
            }
            sql.append("capacity = ?, ");
            params.add(capacity);
        }
        if (active != null) {
            sql.append("active = ?, ");
            params.add(active ? 1 : 0);
        }
        sql.setLength(sql.length() - 2);
        sql.append(" WHERE room_id = ?");
        params.add(roomId);
        jdbc.update(sql.toString(), params.toArray());
        return loadAdminRoom(roomId);
    }

    public void processLifecycleTimeouts() {
        Map<String, Object> rules = activeRules();
        int graceMinutes = intRule(rules, "checkinGraceMinutes", 15);
        LocalDate today = campusToday();
        LocalTime now = campusNow();
        LocalDateTime nowDt = LocalDateTime.of(today, now);
        String currentHm = now.format(TIME_FORMATTER);

        // 1. Checked-in bookings whose slot has ended become COMPLETED.
        List<Map<String, Object>> endedCheckIns = jdbc.queryForList(
                "SELECT booking_id AS bookingId, account_id AS accountId FROM room_booking "
                        + "WHERE status = 'CHECKED_IN' AND (booking_date < ? OR (booking_date = ? AND SUBSTRING(time_slot, 7, 5) <= ?))",
                today, today, currentHm);
        for (Map<String, Object> row : endedCheckIns) {
            Long bookingId = ((Number) row.get("bookingId")).longValue();
            int changed = jdbc.update(
                    "UPDATE room_booking SET status = 'COMPLETED', checked_out_at = CURRENT_TIMESTAMP "
                            + "WHERE booking_id = ? AND status = 'CHECKED_IN'",
                    bookingId);
            if (changed > 0 && row.get("accountId") != null && ruleCreditService != null) {
                ruleCreditService.applyCompletionReward(String.valueOf(row.get("accountId")), bookingId);
            }
        }

        // 2. Expired temporary leaves become NO_SHOW with violation penalty and waitlist alert.
        List<Map<String, Object>> expiredLeaves = jdbc.queryForList(
                "SELECT b.booking_id AS bookingId, b.room_id AS roomId, b.seat_code AS seatCode, "
                        + "b.account_id AS accountId, b.booking_date AS date, b.time_slot AS timeSlot, "
                        + "r.room_code AS roomCode, r.room_name AS roomName "
                        + "FROM room_booking b JOIN campus_room r ON r.room_id = b.room_id "
                        + "WHERE b.status = 'TEMP_LEAVE' AND b.temp_leave_until IS NOT NULL AND b.temp_leave_until <= ?",
                Timestamp.valueOf(nowDt));
        for (Map<String, Object> row : expiredLeaves) {
            Long bookingId = ((Number) row.get("bookingId")).longValue();
            int changed = jdbc.update(
                    "UPDATE room_booking SET status = 'NO_SHOW', violation_reason = 'TEMP_LEAVE_TIMEOUT', temp_leave_until = NULL "
                            + "WHERE booking_id = ? AND status = 'TEMP_LEAVE'",
                    bookingId);
            if (changed > 0) {
                handleTimeoutPenaltyAndWaitlist(row, "Temporary leave exceeded for ");
            }
        }

        // 3. Past-due BOOKED rows: seat-level or today bookings past check-in grace become NO_SHOW;
        //    legacy room-only bookings from prior dates complete gracefully.
        List<Map<String, Object>> overdueBooked = jdbc.queryForList(
                "SELECT b.booking_id AS bookingId, b.room_id AS roomId, b.seat_id AS seatId, b.seat_code AS seatCode, "
                        + "b.account_id AS accountId, b.booking_date AS date, b.time_slot AS timeSlot, "
                        + "r.room_code AS roomCode, r.room_name AS roomName "
                        + "FROM room_booking b JOIN campus_room r ON r.room_id = b.room_id "
                        + "WHERE b.status = 'BOOKED' AND b.account_id IS NOT NULL AND b.booking_date <= ?",
                today);
        for (Map<String, Object> row : overdueBooked) {
            LocalDate bDate = toLocalDate(row.get("date"));
            String slot = String.valueOf(row.get("timeSlot"));
            Long bookingId = ((Number) row.get("bookingId")).longValue();
            if (bDate.isBefore(today) && row.get("seatId") == null) {
                jdbc.update("UPDATE room_booking SET status = 'COMPLETED' WHERE booking_id = ? AND status = 'BOOKED'",
                        bookingId);
                continue;
            }
            LocalDateTime deadline = LocalDateTime.of(bDate, startTime(slot)).plusMinutes(graceMinutes);
            if (!nowDt.isBefore(deadline)) {
                int changed = jdbc.update(
                        "UPDATE room_booking SET status = 'NO_SHOW', violation_reason = 'CHECKIN_TIMEOUT' "
                                + "WHERE booking_id = ? AND status = 'BOOKED'",
                        bookingId);
                if (changed > 0) {
                    handleTimeoutPenaltyAndWaitlist(row, "Missed check-in window for ");
                }
            }
        }
    }

    private void handleTimeoutPenaltyAndWaitlist(Map<String, Object> row, String prefix) {
        Long bookingId = ((Number) row.get("bookingId")).longValue();
        Long roomId = ((Number) row.get("roomId")).longValue();
        LocalDate bDate = toLocalDate(row.get("date"));
        String slot = String.valueOf(row.get("timeSlot"));
        String roomCode = String.valueOf(row.get("roomCode"));
        String roomName = String.valueOf(row.get("roomName"));
        String seatCode = row.get("seatCode") == null ? null : String.valueOf(row.get("seatCode"));
        String seatLabel = seatCode != null ? " · Seat " + seatCode : "";
        String acc = row.get("accountId") == null ? null : String.valueOf(row.get("accountId"));

        if (acc != null && ruleCreditService != null) {
            ruleCreditService.applyViolationPenalty(acc, bookingId,
                    prefix + roomCode + seatLabel + " on " + bDate + " (" + slot + ")");
        }
        notifyWaitlistForSlot(roomId, bDate, slot, roomCode, roomName);
    }

    private void notifyWaitlistForSlot(
            Long roomId, LocalDate bookingDate, String timeSlot, String roomCode, String roomName) {
        if (isSlotEnded(bookingDate, timeSlot)) return;
        List<Map<String, Object>> waiters = jdbc.queryForList(
                "SELECT waitlist_id AS waitlistId, account_id AS accountId FROM booking_waitlist "
                        + "WHERE room_id = ? AND booking_date = ? AND time_slot = ? AND status = 'WAITING' "
                        + "ORDER BY created_at ASC, waitlist_id ASC LIMIT 1",
                roomId, bookingDate, timeSlot);
        if (waiters.isEmpty()) return;

        Long waitlistId = ((Number) waiters.get(0).get("waitlistId")).longValue();
        String waiterAccount = String.valueOf(waiters.get(0).get("accountId"));
        int updated = jdbc.update(
                "UPDATE booking_waitlist SET status = 'NOTIFIED', notified_at = CURRENT_TIMESTAMP "
                        + "WHERE waitlist_id = ? AND status = 'WAITING'",
                waitlistId);
        if (updated > 0) {
            publishNotice(waiterAccount,
                    "Room Booking · Waitlist Seat Available",
                    "A seat just opened in " + roomName + " (" + roomCode + ") on "
                            + bookingDate + " (" + timeSlot + "). Open Room Booking to claim it.");
        }
    }

    private Map<String, Object> loadBookingById(Long bookingId, Map<String, Object> rules) {
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT b.booking_id AS bookingId, b.room_id AS roomId, b.seat_id AS seatId, b.seat_code AS seatCode, "
                        + "r.room_code AS roomCode, r.room_name AS roomName, b.booking_date AS date, "
                        + "b.time_slot AS timeSlot, b.status, b.created_at AS createdAt, b.cancelled_at AS cancelledAt, "
                        + "b.checked_in_at AS checkedInAt, b.temp_leave_at AS tempLeaveAt, "
                        + "b.temp_leave_until AS tempLeaveUntil, b.checked_out_at AS checkedOutAt, "
                        + "b.violation_reason AS violationReason "
                        + "FROM room_booking b JOIN campus_room r ON r.room_id = b.room_id WHERE b.booking_id = ?",
                bookingId);
        enrichBookingRow(row, rules);
        return row;
    }

    private Map<String, Object> loadAdminRoom(Long roomId) {
        LocalDate today = campusToday();
        String currentHm = campusNow().format(TIME_FORMATTER);
        return jdbc.queryForMap(
                "SELECT r.room_id AS roomId, r.room_code AS roomCode, r.room_name AS roomName, "
                        + "r.capacity, r.active, "
                        + "(SELECT COUNT(*) FROM room_booking b WHERE b.room_id = r.room_id "
                        + "AND b.status IN ('BOOKED', 'CHECKED_IN', 'TEMP_LEAVE') "
                        + "AND (b.booking_date > ? OR (b.booking_date = ? AND SUBSTRING(b.time_slot, 7, 5) > ?))) "
                        + "AS activeBookingCount "
                        + "FROM campus_room r WHERE r.room_id = ?",
                today, today, currentHm, roomId);
    }

    private void enrichBookingRow(Map<String, Object> row, Map<String, Object> rules) {
        String rawStatus = String.valueOf(row.get("status"));
        LocalDate bookingDate = toLocalDate(row.get("date"));
        String timeSlot = String.valueOf(row.get("timeSlot"));
        String effective = effectiveStatus(rawStatus, bookingDate, timeSlot);
        row.put("status", effective);

        int graceMinutes = intRule(rules, "checkinGraceMinutes", 15);
        LocalDateTime nowDt = LocalDateTime.of(campusToday(), campusNow());
        LocalDateTime startDt = LocalDateTime.of(bookingDate, startTime(timeSlot));
        boolean inCheckInWindow = "BOOKED".equals(effective)
                && !nowDt.isBefore(startDt.minusMinutes(15))
                && nowDt.isBefore(startDt.plusMinutes(graceMinutes));
        boolean validTempLeave = "TEMP_LEAVE".equals(effective)
                && (row.get("tempLeaveUntil") == null || nowDt.isBefore(toLocalDateTime(row.get("tempLeaveUntil"))));

        row.put("cancellable", "BOOKED".equals(effective) && !isSlotStarted(bookingDate, timeSlot));
        row.put("canCheckIn", inCheckInWindow || validTempLeave);
        row.put("canTempLeave", "CHECKED_IN".equals(effective) && !isSlotEnded(bookingDate, timeSlot));
        row.put("canCheckOut", ("CHECKED_IN".equals(effective) || "TEMP_LEAVE".equals(effective)) && !isSlotEnded(bookingDate, timeSlot));
    }

    private String effectiveStatus(String rawStatus, LocalDate date, String slot) {
        if ("CANCELLED".equals(rawStatus) || "NO_SHOW".equals(rawStatus) || "COMPLETED".equals(rawStatus)) {
            return rawStatus;
        }
        if ("CHECKED_IN".equals(rawStatus) && isSlotEnded(date, slot)) {
            return "COMPLETED";
        }
        if ("BOOKED".equals(rawStatus) && isSlotEnded(date, slot)) {
            return "COMPLETED";
        }
        return rawStatus;
    }

    private boolean isActiveLifecycleStatus(String status) {
        return "BOOKED".equals(status) || "CHECKED_IN".equals(status) || "TEMP_LEAVE".equals(status);
    }

    private Map<String, Object> activeRules() {
        if (ruleCreditService != null) return ruleCreditService.getRuleConfig();
        Map<String, Object> defaults = new LinkedHashMap<>();
        defaults.put("dailyLimit", dailyLimit);
        defaults.put("maxActiveBookings", maxActiveBookings);
        defaults.put("advanceDays", 30);
        defaults.put("checkinGraceMinutes", 15);
        defaults.put("tempLeaveMinutes", 30);
        defaults.put("noShowPenalty", 20);
        defaults.put("minCreditScore", 60);
        defaults.put("banDays", 3);
        return defaults;
    }

    private int intRule(String key, int fallback) {
        return intRule(activeRules(), key, fallback);
    }

    private int intRule(Map<String, Object> rules, String key, int fallback) {
        if (rules == null) return fallback;
        Object val = rules.get(key);
        return val instanceof Number ? ((Number) val).intValue() : fallback;
    }

    private void publishNotice(String accountId, String title, String content) {
        if (notificationBridge != null) {
            notificationBridge.notifyBookingEvent(accountId, title, content);
        }
    }

    private String accountUsername(String accountId) {
        if (accountId != null) {
            int separator = accountId.indexOf(':');
            if (separator > 0) {
                String role = accountId.substring(0, separator);
                String username = accountId.substring(separator + 1);
                if (("stu".equals(role) || "admin".equals(role) || "dormManager".equals(role))
                        && !username.trim().isEmpty() && username.length() <= 50) {
                    return username;
                }
            }
        }
        throw BookingException.unauthorized("A signed-in account identifier is required.");
    }

    private void validateDate(LocalDate date, int advanceDays) {
        LocalDate today = campusToday();
        if (date == null || date.isBefore(today) || date.isAfter(today.plusDays(advanceDays))) {
            throw BookingException.badRequest("Choose a date from today through the next " + advanceDays + " days.");
        }
    }

    private void validatePage(int page, int pageSize) {
        if (page < 1 || page > 100000 || pageSize < 1 || pageSize > 50) {
            throw BookingException.badRequest("Invalid page number or page size.");
        }
    }

    private String normalizeStatusFilter(String statusFilter) {
        if (statusFilter == null || statusFilter.trim().isEmpty()) {
            return null;
        }
        String upper = statusFilter.trim().toUpperCase(Locale.ROOT);
        if ("ALL".equals(upper)) {
            return null;
        }
        if ("BOOKED".equals(upper) || "CHECKED_IN".equals(upper) || "TEMP_LEAVE".equals(upper)
                || "COMPLETED".equals(upper) || "CANCELLED".equals(upper) || "NO_SHOW".equals(upper)
                || "ACTIVE".equals(upper) || "HISTORY".equals(upper)) {
            return upper;
        }
        throw BookingException.badRequest("Invalid booking status filter.");
    }

    private Map<String, Long> emptySummary() {
        Map<String, Long> summary = new LinkedHashMap<>();
        summary.put("all", 0L);
        summary.put("active", 0L);
        summary.put("history", 0L);
        summary.put("booked", 0L);
        summary.put("checked_in", 0L);
        summary.put("temp_leave", 0L);
        summary.put("completed", 0L);
        summary.put("cancelled", 0L);
        summary.put("no_show", 0L);
        return summary;
    }

    private LocalDate campusToday() {
        return LocalDate.now(clock);
    }

    private LocalTime campusNow() {
        return LocalTime.now(clock);
    }

    private LocalTime startTime(String slot) {
        return LocalTime.parse(slot.substring(0, 5));
    }

    private LocalTime endTime(String slot) {
        return LocalTime.parse(slot.substring(6, 11));
    }

    private boolean isSlotStarted(LocalDate date, String slot) {
        LocalDate today = campusToday();
        if (date.isBefore(today)) return true;
        if (date.isAfter(today)) return false;
        return !campusNow().isBefore(startTime(slot));
    }

    private boolean isSlotEnded(LocalDate date, String slot) {
        LocalDate today = campusToday();
        if (date.isBefore(today)) return true;
        if (date.isAfter(today)) return false;
        return !campusNow().isBefore(endTime(slot));
    }

    private LocalDate toLocalDate(Object value) {
        if (value instanceof LocalDate) return (LocalDate) value;
        if (value instanceof Date) return ((Date) value).toLocalDate();
        return LocalDate.parse(String.valueOf(value).substring(0, 10));
    }

    private LocalDateTime toLocalDateTime(Object value) {
        if (value instanceof LocalDateTime) return (LocalDateTime) value;
        if (value instanceof Timestamp) return ((Timestamp) value).toLocalDateTime();
        return LocalDateTime.parse(String.valueOf(value).replace(' ', 'T').substring(0, 19));
    }
}
