package com.example.springboot.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.Resource;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Administrator operations for M3 rooms, individual seats, analytics dashboard, and audit log.
 */
@Service
public class BookingAdminService {
    private static final ZoneId CAMPUS_ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm");

    @Resource
    private JdbcTemplate jdbc;

    @Autowired(required = false)
    private BookingRuleCreditService ruleCreditService;

    @Autowired(required = false)
    private BookingRepairBridge repairBridge;

    @Autowired(required = false)
    private BookingNotificationBridge notificationBridge;

    private Clock clock = Clock.system(CAMPUS_ZONE);

    public List<Map<String, Object>> listAllRoomsWithSeats() {
        if (repairBridge != null) repairBridge.syncResolvedSeatRepairs();
        LocalDate today = LocalDate.now(clock);
        String currentHm = LocalTime.now(clock).format(TIME_FORMATTER);
        List<Map<String, Object>> rooms = jdbc.queryForList(
                "SELECT r.room_id AS roomId, r.room_code AS roomCode, r.room_name AS roomName, "
                        + "r.capacity, r.active, "
                        + "(SELECT COUNT(*) FROM room_booking b WHERE b.room_id = r.room_id "
                        + "AND b.status IN ('BOOKED', 'CHECKED_IN', 'TEMP_LEAVE') "
                        + "AND (b.booking_date > ? OR (b.booking_date = ? AND SUBSTRING(b.time_slot, 7, 5) > ?))) "
                        + "AS activeBookingCount "
                        + "FROM campus_room r ORDER BY r.room_code",
                today, today, currentHm);
        for (Map<String, Object> room : rooms) {
            Long roomId = ((Number) room.get("roomId")).longValue();
            int cap = ((Number) room.get("capacity")).intValue();
            ensureRoomSeats(roomId, cap);
            room.put("seats", loadSeats(roomId));
        }
        return rooms;
    }

    public List<Map<String, Object>> listSeatsForRoom(Long roomId) {
        if (roomId == null) throw BookingException.badRequest("Room ID is required.");
        List<Map<String, Object>> rooms = jdbc.queryForList(
                "SELECT room_id AS roomId, capacity FROM campus_room WHERE room_id = ?", roomId);
        if (rooms.isEmpty()) throw BookingException.notFound("Room not found.");
        if (repairBridge != null) repairBridge.syncResolvedSeatRepairs();
        int cap = ((Number) rooms.get(0).get("capacity")).intValue();
        ensureRoomSeats(roomId, cap);
        return loadSeats(roomId);
    }

    @Transactional
    public Map<String, Object> createRoomWithSeats(
            String adminAccountId, String roomCode, String roomName, Integer capacity) {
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
        if (key == null) throw new IllegalStateException("Room insertion did not return a generated room ID.");
        long roomId = key.longValue();
        for (int n = 1; n <= capacity; n++) {
            insertSeatRow(roomId, n, true, n % 2 == 1);
        }
        audit(adminAccountId, "CREATE_ROOM", "ROOM", String.valueOf(roomId),
                cleanCode + " · " + cleanName + " (capacity=" + capacity + ")");
        return loadSingleRoom(roomId);
    }

