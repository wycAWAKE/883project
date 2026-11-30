-- M3 003 migration: seats, booking lifecycle columns, rule config, credit score, waitlist, and audit log.
-- Repeatable and safe for MySQL 8.x. Does not drop or cancel existing bookings.

CREATE TABLE IF NOT EXISTS campus_seat (
  seat_id BIGINT NOT NULL AUTO_INCREMENT,
  room_id BIGINT NOT NULL,
  seat_number INT NOT NULL,
  seat_code VARCHAR(20) NOT NULL,
  has_power TINYINT(1) NOT NULL DEFAULT 1,
  near_window TINYINT(1) NOT NULL DEFAULT 0,
  status VARCHAR(20) NOT NULL DEFAULT 'AVAILABLE',
  repair_ticket_id BIGINT NULL,
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (seat_id),
  UNIQUE KEY uk_campus_seat_room_number (room_id, seat_number),
  UNIQUE KEY uk_campus_seat_room_code (room_id, seat_code),
  KEY idx_campus_seat_room_status (room_id, status),
  CONSTRAINT fk_campus_seat_room FOREIGN KEY (room_id) REFERENCES campus_room(room_id) ON DELETE CASCADE,
  CONSTRAINT ck_campus_seat_status CHECK (status IN ('AVAILABLE', 'MAINTENANCE', 'DISABLED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS booking_rule_config (
  rule_id INT NOT NULL PRIMARY KEY,
  daily_limit INT NOT NULL DEFAULT 4,
  max_active_bookings INT NOT NULL DEFAULT 10,
  advance_days INT NOT NULL DEFAULT 30,
  checkin_grace_minutes INT NOT NULL DEFAULT 15,
  temp_leave_minutes INT NOT NULL DEFAULT 30,
  no_show_penalty INT NOT NULL DEFAULT 20,
  min_credit_score INT NOT NULL DEFAULT 60,
  ban_days INT NOT NULL DEFAULT 3,
  updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

INSERT IGNORE INTO booking_rule_config
  (rule_id, daily_limit, max_active_bookings, advance_days, checkin_grace_minutes, temp_leave_minutes, no_show_penalty, min_credit_score, ban_days)
VALUES (1, 4, 10, 30, 15, 30, 20, 60, 3);

CREATE TABLE IF NOT EXISTS booking_account_credit (
  account_id VARCHAR(80) NOT NULL PRIMARY KEY,
  score INT NOT NULL DEFAULT 100,
  violation_count INT NOT NULL DEFAULT 0,
  banned_until TIMESTAMP NULL,
  updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS booking_credit_log (
  log_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  account_id VARCHAR(80) NOT NULL,
  booking_id BIGINT NULL,
  delta INT NOT NULL,
  score_after INT NOT NULL,
  reason VARCHAR(200) NOT NULL,
  actor_id VARCHAR(80) NOT NULL,
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_credit_log_account (account_id, created_at, log_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS booking_waitlist (
  waitlist_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  room_id BIGINT NOT NULL,
  account_id VARCHAR(80) NOT NULL,
  booking_date DATE NOT NULL,
  time_slot VARCHAR(20) NOT NULL,
  status VARCHAR(20) NOT NULL DEFAULT 'WAITING',
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  notified_at TIMESTAMP NULL,
  KEY idx_waitlist_slot (room_id, booking_date, time_slot, status, created_at),
  KEY idx_waitlist_account (account_id, status, booking_date),
  CONSTRAINT fk_waitlist_room FOREIGN KEY (room_id) REFERENCES campus_room(room_id) ON DELETE CASCADE,
  CONSTRAINT ck_waitlist_status CHECK (status IN ('WAITING', 'NOTIFIED', 'CANCELLED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS booking_audit_log (
  audit_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  actor_id VARCHAR(80) NOT NULL,
  action VARCHAR(60) NOT NULL,
  target_type VARCHAR(40) NOT NULL,
  target_id VARCHAR(60) NOT NULL,
  detail VARCHAR(500) NOT NULL,
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_booking_audit_created (created_at, audit_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Add missing seat and lifecycle columns on room_booking if upgrading an existing M3 table.
SET @m3_col_sql = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE room_booking ADD COLUMN seat_id BIGINT NULL AFTER room_id',
  'SELECT ''seat_id exists'' AS migration_info')
  FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'room_booking' AND COLUMN_NAME = 'seat_id');
PREPARE m3_s3 FROM @m3_col_sql; EXECUTE m3_s3; DEALLOCATE PREPARE m3_s3;

SET @m3_col_sql = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE room_booking ADD COLUMN seat_code VARCHAR(20) NULL AFTER seat_id',
  'SELECT ''seat_code exists'' AS migration_info')
  FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'room_booking' AND COLUMN_NAME = 'seat_code');
PREPARE m3_s3 FROM @m3_col_sql; EXECUTE m3_s3; DEALLOCATE PREPARE m3_s3;

SET @m3_col_sql = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE room_booking ADD COLUMN checked_in_at TIMESTAMP NULL AFTER cancelled_at',
  'SELECT ''checked_in_at exists'' AS migration_info')
  FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'room_booking' AND COLUMN_NAME = 'checked_in_at');
PREPARE m3_s3 FROM @m3_col_sql; EXECUTE m3_s3; DEALLOCATE PREPARE m3_s3;

SET @m3_col_sql = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE room_booking ADD COLUMN temp_leave_at TIMESTAMP NULL AFTER checked_in_at',
  'SELECT ''temp_leave_at exists'' AS migration_info')
  FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'room_booking' AND COLUMN_NAME = 'temp_leave_at');
PREPARE m3_s3 FROM @m3_col_sql; EXECUTE m3_s3; DEALLOCATE PREPARE m3_s3;

SET @m3_col_sql = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE room_booking ADD COLUMN temp_leave_until TIMESTAMP NULL AFTER temp_leave_at',
  'SELECT ''temp_leave_until exists'' AS migration_info')
  FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'room_booking' AND COLUMN_NAME = 'temp_leave_until');
