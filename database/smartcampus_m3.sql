-- M3: Additive room-booking schema. Apply to the database used by the backend.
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

CREATE TABLE IF NOT EXISTS room_booking (
  booking_id BIGINT NOT NULL AUTO_INCREMENT,
  room_id BIGINT NOT NULL,
  -- Role + the immutable username primary key (for example stu:alice).
  -- NULL is reserved for unresolved legacy history after the ownership migration.
  account_id VARCHAR(80) NULL,
  username VARCHAR(50) NOT NULL,
  booking_date DATE NOT NULL,
  time_slot VARCHAR(20) NOT NULL,
  status VARCHAR(20) NOT NULL DEFAULT 'BOOKED',
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  cancelled_at TIMESTAMP NULL,
  occupied_slot VARCHAR(100) GENERATED ALWAYS AS (
    CASE WHEN status = 'BOOKED' THEN CONCAT(room_id, ':', booking_date, ':', time_slot) ELSE NULL END
  ) STORED,
  PRIMARY KEY (booking_id),
  UNIQUE KEY uk_room_booking_occupied_slot (occupied_slot),
  KEY idx_room_booking_account (account_id, booking_date),
  KEY idx_room_booking_room_date (room_id, booking_date),
  CONSTRAINT fk_room_booking_room FOREIGN KEY (room_id) REFERENCES campus_room(room_id),
  CONSTRAINT ck_room_booking_status CHECK (status IN ('BOOKED', 'CANCELLED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

INSERT INTO campus_room (room_code, room_name, capacity)
SELECT room_code, room_name, capacity FROM (
  SELECT 'LIB-101' AS room_code, 'Library Study Room 101' AS room_name, 6 AS capacity
  UNION ALL SELECT 'LIB-102', 'Library Study Room 102', 8
  UNION ALL SELECT 'ENG-201', 'Engineering Room 201', 12
) seed_rooms
WHERE @m3_new_room_table = 1;