    @Transactional
    public Map<String, Object> updateRoomAndSyncSeats(
            String adminAccountId, Long roomId, String roomName, Integer capacity, Boolean active) {
        if (roomId == null) throw BookingException.badRequest("Room ID is required.");
        List<Map<String, Object>> existing = jdbc.queryForList(
                "SELECT room_id AS roomId, room_code AS roomCode, capacity FROM campus_room WHERE room_id = ?", roomId);
        if (existing.isEmpty()) throw BookingException.notFound("Room not found.");
        if (roomName == null && capacity == null && active == null) {
            throw BookingException.badRequest("Provide at least one room field to update.");
        }

        int currentCap = ((Number) existing.get(0).get("capacity")).intValue();
        ensureRoomSeats(roomId, currentCap);

        if (capacity != null) {
            if (capacity < 1 || capacity > 500) {
                throw BookingException.badRequest("Capacity must be between 1 and 500.");
            }
            List<Map<String, Object>> seats = loadSeats(roomId);
            int currentCount = seats.size();
            if (capacity > currentCount) {
                int maxNum = seats.isEmpty() ? 0 : ((Number) seats.get(seats.size() - 1).get("seatNumber")).intValue();
                for (int i = 1; i <= capacity - currentCount; i++) {
                    int nextNum = maxNum + i;
                    insertSeatRow(roomId, nextNum, true, nextNum % 2 == 1);
                }
            } else if (capacity < currentCount) {
                int toRemove = currentCount - capacity;
                List<Map<String, Object>> tailSeats = seats.subList(seats.size() - toRemove, seats.size());
                LocalDate today = LocalDate.now(clock);
                String currentHm = LocalTime.now(clock).format(TIME_FORMATTER);
                for (Map<String, Object> seat : tailSeats) {
                    Long seatId = ((Number) seat.get("seatId")).longValue();
                    Integer activeCount = jdbc.queryForObject(
                            "SELECT COUNT(*) FROM room_booking WHERE seat_id = ? "
                                    + "AND status IN ('BOOKED', 'CHECKED_IN', 'TEMP_LEAVE') "
                                    + "AND (booking_date > ? OR (booking_date = ? AND SUBSTRING(time_slot, 7, 5) > ?))",
                            Integer.class, seatId, today, today, currentHm);
                    if (activeCount != null && activeCount > 0) {
                        throw BookingException.conflict(
                                "Cannot reduce capacity: seat " + seat.get("seatCode") + " has upcoming active bookings.");
                    }
                }
                for (Map<String, Object> seat : tailSeats) {
                    jdbc.update("UPDATE room_booking SET seat_id = NULL WHERE seat_id = ?", seat.get("seatId"));
                    jdbc.update("DELETE FROM campus_seat WHERE seat_id = ?", seat.get("seatId"));
                }
            }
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

        audit(adminAccountId, "UPDATE_ROOM", "ROOM", String.valueOf(roomId),
                "name=" + roomName + ", capacity=" + capacity + ", active=" + active);
        return loadSingleRoom(roomId);
    }

    @Transactional
    public Map<String, Object> addSeatToRoom(
            String adminAccountId, Long roomId, Boolean hasPower, Boolean nearWindow) {
        if (roomId == null) throw BookingException.badRequest("Room ID is required.");
        List<Map<String, Object>> rooms = jdbc.queryForList(
                "SELECT room_id, room_code, capacity FROM campus_room WHERE room_id = ?", roomId);
        if (rooms.isEmpty()) throw BookingException.notFound("Room not found.");

        int currentCap = ((Number) rooms.get(0).get("capacity")).intValue();
        ensureRoomSeats(roomId, currentCap);
        Integer maxSeatNum = jdbc.queryForObject(
                "SELECT COALESCE(MAX(seat_number), 0) FROM campus_seat WHERE room_id = ?", Integer.class, roomId);
        int nextNum = (maxSeatNum == null ? 0 : maxSeatNum) + 1;
        boolean power = hasPower == null || hasPower;
        boolean window = nearWindow != null && nearWindow;
        long seatId = insertSeatRow(roomId, nextNum, power, window);

        jdbc.update("UPDATE campus_room SET capacity = (SELECT COUNT(*) FROM campus_seat WHERE room_id = ?) WHERE room_id = ?",
                roomId, roomId);
        audit(adminAccountId, "ADD_SEAT", "SEAT", String.valueOf(seatId),
                "Added seat " + formatSeatCode(nextNum) + " to room " + rooms.get(0).get("room_code"));
        return loadSingleSeat(seatId);
    }

    @Transactional
    public Map<String, Object> updateSeatForAdmin(
            String adminAccountId, Long seatId, String status, Boolean hasPower, Boolean nearWindow) {
        if (seatId == null) throw BookingException.badRequest("Seat ID is required.");
        List<Map<String, Object>> seats = jdbc.queryForList(
                "SELECT seat_id, room_id, seat_code, status FROM campus_seat WHERE seat_id = ?", seatId);
        if (seats.isEmpty()) throw BookingException.notFound("Seat not found.");
        if (status == null && hasPower == null && nearWindow == null) {
            throw BookingException.badRequest("Provide at least one seat field to update.");
        }

        StringBuilder sql = new StringBuilder("UPDATE campus_seat SET ");
        List<Object> params = new ArrayList<>();
        if (status != null) {
            String cleanStatus = status.trim().toUpperCase(Locale.ROOT);
            if (!"AVAILABLE".equals(cleanStatus) && !"MAINTENANCE".equals(cleanStatus) && !"DISABLED".equals(cleanStatus)) {
                throw BookingException.badRequest("Seat status must be AVAILABLE, MAINTENANCE, or DISABLED.");
            }
            sql.append("status = ?, ");
            params.add(cleanStatus);
            if ("AVAILABLE".equals(cleanStatus)) {
                sql.append("repair_ticket_id = NULL, ");
            }
        }
        if (hasPower != null) {
            sql.append("has_power = ?, ");
            params.add(hasPower ? 1 : 0);
        }
        if (nearWindow != null) {
            sql.append("near_window = ?, ");
            params.add(nearWindow ? 1 : 0);
        }
        sql.setLength(sql.length() - 2);
        sql.append(" WHERE seat_id = ?");
        params.add(seatId);
        jdbc.update(sql.toString(), params.toArray());

        audit(adminAccountId, "UPDATE_SEAT", "SEAT", String.valueOf(seatId),
                "seat=" + seats.get(0).get("seat_code") + ", status=" + status
                        + ", hasPower=" + hasPower + ", nearWindow=" + nearWindow);
        return loadSingleSeat(seatId);
    }

    @Transactional
    public void removeSeatFromRoom(String adminAccountId, Long seatId) {
        if (seatId == null) throw BookingException.badRequest("Seat ID is required.");
        List<Map<String, Object>> seats = jdbc.queryForList(
                "SELECT seat_id, room_id, seat_code FROM campus_seat WHERE seat_id = ?", seatId);
        if (seats.isEmpty()) throw BookingException.notFound("Seat not found.");
        Long roomId = ((Number) seats.get(0).get("room_id")).longValue();
        String seatCode = String.valueOf(seats.get(0).get("seat_code"));

        Integer totalSeats = jdbc.queryForObject(
                "SELECT COUNT(*) FROM campus_seat WHERE room_id = ?", Integer.class, roomId);
        if (totalSeats != null && totalSeats <= 1) {
            throw BookingException.badRequest("A room must retain at least one seat.");
        }

        LocalDate today = LocalDate.now(clock);
        String currentHm = LocalTime.now(clock).format(TIME_FORMATTER);
        Integer activeBookings = jdbc.queryForObject(
                "SELECT COUNT(*) FROM room_booking WHERE seat_id = ? "
                        + "AND status IN ('BOOKED', 'CHECKED_IN', 'TEMP_LEAVE') "
                        + "AND (booking_date > ? OR (booking_date = ? AND SUBSTRING(time_slot, 7, 5) > ?))",
                Integer.class, seatId, today, today, currentHm);
        if (activeBookings != null && activeBookings > 0) {
            throw BookingException.conflict(
                    "Seat " + seatCode + " has upcoming active bookings and cannot be removed.");
        }

        jdbc.update("UPDATE room_booking SET seat_id = NULL WHERE seat_id = ?", seatId);
        jdbc.update("DELETE FROM campus_seat WHERE seat_id = ?", seatId);
        jdbc.update("UPDATE campus_room SET capacity = (SELECT COUNT(*) FROM campus_seat WHERE room_id = ?) WHERE room_id = ?",
                roomId, roomId);
        audit(adminAccountId, "REMOVE_SEAT", "SEAT", String.valueOf(seatId),
                "Removed seat " + seatCode + " from roomId=" + roomId);
    }

    public Map<String, Object> getAnalyticsDashboard() {
        if (repairBridge != null) repairBridge.syncResolvedSeatRepairs();
        LocalDate today = LocalDate.now(clock);
        LocalDate thirtyDaysAgo = today.minusDays(30);
        LocalDate sevenDaysAgo = today.minusDays(7);

        Map<String, Object> kpis = new LinkedHashMap<>();
        kpis.put("totalRooms", countQuery("SELECT COUNT(*) FROM campus_room"));
        kpis.put("activeRooms", countQuery("SELECT COUNT(*) FROM campus_room WHERE active = 1"));
        kpis.put("totalSeats", countQuery("SELECT COUNT(*) FROM campus_seat"));
        kpis.put("availableSeats", countQuery("SELECT COUNT(*) FROM campus_seat WHERE status = 'AVAILABLE'"));
        kpis.put("maintenanceSeats", countQuery("SELECT COUNT(*) FROM campus_seat WHERE status = 'MAINTENANCE'"));
        kpis.put("disabledSeats", countQuery("SELECT COUNT(*) FROM campus_seat WHERE status = 'DISABLED'"));
        kpis.put("todayBookings", countQuery(
                "SELECT COUNT(*) FROM room_booking WHERE booking_date = ? AND status IN ('BOOKED', 'CHECKED_IN', 'TEMP_LEAVE', 'COMPLETED')",
                today));
        kpis.put("activeCheckedIn", countQuery(
                "SELECT COUNT(*) FROM room_booking WHERE booking_date = ? AND status IN ('CHECKED_IN', 'TEMP_LEAVE')",
                today));
        long total30d = countQuery(
                "SELECT COUNT(*) FROM room_booking WHERE booking_date >= ? AND status <> 'CANCELLED'",
                thirtyDaysAgo);
        long noShow30d = countQuery(
                "SELECT COUNT(*) FROM room_booking WHERE booking_date >= ? AND status = 'NO_SHOW'",
                thirtyDaysAgo);
        kpis.put("totalBookings30d", total30d);
        kpis.put("noShowCount", noShow30d);
        kpis.put("noShowRate", total30d == 0 ? 0.0 : Math.round((noShow30d * 1000.0) / total30d) / 10.0);
        kpis.put("suspendedAccounts", countQuery(
                "SELECT COUNT(*) FROM booking_account_credit WHERE banned_until IS NOT NULL AND banned_until > CURRENT_TIMESTAMP"));
        kpis.put("openFaults", countQuery(
                "SELECT COUNT(*) FROM booking_seat_fault WHERE status IN ('OPEN', 'IN_PROGRESS')"));

        List<Map<String, Object>> roomStats = jdbc.queryForList(
                "SELECT r.room_id AS roomId, r.room_code AS roomCode, r.room_name AS roomName, r.active, "
                        + "(SELECT COUNT(*) FROM campus_seat s WHERE s.room_id = r.room_id) AS totalSeats, "
                        + "(SELECT COUNT(*) FROM campus_seat s WHERE s.room_id = r.room_id AND s.status = 'AVAILABLE') AS availableSeats, "
                        + "(SELECT COUNT(*) FROM campus_seat s WHERE s.room_id = r.room_id AND s.status = 'MAINTENANCE') AS maintenanceSeats, "
                        + "(SELECT COUNT(*) FROM room_booking b WHERE b.room_id = r.room_id AND b.booking_date = ? "
                        + "AND b.status IN ('BOOKED', 'CHECKED_IN', 'TEMP_LEAVE', 'COMPLETED')) AS todayBookings, "
                        + "(SELECT COUNT(*) FROM room_booking b WHERE b.room_id = r.room_id AND b.booking_date >= ? "
                        + "AND b.status <> 'CANCELLED') AS bookings7d "
                        + "FROM campus_room r ORDER BY r.room_code",
                today, sevenDaysAgo);
        for (Map<String, Object> row : roomStats) {
            long seatsCount = ((Number) row.get("availableSeats")).longValue();
            long todayCount = ((Number) row.get("todayBookings")).longValue();
            long slotCapacity = seatsCount * BookingService.TIME_SLOTS.size();
            double occ = slotCapacity == 0 ? 0.0 : Math.min(100.0, Math.round((todayCount * 1000.0) / slotCapacity) / 10.0);
            row.put("occupancyRate", occ);
        }

        List<Map<String, Object>> rawSlots = jdbc.queryForList(
                "SELECT time_slot AS timeSlot, COUNT(*) AS cnt FROM room_booking "
                        + "WHERE booking_date >= ? AND status <> 'CANCELLED' GROUP BY time_slot",
                thirtyDaysAgo);
        Map<String, Long> slotCounts = new LinkedHashMap<>();
        for (String slot : BookingService.TIME_SLOTS) {
            slotCounts.put(slot, 0L);
        }
        for (Map<String, Object> row : rawSlots) {
            slotCounts.put(String.valueOf(row.get("timeSlot")), ((Number) row.get("cnt")).longValue());
        }
        List<Map<String, Object>> peakSlots = new ArrayList<>();
        for (Map.Entry<String, Long> entry : slotCounts.entrySet()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("timeSlot", entry.getKey());
            item.put("count", entry.getValue());
            peakSlots.add(item);
        }

        List<Map<String, Object>> recentAudits = jdbc.queryForList(
                "SELECT audit_id AS auditId, actor_id AS actorId, action, target_type AS targetType, "
                        + "target_id AS targetId, detail, created_at AS createdAt "
                        + "FROM booking_audit_log ORDER BY created_at DESC, audit_id DESC LIMIT 20");

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("kpis", kpis);
        result.put("roomStats", roomStats);
        result.put("peakSlots", peakSlots);
        result.put("recentAudits", recentAudits);
        return result;
    }

    public List<Map<String, Object>> listFaultReportsForAdmin(String statusFilter, String severityFilter) {
        StringBuilder sql = new StringBuilder(
                "SELECT f.fault_id AS faultId, f.seat_id AS seatId, f.room_id AS roomId, "
                        + "r.room_code AS roomCode, r.room_name AS roomName, f.seat_code AS seatCode, "
                        + "s.status AS seatStatus, f.reporter_account_id AS reporterAccountId, "
                        + "f.reporter_username AS reporterUsername, f.severity, f.title, f.description, "
                        + "f.status, f.m4_ticket_id AS m4TicketId, f.resolution_note AS resolutionNote, "
                        + "f.resolved_by AS resolvedBy, f.created_at AS createdAt, "
                        + "f.updated_at AS updatedAt, f.resolved_at AS resolvedAt "
                        + "FROM booking_seat_fault f "
                        + "JOIN campus_seat s ON s.seat_id = f.seat_id "
                        + "JOIN campus_room r ON r.room_id = f.room_id WHERE 1 = 1 ");
        List<Object> params = new ArrayList<>();
        if (statusFilter != null && !statusFilter.trim().isEmpty()) {
            String normalizedStatus = statusFilter.trim().toUpperCase(Locale.ROOT);
            sql.append("AND f.status = ? ");
            params.add(normalizedStatus);
        }
        if (severityFilter != null && !severityFilter.trim().isEmpty()) {
            String normalizedSeverity = severityFilter.trim().toUpperCase(Locale.ROOT);
            sql.append("AND f.severity = ? ");
            params.add(normalizedSeverity);
        }
        sql.append("ORDER BY CASE WHEN f.status IN ('OPEN', 'IN_PROGRESS') THEN 0 ELSE 1 END, f.created_at DESC, f.fault_id DESC LIMIT 200");
        return jdbc.queryForList(sql.toString(), params.toArray());
    }

    @Transactional
    public Map<String, Object> startFaultRepairForAdmin(String adminAccountId, Long faultId, boolean lockSeat) {
        if (faultId == null) throw BookingException.badRequest("Fault ID is required.");
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT f.fault_id AS faultId, f.seat_id AS seatId, f.seat_code AS seatCode, "
                        + "f.severity, f.status, f.title, r.room_code AS roomCode "
                        + "FROM booking_seat_fault f JOIN campus_room r ON r.room_id = f.room_id "
                        + "WHERE f.fault_id = ?",
                faultId);
        if (rows.isEmpty()) throw BookingException.notFound("Fault report not found.");
        Map<String, Object> row = rows.get(0);
        if ("RESOLVED".equals(String.valueOf(row.get("status")))) {
            throw BookingException.conflict("Resolved fault report cannot be restarted.");
        }
        Long seatId = ((Number) row.get("seatId")).longValue();
        String roomCode = String.valueOf(row.get("roomCode"));
        String seatCode = String.valueOf(row.get("seatCode"));

        if (lockSeat) {
            jdbc.update(
                    "UPDATE booking_seat_fault SET status = 'IN_PROGRESS', severity = 'CRITICAL' WHERE fault_id = ?",
                    faultId);
            jdbc.update("UPDATE campus_seat SET status = 'MAINTENANCE' WHERE seat_id = ?", seatId);
        } else {
            jdbc.update("UPDATE booking_seat_fault SET status = 'IN_PROGRESS' WHERE fault_id = ?", faultId);
        }

        audit(adminAccountId, "START_FAULT_REPAIR", "SEAT", String.valueOf(seatId),
                roomCode + " " + seatCode + " · Fault #" + faultId + (lockSeat ? " (locked for maintenance)" : ""));
        return loadSingleFault(faultId);
    }

