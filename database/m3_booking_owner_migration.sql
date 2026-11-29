-- M3 ownership upgrade for an EXISTING database. Stop the backend while applying.
-- Run smartcampus_m3.sql first only if the M3 tables do not exist yet.
-- This script is repeatable and NEVER cancels, deletes, or releases a booking.
-- Account IDs use role + ':' + the username primary key of that role's table.

SET @m3_owner_column_sql = (
  SELECT IF(COUNT(*) = 0,
    'ALTER TABLE room_booking ADD COLUMN account_id VARCHAR(80) NULL AFTER room_id',
    'SELECT ''M3 account_id column already exists'' AS migration_info')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'room_booking' AND COLUMN_NAME = 'account_id'
);
PREPARE m3_owner_statement FROM @m3_owner_column_sql;
EXECUTE m3_owner_statement;
DEALLOCATE PREPARE m3_owner_statement;

SET @m3_owner_index_sql = (
  SELECT IF(COUNT(*) = 0,
    'CREATE INDEX idx_room_booking_account ON room_booking(account_id, booking_date)',
    'SELECT ''M3 account index already exists'' AS migration_info')
  FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'room_booking' AND INDEX_NAME = 'idx_room_booking_account'
);
PREPARE m3_owner_statement FROM @m3_owner_index_sql;
EXECUTE m3_owner_statement;
DEALLOCATE PREPARE m3_owner_statement;

DROP TEMPORARY TABLE IF EXISTS m3_account_candidates;
CREATE TEMPORARY TABLE m3_account_candidates AS
SELECT username, COUNT(*) AS candidate_count, MIN(account_id) AS account_id,
       GROUP_CONCAT(account_id ORDER BY account_id SEPARATOR ', ') AS candidate_account_ids
FROM (
  SELECT username, CONCAT('stu:', username) AS account_id FROM student
  UNION ALL
  SELECT username, CONCAT('admin:', username) AS account_id FROM admin
  UNION ALL
  SELECT username, CONCAT('dormManager:', username) AS account_id FROM dorm_manager
) accounts
GROUP BY username;

-- Only an unambiguous match can be inferred from the old username-only data.
-- Never overwrite an already bound record, including a prior manual resolution.
UPDATE room_booking b
JOIN m3_account_candidates c ON c.username = b.username AND c.candidate_count = 1
SET b.account_id = c.account_id
WHERE b.account_id IS NULL;

-- Keep this output for the operator: unresolved records retain their original
-- status and active-slot constraint, and cannot be claimed/cancelled by any user.
SELECT b.booking_id, b.username, b.room_id, b.booking_date, b.time_slot, b.status,
       COALESCE(c.candidate_account_ids, '(no matching account)') AS candidate_account_ids,
       CASE WHEN c.candidate_count > 1 THEN 'VERIFY_ROLE' ELSE 'VERIFY_ACCOUNT' END AS review_reason
FROM room_booking b
LEFT JOIN m3_account_candidates c ON c.username = b.username
WHERE b.account_id IS NULL
ORDER BY (b.status = 'BOOKED') DESC, b.booking_date, b.booking_id;

DROP TEMPORARY TABLE m3_account_candidates;