PREPARE m3_s3 FROM @m3_col_sql; EXECUTE m3_s3; DEALLOCATE PREPARE m3_s3;

SET @m3_col_sql = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE room_booking ADD COLUMN checked_out_at TIMESTAMP NULL AFTER temp_leave_until',
  'SELECT ''checked_out_at exists'' AS migration_info')
  FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'room_booking' AND COLUMN_NAME = 'checked_out_at');
PREPARE m3_s3 FROM @m3_col_sql; EXECUTE m3_s3; DEALLOCATE PREPARE m3_s3;

SET @m3_col_sql = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE room_booking ADD COLUMN violation_reason VARCHAR(120) NULL AFTER checked_out_at',
  'SELECT ''violation_reason exists'' AS migration_info')
  FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'room_booking' AND COLUMN_NAME = 'violation_reason');
PREPARE m3_s3 FROM @m3_col_sql; EXECUTE m3_s3; DEALLOCATE PREPARE m3_s3;

SET @m3_col_sql = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE room_booking ADD COLUMN archived_by_user TINYINT(1) NOT NULL DEFAULT 0 AFTER violation_reason',
  'SELECT ''archived_by_user exists'' AS migration_info')
  FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'room_booking' AND COLUMN_NAME = 'archived_by_user');
PREPARE m3_s3 FROM @m3_col_sql; EXECUTE m3_s3; DEALLOCATE PREPARE m3_s3;

SET @m3_seat_idx_sql = (SELECT IF(COUNT(*) = 0,
  'CREATE INDEX idx_room_booking_seat_date ON room_booking(seat_id, booking_date)',
  'SELECT ''idx_room_booking_seat_date exists'' AS migration_info')
  FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'room_booking' AND INDEX_NAME = 'idx_room_booking_seat_date');