    @Transactional
    public Map<String, Object> resolveFaultForAdmin(
            String adminAccountId, Long faultId, String resolutionNote, boolean reopenSeat) {
        if (faultId == null) throw BookingException.badRequest("Fault ID is required.");
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT f.fault_id AS faultId, f.seat_id AS seatId, f.seat_code AS seatCode, "
                        + "f.reporter_account_id AS reporterAccountId, f.title, f.status, "
                        + "r.room_code AS roomCode, r.room_name AS roomName "
                        + "FROM booking_seat_fault f JOIN campus_room r ON r.room_id = f.room_id "
                        + "WHERE f.fault_id = ?",
                faultId);
        if (rows.isEmpty()) throw BookingException.notFound("Fault report not found.");
        Map<String, Object> row = rows.get(0);
        Long seatId = ((Number) row.get("seatId")).longValue();
        String roomCode = String.valueOf(row.get("roomCode"));
        String roomName = String.valueOf(row.get("roomName"));
        String seatCode = String.valueOf(row.get("seatCode"));
        String title = String.valueOf(row.get("title"));
        String reporterAccountId = row.get("reporterAccountId") == null ? null : String.valueOf(row.get("reporterAccountId"));
        String cleanNote = resolutionNote == null ? "" : resolutionNote.trim();
        if (cleanNote.length() > 500) {
            throw BookingException.badRequest("Resolution note must be at most 500 characters.");
        }

