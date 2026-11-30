-- M3 enhancements migration: COMPLETED status, account/created_at index, and nullable M6 sc_notification.application_id.
-- Repeatable and safe for MySQL 8.x. Does not drop or cancel existing bookings.

SET @m3_drop_ck_sql = (
  SELECT IF(
    EXISTS(
      SELECT 1 FROM information_schema.TABLE_CONSTRAINTS tc
      JOIN information_schema.CHECK_CONSTRAINTS cc
        ON cc.CONSTRAINT_SCHEMA = tc.CONSTRAINT_SCHEMA AND cc.CONSTRAINT_NAME = tc.CONSTRAINT_NAME
      WHERE tc.TABLE_SCHEMA = DATABASE() AND tc.TABLE_NAME = 'room_booking'
        AND tc.CONSTRAINT_NAME = 'ck_room_booking_status'
        AND cc.CHECK_CLAUSE NOT LIKE '%COMPLETED%'
    ),
    'ALTER TABLE room_booking DROP CHECK ck_room_booking_status',
    'SELECT ''M3 status check constraint already up to date or absent'' AS migration_info'
  )
);
PREPARE m3_enh_stmt FROM @m3_drop_ck_sql;
EXECUTE m3_enh_stmt;
DEALLOCATE PREPARE m3_enh_stmt;

SET @m3_add_ck_sql = (
  SELECT IF(
    NOT EXISTS(
      SELECT 1 FROM information_schema.TABLE_CONSTRAINTS tc
      JOIN information_schema.CHECK_CONSTRAINTS cc
        ON cc.CONSTRAINT_SCHEMA = tc.CONSTRAINT_SCHEMA AND cc.CONSTRAINT_NAME = tc.CONSTRAINT_NAME
      WHERE tc.TABLE_SCHEMA = DATABASE() AND tc.TABLE_NAME = 'room_booking'
        AND tc.CONSTRAINT_NAME = 'ck_room_booking_status'
        AND cc.CHECK_CLAUSE LIKE '%COMPLETED%'
    ),
    'ALTER TABLE room_booking ADD CONSTRAINT ck_room_booking_status CHECK (status IN (''BOOKED'', ''COMPLETED'', ''CANCELLED''))',
    'SELECT ''M3 COMPLETED status check already exists'' AS migration_info'
  )
);
PREPARE m3_enh_stmt FROM @m3_add_ck_sql;
EXECUTE m3_enh_stmt;
DEALLOCATE PREPARE m3_enh_stmt;

SET @m3_created_idx_sql = (
  SELECT IF(COUNT(*) = 0,
    'CREATE INDEX idx_room_booking_account_created ON room_booking(account_id, created_at, booking_id)',
    'SELECT ''M3 account_created index already exists'' AS migration_info')
  FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'room_booking' AND INDEX_NAME = 'idx_room_booking_account_created'
);
PREPARE m3_enh_stmt FROM @m3_created_idx_sql;
EXECUTE m3_enh_stmt;
DEALLOCATE PREPARE m3_enh_stmt;

SET @m3_notice_nullable_sql = (
  SELECT IF(COUNT(*) > 0,
    'ALTER TABLE sc_notification MODIFY COLUMN application_id VARCHAR(36) NULL',
    'SELECT ''sc_notification.application_id already nullable or table absent'' AS migration_info')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'sc_notification'
    AND COLUMN_NAME = 'application_id' AND IS_NULLABLE = 'NO'
);
PREPARE m3_enh_stmt FROM @m3_notice_nullable_sql;
EXECUTE m3_enh_stmt;
DEALLOCATE PREPARE m3_enh_stmt;
