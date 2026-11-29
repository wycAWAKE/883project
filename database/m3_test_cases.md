# M3 Room Booking Test Scenarios

Initialize the base account tables in a disposable/local database, then run Spring Boot with matching datasource settings. M3 tables and legacy ownership upgrade run automatically on startup; review any unresolved-owner warning first. Manual setup and restricted-account instructions are in `m3_booking_owner_migration.md`. Sign in through the app so requests carry a server Session cookie. Use two student accounts and same-name accounts in different roles for ownership and conflict cases.

| Case | Steps | Expected result |
| --- | --- | --- |
| Fresh M3 environment | Start updated backend against base account tables with no M3 tables | M3 tables and three sample rooms are created, startup succeeds, booking/cancellation work |
| Existing M3 environment | Start against the old username-only schema, then restart | `account_id` and its index are added; unique owners bind, unresolved rows retain status and occupied slots; repeat startup preserves data and room settings |
| Invalid database setup | Start with a missing base role table or insufficient DDL grants | Startup stops with the M3 setup error and SQL cause, rather than serving broken booking APIs |
| Availability | Select an active room and a date from today through 30 days | All fourteen consecutive one-hour slots from 08:00 to 22:00 are available by scrolling immediately; booked/past slots are disabled |
| First booking | Book one available room/date/slot | One `BOOKED` row is added and appears under My bookings |
| Same-session duplicate | Submit the same room/date/slot again | Request fails; the existing booking remains the only active row |
| Concurrent conflict | From two independent browser sessions submit the same room/date/slot at nearly the same time | Exactly one succeeds; MySQL's unique active-slot key rejects the other |
| Cancel and rebook | Cancel an owned booking, then book the same room/date/slot again | Old row remains `CANCELLED`; new row is `BOOKED` |
| Ownership | Sign in as student B and cancel student A's booking ID | Request fails and A's booking stays `BOOKED` |
| Same username, different roles | Create student, admin, and dorm-manager accounts with the same username; book distinct slots in each session | Each session sees and can cancel only its own role-qualified account's bookings |
| Clear history | Book a slot, use the history clear button, refresh, and sign in again | Every active `BOOKED` booking remains visible with its Cancel button; only cancelled history may be cleared |
| Consecutive booking | Select a room/date, scroll to a later slot and book it, then book another later slot | Room/date and list scroll position remain; the booked slot becomes occupied without resetting the view |
| Legacy ownership upgrade | Migrate unique, same-name multi-role, and deleted-account legacy records, then rerun | Unique matches bind; ambiguous/orphan rows and occupancy remain unchanged for explicit verification; reruns preserve manual bindings |
| Repeated cancel | Cancel an already cancelled booking | Request fails without changing history |
| Past / beyond range | Request yesterday or a date more than 30 days ahead | Request fails before database write |
| Invalid slot | Submit a time not in the fourteen fixed slots | Request fails before database write |
| Unauthenticated | Call `/bookings/mine`, POST `/bookings`, or cancel without Session | Request fails and no booking changes |

Automated tests cover date-window, fixed-slot, room validation, role-qualified ownership, Session identity matching, ignored client owner fields, and error translation. Run `mvn -Dtest=BookingServiceTest,BookingControllerTest test` for the unit cases. `BookingOwnershipMySqlIntegrationTest` is opt-in: set `M3_MYSQL_TEST_URL`, `M3_MYSQL_TEST_USER`, and `M3_MYSQL_TEST_PASSWORD`, then run `mvn -Dtest=BookingOwnershipMySqlIntegrationTest test`. It creates and removes only uniquely named `m3_ownership_test_*` schemas to check the real migration, its idempotence, same-name role isolation, and cancellation/rebooking without modifying the configured application database.

`BookingServiceMySqlIntegrationTest` separately verifies concurrent conflicts against MySQL's generated-column unique constraint, cancelled history, and released-slot reuse. Run that existing application-context test only against an explicitly configured disposable test database with the current schema.

`M3SchemaInitializerConfigurationTest` checks default activation, useful startup errors and the no-connection opt-out. `M3SchemaInitializerMySqlIntegrationTest` uses the same opt-in `M3_MYSQL_TEST_*` environment variables, creates only random disposable schemas and checks fresh setup, old-schema upgrade, repeat startup and preservation of existing rooms/bookings. Run from `springboot` with `mvn '-Dtest=M3SchemaInitializerConfigurationTest,M3SchemaInitializerMySqlIntegrationTest' test`. General Spring context tests disable automatic M3 DDL through `src/test/resources/application.yml`; the isolated M3 integration test explicitly invokes the initializer against its own datasource.
