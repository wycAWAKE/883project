-- M3: Additive room & seat booking schema. Apply to the database used by the backend.
-- Seed demo rooms only when this script creates the room table. Repeated
-- startup must preserve customized, disabled and deliberately removed rooms.
SET @m3_new_room_table = (
  SELECT COUNT(*) = 0 FROM information_schema.TABLES
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'campus_room'
);

CREATE TABLE IF NOT EXISTS campus_room (
  room_id BIGINT NOT NULL AUTO_INCREMENT,
  room_code VARCHAR(30) NOT NULL,
  room_name VARCHAR(100) NOT NULL,
  capacity INT NOT NULL DEFAULT 1,
  active TINYINT(1) NOT NULL DEFAULT 1,
  PRIMARY KEY (room_id),
  UNIQUE KEY uk_campus_room_code (room_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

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

CREATE TABLE IF NOT EXISTS room_booking (
  booking_id BIGINT NOT NULL AUTO_INCREMENT,
  room_id BIGINT NOT NULL,
  seat_id BIGINT NULL,
  seat_code VARCHAR(20) NULL,
  -- Role + the immutable username primary key (for example stu:alice).
  -- NULL is reserved for unresolved legacy history after the ownership migration.
  account_id VARCHAR(80) NULL,
  username VARCHAR(50) NOT NULL,
  booking_date DATE NOT NULL,
  time_slot VARCHAR(20) NOT NULL,
  status VARCHAR(20) NOT NULL DEFAULT 'BOOKED',
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  cancelled_at TIMESTAMP NULL,
  checked_in_at TIMESTAMP NULL,
  temp_leave_at TIMESTAMP NULL,
  temp_leave_until TIMESTAMP NULL,
  checked_out_at TIMESTAMP NULL,
  violation_reason VARCHAR(120) NULL,
  archived_by_user TINYINT(1) NOT NULL DEFAULT 0,
  occupied_slot VARCHAR(120) GENERATED ALWAYS AS (
    CASE WHEN status IN ('BOOKED', 'CHECKED_IN', 'TEMP_LEAVE')
      THEN CONCAT(room_id, ':', COALESCE(seat_id, 0), ':', booking_date, ':', time_slot)
      ELSE NULL END
  ) STORED,
  PRIMARY KEY (booking_id),
  UNIQUE KEY uk_room_booking_occupied_slot (occupied_slot),
  KEY idx_room_booking_account (account_id, booking_date),
  KEY idx_room_booking_room_date (room_id, booking_date),
  KEY idx_room_booking_seat_date (seat_id, booking_date),
  CONSTRAINT fk_room_booking_room FOREIGN KEY (room_id) REFERENCES campus_room(room_id),
  CONSTRAINT fk_room_booking_seat FOREIGN KEY (seat_id) REFERENCES campus_seat(seat_id),
  CONSTRAINT ck_room_booking_status CHECK (status IN ('BOOKED', 'CHECKED_IN', 'TEMP_LEAVE', 'COMPLETED', 'CANCELLED', 'NO_SHOW'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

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

INSERT INTO campus_room (room_code, room_name, capacity)
SELECT room_code, room_name, capacity FROM (
  SELECT 'LIB-101' AS room_code, 'Library Study Room 101' AS room_name, 6 AS capacity
  UNION ALL SELECT 'LIB-102', 'Library Study Room 102', 8
  UNION ALL SELECT 'ENG-201', 'Engineering Room 201', 12
) seed_rooms
WHERE @m3_new_room_table = 1;