PREPARE m3_s3 FROM @m3_seat_idx_sql; EXECUTE m3_s3; DEALLOCATE PREPARE m3_s3;

SET @m3_drop_setnull_fk = (SELECT IF(
  EXISTS(
    SELECT 1 FROM information_schema.REFERENTIAL_CONSTRAINTS
    WHERE CONSTRAINT_SCHEMA = DATABASE() AND TABLE_NAME = 'room_booking'
      AND CONSTRAINT_NAME = 'fk_room_booking_seat' AND DELETE_RULE NOT IN ('NO ACTION', 'RESTRICT')
  ),
  'ALTER TABLE room_booking DROP FOREIGN KEY fk_room_booking_seat',
  'SELECT ''fk_room_booking_seat drop skipped'' AS migration_info'));
PREPARE m3_s3 FROM @m3_drop_setnull_fk; EXECUTE m3_s3; DEALLOCATE PREPARE m3_s3;

-- Upgrade status check constraint to include CHECKED_IN, TEMP_LEAVE, NO_SHOW.
SET @m3_drop_ck2 = (
  SELECT IF(
    EXISTS(
      SELECT 1 FROM information_schema.TABLE_CONSTRAINTS tc
      JOIN information_schema.CHECK_CONSTRAINTS cc
        ON cc.CONSTRAINT_SCHEMA = tc.CONSTRAINT_SCHEMA AND cc.CONSTRAINT_NAME = tc.CONSTRAINT_NAME
      WHERE tc.TABLE_SCHEMA = DATABASE() AND tc.TABLE_NAME = 'room_booking'
        AND tc.CONSTRAINT_NAME = 'ck_room_booking_status'
        AND cc.CHECK_CLAUSE NOT LIKE '%NO_SHOW%'
    ),
    'ALTER TABLE room_booking DROP CHECK ck_room_booking_status',
    'SELECT ''ck_room_booking_status drop skipped'' AS migration_info'
  )
);
PREPARE m3_s3 FROM @m3_drop_ck2; EXECUTE m3_s3; DEALLOCATE PREPARE m3_s3;

SET @m3_add_ck2 = (
  SELECT IF(
    NOT EXISTS(
      SELECT 1 FROM information_schema.TABLE_CONSTRAINTS tc
      JOIN information_schema.CHECK_CONSTRAINTS cc
        ON cc.CONSTRAINT_SCHEMA = tc.CONSTRAINT_SCHEMA AND cc.CONSTRAINT_NAME = tc.CONSTRAINT_NAME
      WHERE tc.TABLE_SCHEMA = DATABASE() AND tc.TABLE_NAME = 'room_booking'
        AND tc.CONSTRAINT_NAME = 'ck_room_booking_status'
        AND cc.CHECK_CLAUSE LIKE '%NO_SHOW%'
    ),
    'ALTER TABLE room_booking ADD CONSTRAINT ck_room_booking_status CHECK (status IN (''BOOKED'', ''CHECKED_IN'', ''TEMP_LEAVE'', ''COMPLETED'', ''CANCELLED'', ''NO_SHOW''))',
    'SELECT ''ck_room_booking_status up to date'' AS migration_info'
  )
);
PREPARE m3_s3 FROM @m3_add_ck2; EXECUTE m3_s3; DEALLOCATE PREPARE m3_s3;

-- Upgrade occupied_slot expression to include seat_id and active lifecycle states if needed.
SET @m3_need_occ_upgrade = (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'room_booking'
    AND COLUMN_NAME = 'occupied_slot'
    AND GENERATION_EXPRESSION NOT LIKE '%seat_id%'
);