        jdbc.update(
                "UPDATE booking_seat_fault SET status = 'RESOLVED', resolution_note = ?, resolved_by = ?, resolved_at = CURRENT_TIMESTAMP "
                        + "WHERE fault_id = ?",
                cleanNote.isEmpty() ? null : cleanNote, adminAccountId, faultId);

        boolean reopened = false;
        if (reopenSeat) {
            Integer remainingCritical = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM booking_seat_fault "
                            + "WHERE seat_id = ? AND severity = 'CRITICAL' AND status IN ('OPEN', 'IN_PROGRESS')",
                    Integer.class, seatId);
            if (remainingCritical == null || remainingCritical == 0) {
                jdbc.update("UPDATE campus_seat SET status = 'AVAILABLE', repair_ticket_id = NULL WHERE seat_id = ?", seatId);
                reopened = true;
            }
        }

        if (notificationBridge != null && reporterAccountId != null && !reporterAccountId.isEmpty()) {
            notificationBridge.notifyBookingEvent(
                    reporterAccountId,
                    "Seat Fault Resolved · " + roomCode + " " + seatCode,
                    "Your fault report \"" + title + "\" for " + roomName + " (" + roomCode + " · Seat " + seatCode
                            + ") has been resolved."
                            + (reopened ? " The seat is now open for booking again." : "")
                            + (!cleanNote.isEmpty() ? " Note: " + cleanNote : ""));
        }

        audit(adminAccountId, "RESOLVE_SEAT_FAULT", "SEAT", String.valueOf(seatId),
                roomCode + " " + seatCode + " · Fault #" + faultId + (reopened ? " (reopened)" : ""));
        return loadSingleFault(faultId);
    }

    private Map<String, Object> loadSingleFault(Long faultId) {
        return jdbc.queryForMap(
                "SELECT f.fault_id AS faultId, f.seat_id AS seatId, f.room_id AS roomId, "
                        + "r.room_code AS roomCode, r.room_name AS roomName, f.seat_code AS seatCode, "
                        + "s.status AS seatStatus, f.reporter_account_id AS reporterAccountId, "
                        + "f.reporter_username AS reporterUsername, f.severity, f.title, f.description, "
                        + "f.status, f.m4_ticket_id AS m4TicketId, f.resolution_note AS resolutionNote, "
                        + "f.resolved_by AS resolvedBy, f.created_at AS createdAt, "
                        + "f.updated_at AS updatedAt, f.resolved_at AS resolvedAt "
                        + "FROM booking_seat_fault f "
                        + "JOIN campus_seat s ON s.seat_id = f.seat_id "
                        + "JOIN campus_room r ON r.room_id = f.room_id "
                        + "WHERE f.fault_id = ?",
                faultId);
    }

    private void ensureRoomSeats(Long roomId, int capacity) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM campus_seat WHERE room_id = ?", Integer.class, roomId);
        if (count != null && count == 0 && capacity > 0) {
            for (int n = 1; n <= capacity; n++) {
                insertSeatRow(roomId, n, true, n % 2 == 1);
            }
        }
    }

    private long insertSeatRow(Long roomId, int seatNumber, boolean hasPower, boolean nearWindow) {
        String seatCode = formatSeatCode(seatNumber);
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO campus_seat(room_id, seat_number, seat_code, has_power, near_window, status) "
                            + "VALUES (?, ?, ?, ?, ?, 'AVAILABLE')",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, roomId);
            ps.setInt(2, seatNumber);
            ps.setString(3, seatCode);
            ps.setInt(4, hasPower ? 1 : 0);
            ps.setInt(5, nearWindow ? 1 : 0);
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        return key == null ? 0L : key.longValue();
    }

    private String formatSeatCode(int number) {
        return String.format("S%02d", number);
    }

    private List<Map<String, Object>> loadSeats(Long roomId) {
        return jdbc.queryForList(
                "SELECT seat_id AS seatId, room_id AS roomId, seat_number AS seatNumber, seat_code AS seatCode, "
                        + "has_power AS hasPower, near_window AS nearWindow, status, repair_ticket_id AS repairTicketId "
                        + "FROM campus_seat WHERE room_id = ? ORDER BY seat_number",
                roomId);
    }

    private Map<String, Object> loadSingleSeat(Long seatId) {
        return jdbc.queryForMap(
                "SELECT seat_id AS seatId, room_id AS roomId, seat_number AS seatNumber, seat_code AS seatCode, "
                        + "has_power AS hasPower, near_window AS nearWindow, status, repair_ticket_id AS repairTicketId "
                        + "FROM campus_seat WHERE seat_id = ?",
                seatId);
    }

    private Map<String, Object> loadSingleRoom(Long roomId) {
        LocalDate today = LocalDate.now(clock);
        String currentHm = LocalTime.now(clock).format(TIME_FORMATTER);
        Map<String, Object> room = jdbc.queryForMap(
                "SELECT r.room_id AS roomId, r.room_code AS roomCode, r.room_name AS roomName, "
                        + "r.capacity, r.active, "
                        + "(SELECT COUNT(*) FROM room_booking b WHERE b.room_id = r.room_id "
                        + "AND b.status IN ('BOOKED', 'CHECKED_IN', 'TEMP_LEAVE') "
                        + "AND (b.booking_date > ? OR (b.booking_date = ? AND SUBSTRING(b.time_slot, 7, 5) > ?))) "
                        + "AS activeBookingCount "
                        + "FROM campus_room r WHERE r.room_id = ?",
                today, today, currentHm, roomId);
        room.put("seats", loadSeats(roomId));
        return room;
    }

    private long countQuery(String sql, Object... args) {
        Long val = jdbc.queryForObject(sql, Long.class, args);
        return val == null ? 0L : val;
    }

    private void audit(String actorId, String action, String targetType, String targetId, String detail) {
        if (ruleCreditService != null) {
            ruleCreditService.recordAudit(actorId, action, targetType, targetId, detail);
        }
    }
}
