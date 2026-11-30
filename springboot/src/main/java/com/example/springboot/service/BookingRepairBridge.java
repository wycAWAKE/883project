package com.example.springboot.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * Cross-module bridge between M3 Room/Seat Booking and M4 Fault Reporting.
 * Creates repair tickets for faulty seats and restores seats once M4 tickets resolve.
 */
@Component
public class BookingRepairBridge {
    private static final Logger log = LoggerFactory.getLogger(BookingRepairBridge.class);
    private static final ZoneId CAMPUS_ZONE = ZoneId.of("Asia/Shanghai");
    private final JdbcTemplate jdbc;

    public BookingRepairBridge(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Long createSeatRepairTicket(
            String accountId, String roomCode, String roomName,
            String seatCode, String title, String description) {
        if (jdbc == null || accountId == null) return null;
        try {
            Integer tables = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE() "
                            + "AND TABLE_NAME IN ('m4_repair_ticket', 'm4_repair_history')",
                    Integer.class);
            if (tables == null || tables < 2) {
                return null;
            }
            int sep = accountId.indexOf(':');
            String actorRole = sep > 0 ? accountId.substring(0, sep) : "stu";
            String username = sep > 0 ? accountId.substring(sep + 1) : accountId;
            String safeTitle = truncate(title, 100);
            String safeDesc = truncate(description, 2000);
            String locationText = truncate(roomCode + " · " + roomName + " · Seat " + seatCode, 200);
            Timestamp now = Timestamp.valueOf(LocalDateTime.now(CAMPUS_ZONE).withNano(0));

            KeyHolder keyHolder = new GeneratedKeyHolder();
            jdbc.update(connection -> {
                PreparedStatement ps = connection.prepareStatement(
                        "INSERT INTO m4_repair_ticket(requester_username, title, description, location_type, "
                                + "location_text, status, version, created_at, updated_at) "
                                + "VALUES (?, ?, ?, 'CLASSROOM', ?, 'SUBMITTED', 0, ?, ?)",
                        Statement.RETURN_GENERATED_KEYS);
                ps.setString(1, truncate(username, 64));
                ps.setString(2, safeTitle);
                ps.setString(3, safeDesc);
                ps.setString(4, locationText);
                ps.setTimestamp(5, now);
                ps.setTimestamp(6, now);
                return ps;
            }, keyHolder);

            Number key = keyHolder.getKey();
            if (key == null) return null;
            long ticketId = key.longValue();

            jdbc.update(
                    "INSERT INTO m4_repair_history(ticket_id, action, from_status, to_status, actor_role, "
                            + "actor_username, note, created_at, ticket_version) "
                            + "VALUES (?, 'CREATED', NULL, 'SUBMITTED', ?, ?, ?, ?, 0)",
                    ticketId,
                    actorRole,
                    truncate(username, 64),
                    "Submitted from M3 Seat Booking (" + locationText + ").",
                    now);
            return ticketId;
        } catch (Exception e) {
            log.warn("Could not create M4 repair ticket for seat {} in {}", seatCode, roomCode, e);
            return null;
        }
    }

    public void syncResolvedSeatRepairs() {
        if (jdbc == null) return;
        try {
            Integer exists = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE() "
                            + "AND TABLE_NAME = 'm4_repair_ticket'",
                    Integer.class);
            if (exists == null || exists == 0) return;
            jdbc.update(
                    "UPDATE campus_seat s JOIN m4_repair_ticket t ON t.id = s.repair_ticket_id "
                            + "SET s.status = 'AVAILABLE', s.repair_ticket_id = NULL "
                            + "WHERE s.status = 'MAINTENANCE' AND t.status IN ('RESOLVED', 'CLOSED')");
        } catch (Exception e) {
            log.warn("Could not sync resolved M4 seat repairs", e);
        }
    }

    private String truncate(String value, int maxLen) {
        if (value == null) return "";
        String trimmed = value.trim();
        return trimmed.length() <= maxLen ? trimmed : trimmed.substring(0, maxLen);
    }
}