SET @m3_drop_occ_idx = (
  SELECT IF(@m3_need_occ_upgrade > 0 AND COUNT(*) > 0,
    CONCAT('ALTER TABLE room_booking DROP INDEX `', MIN(INDEX_NAME), '`'),
    'SELECT ''occupied_slot index keep'' AS migration_info')
  FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'room_booking'
    AND NON_UNIQUE = 0 AND COLUMN_NAME = 'occupied_slot'
);
PREPARE m3_s3 FROM @m3_drop_occ_idx; EXECUTE m3_s3; DEALLOCATE PREPARE m3_s3;

SET @m3_mod_occ = (
  SELECT IF(@m3_need_occ_upgrade > 0,
    'ALTER TABLE room_booking MODIFY COLUMN occupied_slot VARCHAR(120) GENERATED ALWAYS AS (CASE WHEN status IN (''BOOKED'', ''CHECKED_IN'', ''TEMP_LEAVE'') THEN CONCAT(room_id, '':'', COALESCE(seat_id, 0), '':'', booking_date, '':'', time_slot) ELSE NULL END) STORED',
    'SELECT ''occupied_slot already includes seat_id'' AS migration_info')
);
PREPARE m3_s3 FROM @m3_mod_occ; EXECUTE m3_s3; DEALLOCATE PREPARE m3_s3;

SET @m3_add_occ_idx = (
  SELECT IF(COUNT(*) = 0,
    'ALTER TABLE room_booking ADD UNIQUE KEY uk_room_booking_occupied_slot (occupied_slot)',
    'SELECT ''occupied_slot unique index exists'' AS migration_info')
  FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'room_booking'
    AND NON_UNIQUE = 0 AND COLUMN_NAME = 'occupied_slot'
);
PREPARE m3_s3 FROM @m3_add_occ_idx; EXECUTE m3_s3; DEALLOCATE PREPARE m3_s3;

SET @m3_seat_fk_sql = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE room_booking ADD CONSTRAINT fk_room_booking_seat FOREIGN KEY (seat_id) REFERENCES campus_seat(seat_id)',
  'SELECT ''fk_room_booking_seat exists'' AS migration_info')
  FROM information_schema.TABLE_CONSTRAINTS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'room_booking' AND CONSTRAINT_NAME = 'fk_room_booking_seat');
PREPARE m3_s3 FROM @m3_seat_fk_sql; EXECUTE m3_s3; DEALLOCATE PREPARE m3_s3;

CREATE TABLE IF NOT EXISTS booking_seat_fault (
  fault_id BIGINT NOT NULL AUTO_INCREMENT,
  seat_id BIGINT NOT NULL,
  room_id BIGINT NOT NULL,
  seat_code VARCHAR(32) NOT NULL,
  reporter_account_id VARCHAR(64) NOT NULL,
  reporter_username VARCHAR(64) NULL,
  severity VARCHAR(16) NOT NULL DEFAULT 'CRITICAL',
  title VARCHAR(100) NOT NULL,
  description VARCHAR(2000) NOT NULL,
  status VARCHAR(24) NOT NULL DEFAULT 'OPEN',
  m4_ticket_id BIGINT NULL,
  resolution_note VARCHAR(500) NULL,
  resolved_by VARCHAR(64) NULL,
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  resolved_at TIMESTAMP NULL,
  PRIMARY KEY (fault_id),
  KEY idx_seat_fault_seat_status (seat_id, status),
  KEY idx_seat_fault_room_status (room_id, status),
  KEY idx_seat_fault_status_created (status, created_at),
  CONSTRAINT fk_seat_fault_seat FOREIGN KEY (seat_id) REFERENCES campus_seat(seat_id) ON DELETE CASCADE,
  CONSTRAINT fk_seat_fault_room FOREIGN KEY (room_id) REFERENCES campus_room(room_id) ON DELETE CASCADE,
  CONSTRAINT ck_seat_fault_severity CHECK (severity IN ('MINOR', 'CRITICAL')),
  CONSTRAINT ck_seat_fault_status CHECK (status IN ('OPEN', 'IN_PROGRESS', 'RESOLVED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
