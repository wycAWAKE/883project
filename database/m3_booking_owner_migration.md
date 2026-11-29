# M3 booking ownership upgrade

Each existing account table uses `username` as its immutable primary key. `stu:alice`, `admin:alice`, and `dormManager:alice` therefore identify three different accounts. M3 now stores this stable key in `room_booking.account_id`; `username` remains as legacy/display data and is never used to authorize listing or cancellation.

## Applying the upgrade

### Default: pull, rebuild and restart

Git shares the SQL files, not a developer's MySQL database. The updated backend now runs `M3SchemaInitializer` before accepting requests. With a valid MySQL 8 datasource and the base `student`, `admin`, and `dorm_manager` tables already initialized, it:

- Creates missing M3 tables and adds missing `account_id` / account index to the old booking table.
- Adds the three sample rooms only when first creating `campus_room`; existing room names, capacity, disabled state and deletions are preserved.
- Binds only unambiguous legacy owners and records success as `001_booking_account_owner` in `m3_schema_history`. Later restarts do not reassign unresolved records if the set of accounts changes.
- Keeps every booking's status and occupied slot; unresolved active owners produce a warning for manual review below.

SQL is packaged at `db/m3/` on the classpath from the repository's `database/` files. Maven / IDE Maven resource processing must run after pulling; restart the backend, not just the frontend. Successful startup logs `M3 database schema is ready`. The initializer serializes concurrent instances with a MySQL named lock on the same physical connection.

If initialization fails, startup stops with `M3 database setup failed` and the SQL cause. Check the database selected by the datasource, base account tables and grants (`CREATE`, `ALTER`, `INDEX`, `SELECT`, `INSERT`, `UPDATE`, `CREATE TEMPORARY TABLES`). It does not create the base database or import other modules. Do not upload a personal database dump or run a destructive full-schema script to repair M3.

### Manual setup / restricted runtime database account

Execute the two scripts below with a setup account while the old backend is stopped. Set `smartcampus.m3.schema.enabled=false` (environment variable `SMARTCAMPUS_M3_SCHEMA_ENABLED=false`) on the runtime backend if it should not execute DDL. When automatic initialization stays enabled, the next startup validates the schema and records the one-time migration after any manual setup.

1. Back up the database and stop the backend so the old version cannot create username-only bookings during the upgrade.
2. For a fresh installation, apply `smartcampus_m3.sql`. For an existing M3 installation, keep its data and run `m3_booking_owner_migration.sql` against the configured database. The script also works after the fresh-install script and can be rerun safely.
3. Save the script's final result set. All rows with exactly one matching account across the three role tables are bound automatically. Already bound records are unchanged.
4. Review every unresolved active booking before completing the upgrade. If two roles share a username, the original data cannot establish the creator's role. The script does **not** guess, cancel, delete, or release the booking. Its occupied time slot remains protected. The unresolved row is excluded from all users' booking histories and cannot be cancelled through a same-name account.
5. After verifying the creator against reliable records or the actual user, bind that single row using the matching role table, as below. Then start/restart the updated backend. The bound booking appears immediately in that account's My bookings list and its normal Cancel button works.

Example using MySQL's client (the password is requested interactively):

```powershell
mysql --abort-source-on-error --default-character-set=utf8mb4 -u root -p --database=dormitory --execute="source database/smartcampus_m3.sql"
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

If the creator's account no longer exists, keep the row for manual review. Any decision to cancel it and release its room slot must be a separate explicit operator decision. A later migration rerun will not overwrite a manually assigned `account_id`. Automatic startup does not rerun owner inference after its recorded success. Explicitly rerunning the manual SQL will infer any still-unbound rows from the account tables as they exist at that time; review account changes first.

To list unresolved rows without rerunning inference:

```sql
SELECT booking_id, username, room_id, booking_date, time_slot, status
FROM room_booking WHERE account_id IS NULL
ORDER BY (status = 'BOOKED') DESC, booking_date, booking_id;
```
