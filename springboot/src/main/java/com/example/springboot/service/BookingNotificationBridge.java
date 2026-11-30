package com.example.springboot.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.UUID;

/**
 * Publishes M3 booking lifecycle notifications into M6's shared sc_notification table
 * when that table is present and supports booking notices (nullable application_id).
 */
@Component
public class BookingNotificationBridge {
    private static final Logger log = LoggerFactory.getLogger(BookingNotificationBridge.class);
    private static final ZoneId CAMPUS_ZONE = ZoneId.of("Asia/Shanghai");
    private final JdbcTemplate jdbc;

    public BookingNotificationBridge(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void notifyBookingEvent(String accountId, String title, String content) {
        if (accountId == null || accountId.trim().isEmpty() || jdbc == null) {
            return;
        }
        try {
            Integer supported = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() "
                            + "AND TABLE_NAME = 'sc_notification' AND COLUMN_NAME = 'application_id' "
                            + "AND IS_NULLABLE = 'YES'",
                    Integer.class);
            if (supported == null || supported == 0) {
                return;
            }
            String safeTitle = truncate(title, 150);
            String safeContent = truncate(content, 1500);
            jdbc.update(
                    "INSERT INTO sc_notification(id, user_id, application_id, title, content, is_read, created_at) "
                            + "VALUES (?, ?, NULL, ?, ?, ?, ?)",
                    UUID.randomUUID().toString(),
                    accountId,
                    safeTitle,
                    safeContent,
                    false,
                    Timestamp.valueOf(LocalDateTime.now(CAMPUS_ZONE)));
        } catch (Exception e) {
            log.warn("Could not publish M6 booking notification for account {}", accountId, e);
        }
    }

    private String truncate(String value, int maxLength) {
        if (value == null) return "";
        String trimmed = value.trim();
        return trimmed.length() <= maxLength ? trimmed : trimmed.substring(0, maxLength);
    }
}
