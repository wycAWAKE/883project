# M3 booking ownership upgrade

Each existing account table uses `username` as its immutable primary key. `stu:alice`, `admin:alice`, and `dormManager:alice` therefore identify three different accounts. M3 now stores this stable key in `room_booking.account_id`; `username` remains as legacy/display data and is never used to authorize listing or cancellation.

## Applying the upgrade

1. Back up the database and stop the backend so the old version cannot create username-only bookings during the upgrade.
2. For a fresh installation, apply `smartcampus_m3.sql`. For an existing M3 installation, keep its data and run `m3_booking_owner_migration.sql` against the configured database. The script also works after the fresh-install script and can be rerun safely.
3. Save the script's final result set. All rows with exactly one matching account across the three role tables are bound automatically. Already bound records are unchanged.
4. Review every unresolved active booking before completing the upgrade. If two roles share a username, the original data cannot establish the creator's role. The script does **not** guess, cancel, delete, or release the booking. Its occupied time slot remains protected. The unresolved row is excluded from all users' booking histories and cannot be cancelled through a same-name account.
5. After verifying the creator against reliable records or the actual user, bind that single row using the matching role table, as below. Then start/restart the updated backend. The bound booking appears immediately in that account's My bookings list and its normal Cancel button works.

Example using MySQL's client (the password is requested interactively):

```powershell
mysql --abort-source-on-error --default-character-set=utf8mb4 -u root -p --database=dormitory --execute="source database/m3_booking_owner_migration.sql"
```

Run this command from the repository root. Change `dormitory` to the same database configured for the application.

## Resolving an ambiguous row

First inspect its booking ID, username, room, date, time, and candidate accounts. Replace the example booking ID below with the verified row. Select the **verified role** table and prefix; do not run all three examples and do not perform a username-wide update.

```sql
-- Only after confirming that booking 123 belongs to the student account:
UPDATE room_booking b
JOIN student s ON s.username = b.username
SET b.account_id = CONCAT('stu:', s.username)
WHERE b.booking_id = 123 AND b.account_id IS NULL;

-- For a verified administrator, use JOIN admin a and CONCAT('admin:', a.username).
-- For a verified dorm manager, use JOIN dorm_manager d and CONCAT('dormManager:', d.username).
```

If the creator's account no longer exists, keep the row for manual review. Any decision to cancel it and release its room slot must be a separate explicit operator decision. A later migration rerun will not overwrite a manually assigned `account_id`.
