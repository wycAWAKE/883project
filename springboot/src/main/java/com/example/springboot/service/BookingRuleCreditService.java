package com.example.springboot.service;

import com.example.springboot.dto.booking.UpdateRuleConfigRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.Resource;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Manages configurable booking fairness rules, account credit scores, suspensions, and audit logs.
 */
@Service
public class BookingRuleCreditService {
    private static final Logger log = LoggerFactory.getLogger(BookingRuleCreditService.class);
    private static final ZoneId CAMPUS_ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    @Resource
    private JdbcTemplate jdbc;

    @Autowired(required = false)
    private BookingNotificationBridge notificationBridge;

    private Clock clock = Clock.system(CAMPUS_ZONE);

    public Map<String, Object> getRuleConfig() {
        Map<String, Object> defaults = defaultRules();
        if (jdbc == null) return defaults;
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT daily_limit AS dailyLimit, max_active_bookings AS maxActiveBookings, "
                            + "advance_days AS advanceDays, checkin_grace_minutes AS checkinGraceMinutes, "
                            + "temp_leave_minutes AS tempLeaveMinutes, no_show_penalty AS noShowPenalty, "
                            + "min_credit_score AS minCreditScore, ban_days AS banDays, updated_at AS updatedAt "
                            + "FROM booking_rule_config WHERE rule_id = 1");
            if (rows.isEmpty()) return defaults;
            Map<String, Object> row = new LinkedHashMap<>(rows.get(0));
            return row;
        } catch (Exception e) {
            return defaults;
        }
    }

    @Transactional
    public Map<String, Object> updateRuleConfig(String adminAccountId, UpdateRuleConfigRequest req) {
        if (req == null) throw BookingException.badRequest("Rule configuration payload is required.");
        int updated = jdbc.update(
                "INSERT INTO booking_rule_config(rule_id, daily_limit, max_active_bookings, advance_days, "
                        + "checkin_grace_minutes, temp_leave_minutes, no_show_penalty, min_credit_score, ban_days) "
                        + "VALUES (1, ?, ?, ?, ?, ?, ?, ?, ?) "
                        + "ON DUPLICATE KEY UPDATE daily_limit = VALUES(daily_limit), "
                        + "max_active_bookings = VALUES(max_active_bookings), advance_days = VALUES(advance_days), "
                        + "checkin_grace_minutes = VALUES(checkin_grace_minutes), temp_leave_minutes = VALUES(temp_leave_minutes), "
                        + "no_show_penalty = VALUES(no_show_penalty), min_credit_score = VALUES(min_credit_score), "
                        + "ban_days = VALUES(ban_days)",
                req.getDailyLimit(), req.getMaxActiveBookings(), req.getAdvanceDays(),
                req.getCheckinGraceMinutes(), req.getTempLeaveMinutes(), req.getNoShowPenalty(),
                req.getMinCreditScore(), req.getBanDays());
        if (updated == 0) {
            throw new IllegalStateException("Could not save rule configuration.");
        }
        recordAudit(adminAccountId, "UPDATE_RULES", "RULE_CONFIG", "1",
                "dailyLimit=" + req.getDailyLimit() + ", maxActive=" + req.getMaxActiveBookings()
                        + ", advanceDays=" + req.getAdvanceDays() + ", graceMin=" + req.getCheckinGraceMinutes()
                        + ", tempLeaveMin=" + req.getTempLeaveMinutes() + ", penalty=" + req.getNoShowPenalty()
                        + ", minCredit=" + req.getMinCreditScore() + ", banDays=" + req.getBanDays());
        return getRuleConfig();
    }

    public Map<String, Object> getAccountCredit(String accountId) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("accountId", accountId);
        result.put("score", 100);
        result.put("violationCount", 0);
        result.put("bannedUntil", null);
        result.put("isBanned", false);
        result.put("logs", Collections.emptyList());
        if (jdbc == null || accountId == null || accountId.trim().isEmpty()) return result;

        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT account_id AS accountId, score, violation_count AS violationCount, banned_until AS bannedUntil "
                            + "FROM booking_account_credit WHERE account_id = ?",
                    accountId);
            if (!rows.isEmpty()) {
                Map<String, Object> row = rows.get(0);
                result.put("score", ((Number) row.get("score")).intValue());
                result.put("violationCount", ((Number) row.get("violationCount")).intValue());
                Object bannedObj = row.get("bannedUntil");
                result.put("bannedUntil", bannedObj);
                result.put("isBanned", isFutureTimestamp(bannedObj));
            }
            List<Map<String, Object>> logs = jdbc.queryForList(
                    "SELECT log_id AS logId, booking_id AS bookingId, delta, score_after AS scoreAfter, "
                            + "reason, actor_id AS actorId, created_at AS createdAt "
                            + "FROM booking_credit_log WHERE account_id = ? ORDER BY created_at DESC, log_id DESC LIMIT 10",
                    accountId);
            result.put("logs", logs);
        } catch (Exception e) {
            log.warn("Could not read credit status for {}", accountId, e);
        }
        return result;
    }

    public void assertNotBanned(String accountId) {
        if (jdbc == null || accountId == null) return;
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT score, banned_until AS bannedUntil FROM booking_account_credit WHERE account_id = ?",
                    accountId);
            if (rows.isEmpty()) return;
            Object bannedObj = rows.get(0).get("bannedUntil");
            if (isFutureTimestamp(bannedObj)) {
                LocalDateTime until = toLocalDateTime(bannedObj);
                throw BookingException.forbidden(
                        "Booking privileges are suspended until " + until.format(TS_FMT)
                                + " due to low credit score. You may submit an appeal in Document Applications.");
            }
        } catch (BookingException e) {
            throw e;
        } catch (Exception e) {
            log.warn("Credit check skipped for {}", accountId, e);
        }
    }

    @Transactional
    public void applyViolationPenalty(String accountId, Long bookingId, String reason) {
        if (jdbc == null || accountId == null || accountId.trim().isEmpty()) return;
        Map<String, Object> rules = getRuleConfig();
        int penalty = intRule(rules, "noShowPenalty", 20);
        int minScore = intRule(rules, "minCreditScore", 60);
        int banDays = intRule(rules, "banDays", 3);

        ensureAccountRow(accountId);
        Map<String, Object> current = jdbc.queryForMap(
                "SELECT score, violation_count AS violationCount, banned_until AS bannedUntil "
                        + "FROM booking_account_credit WHERE account_id = ?",
                accountId);
        int prevScore = ((Number) current.get("score")).intValue();
        int prevViolations = ((Number) current.get("violationCount")).intValue();
        int newScore = Math.max(0, prevScore - penalty);
        int delta = newScore - prevScore;

        LocalDateTime now = LocalDateTime.now(clock).withNano(0);
        Timestamp bannedUntil = null;
        if (current.get("bannedUntil") != null && isFutureTimestamp(current.get("bannedUntil"))) {
            bannedUntil = Timestamp.valueOf(toLocalDateTime(current.get("bannedUntil")));
        }
        boolean newlyBanned = false;
        if (newScore < minScore) {
            Timestamp candidate = Timestamp.valueOf(now.plusDays(banDays));
            if (bannedUntil == null || candidate.after(bannedUntil)) {
                bannedUntil = candidate;
                newlyBanned = true;
            }
        }

        jdbc.update(
                "UPDATE booking_account_credit SET score = ?, violation_count = ?, banned_until = ? WHERE account_id = ?",
                newScore, prevViolations + 1, bannedUntil, accountId);
        jdbc.update(
                "INSERT INTO booking_credit_log(account_id, booking_id, delta, score_after, reason, actor_id) "
                        + "VALUES (?, ?, ?, ?, ?, 'system')",
                accountId, bookingId, delta, newScore, reason);

        if (notificationBridge != null) {
            String banText = newlyBanned
                    ? " Because your score dropped below " + minScore + ", booking is suspended until "
                            + toLocalDateTime(bannedUntil).format(TS_FMT) + "."
                    : "";
            notificationBridge.notifyBookingEvent(
                    accountId,
                    "Booking Credit · Violation Recorded",
                    reason + " (" + delta + " credit points; current score: " + newScore + "/100)." + banText);
        }
    }

    @Transactional
    public void applyCompletionReward(String accountId, Long bookingId) {
        if (jdbc == null || accountId == null || accountId.trim().isEmpty()) return;
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT score FROM booking_account_credit WHERE account_id = ?", accountId);
            if (rows.isEmpty()) return;
            int prevScore = ((Number) rows.get(0).get("score")).intValue();
            if (prevScore >= 100) return;
            int newScore = Math.min(100, prevScore + 2);
            int delta = newScore - prevScore;
            jdbc.update("UPDATE booking_account_credit SET score = ? WHERE account_id = ?", newScore, accountId);
            jdbc.update(
                    "INSERT INTO booking_credit_log(account_id, booking_id, delta, score_after, reason, actor_id) "
                            + "VALUES (?, ?, ?, ?, ?, 'system')",
                    accountId, bookingId, delta, newScore, "Completed booking on time");
        } catch (Exception e) {
            log.warn("Could not award completion credit for {}", accountId, e);
        }
    }

    public List<Map<String, Object>> listCreditsForAdmin() {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT account_id AS accountId, score, violation_count AS violationCount, "
                        + "banned_until AS bannedUntil, updated_at AS updatedAt "
                        + "FROM booking_account_credit ORDER BY score ASC, updated_at DESC");
        for (Map<String, Object> row : rows) {
            row.put("isBanned", isFutureTimestamp(row.get("bannedUntil")));
        }
        return rows;
    }

    @Transactional
    public Map<String, Object> adjustCreditForAdmin(
            String adminAccountId, String targetAccountId, int targetScore, boolean liftBan, String reason) {
        if (targetAccountId == null || targetAccountId.trim().isEmpty()) {
            throw BookingException.badRequest("Account ID is required.");
        }
        if (targetScore < 0 || targetScore > 100) {
            throw BookingException.badRequest("Target score must be between 0 and 100.");
        }
        String cleanTarget = targetAccountId.trim();
        ensureAccountRow(cleanTarget);
        Map<String, Object> current = jdbc.queryForMap(
                "SELECT score, banned_until AS bannedUntil FROM booking_account_credit WHERE account_id = ?",
                cleanTarget);
        int prevScore = ((Number) current.get("score")).intValue();
        int delta = targetScore - prevScore;
        Object nextBan = liftBan ? null : current.get("bannedUntil");
        String cleanReason = reason == null || reason.trim().isEmpty()
                ? "Adjusted by administrator"
                : reason.trim();

        jdbc.update("UPDATE booking_account_credit SET score = ?, banned_until = ? WHERE account_id = ?",
                targetScore, nextBan, cleanTarget);
        jdbc.update(
                "INSERT INTO booking_credit_log(account_id, booking_id, delta, score_after, reason, actor_id) "
                        + "VALUES (?, NULL, ?, ?, ?, ?)",
                cleanTarget, delta, targetScore, cleanReason, adminAccountId);

        recordAudit(adminAccountId, "ADJUST_CREDIT", "ACCOUNT_CREDIT", cleanTarget,
                "score " + prevScore + " -> " + targetScore + ", liftBan=" + liftBan + ", reason=" + cleanReason);

        if (notificationBridge != null) {
            notificationBridge.notifyBookingEvent(
                    cleanTarget,
                    "Booking Credit · Adjusted by Administrator",
                    "Your booking credit score was updated to " + targetScore + "/100"
                            + (liftBan ? " and any active suspension was lifted" : "")
                            + ". Note: " + cleanReason);
        }
        return getAccountCredit(cleanTarget);
    }

    public void recordAudit(String actorId, String action, String targetType, String targetId, String detail) {
        if (jdbc == null) return;
        try {
            jdbc.update(
                    "INSERT INTO booking_audit_log(actor_id, action, target_type, target_id, detail) "
                            + "VALUES (?, ?, ?, ?, ?)",
                    actorId == null ? "system" : actorId,
                    action,
                    targetType,
                    targetId,
                    detail != null && detail.length() > 500 ? detail.substring(0, 500) : detail);
        } catch (Exception e) {
            log.warn("Could not write booking audit log {} {}", action, targetId, e);
        }
    }

    public int intRule(Map<String, Object> rules, String key, int fallback) {
        if (rules == null) return fallback;
        Object val = rules.get(key);
        return val instanceof Number ? ((Number) val).intValue() : fallback;
    }

    private void ensureAccountRow(String accountId) {
        jdbc.update(
                "INSERT IGNORE INTO booking_account_credit(account_id, score, violation_count) VALUES (?, 100, 0)",
                accountId);
    }

    private Map<String, Object> defaultRules() {
        Map<String, Object> defaults = new LinkedHashMap<>();
        defaults.put("dailyLimit", 4);
        defaults.put("maxActiveBookings", 10);
        defaults.put("advanceDays", 30);
        defaults.put("checkinGraceMinutes", 15);
        defaults.put("tempLeaveMinutes", 30);
        defaults.put("noShowPenalty", 20);
        defaults.put("minCreditScore", 60);
        defaults.put("banDays", 3);
        return defaults;
    }

    private boolean isFutureTimestamp(Object value) {
        if (value == null) return false;
        LocalDateTime dt = toLocalDateTime(value);
        return dt.isAfter(LocalDateTime.now(clock));
    }

    private LocalDateTime toLocalDateTime(Object value) {
        if (value instanceof LocalDateTime) return (LocalDateTime) value;
        if (value instanceof Timestamp) return ((Timestamp) value).toLocalDateTime();
        return LocalDateTime.parse(String.valueOf(value).replace(' ', 'T').substring(0, 19));
    }
}
