## Initial load (at startup)

The initial load is executed on every application startup, regardless of whether it has already run before. This ensures
the database is always updated with the latest content from the vehicle trips file. With this approach, you can
change the file and restart the application to apply updates.

```mermaid
sequenceDiagram
    autonumber
    participant InitialLoad as Application: initial load
    participant VehicleTripService as Vehicle Trip Service
    participant CheckInOutSensorService as Check In Out Sensor Service
    participant CheckInOutService as Check In Out Service

    InitialLoad->>VehicleTripService: insert vehicle trips from file
    InitialLoad->>CheckInOutSensorService: fetch check in/out
    InitialLoad->>CheckInOutService: update check in/out status for all reservations
```

The ski ride stats are not part of the initial load: their own initial load (the history of the seasons) takes about 14 minutes, so it runs as the first
step of the ski ride stats task, see [Ski ride stats service](#ski-ride-stats-service).

## Background sync (continuously)

The background sync task automatically keeps application data in sync with external sources. It launches scheduled tasks
as background coroutines that:

- Periodically synchronize vehicle trips and check-in/out sensor data. Only in the daytime. Within the reservation
  window all steps run on every pass; outside it only the vehicle trips are fetched, and only when the last successful
  fetch is old, because the JLR Data Hub history may be a rolling window.
- Continuously update the check-in/out status for all reservations based on the latest data.
- Fetch the drop height per day of the family (ski ride stats) every `SKI_RIDE_STATS_SYNC_FREQ_MINUTES`, in the daytime, within the reservation
  window and the winter window (both reach 2 days past their end, one more than the other syncs for the reservation window), and keep its login alive once a day, all year. See
  [Ski ride stats service](#ski-ride-stats-service).

Each sync task operates at its own configurable interval, and all background tasks are automatically stopped when the
application is shut down to ensure a clean exit.

```mermaid
sequenceDiagram
    autonumber
    participant BackgroundSync as Application: background sync
    participant VehicleTripService as Vehicle Trip Service
    participant CheckInOutSensorService as Check In Out Sensor Service
    participant CheckInOutService as Check In Out Service
    participant SkiRideStatsService as Ski Ride Stats Service

    loop every 10 minutes (INFLUXDB_CHECK_IN_SYNC_FREQ_MINUTES)
        alt is day time
            alt is within reservation window
                BackgroundSync->>VehicleTripService: fetch vehicle trips
                BackgroundSync->>CheckInOutSensorService: fetch check in/out
                BackgroundSync->>CheckInOutService: update check in/out status for all reservations
            else is vehicle trip fetch due
                BackgroundSync->>VehicleTripService: fetch vehicle trips
            end
        end
    end

    loop every SKI_RIDE_STATS_SYNC_FREQ_MINUTES
        alt is day time, within the reservation window and within the winter window
            BackgroundSync->>SkiRideStatsService: fetch ski ride stats
        end
        BackgroundSync->>SkiRideStatsService: keep the login alive (at most once a day)
    end
```

### Rules

#### Is day time?

`DAYTIME_START (default to 08:00) <= now <= DAYTIME_END (default to 23:00)`

#### Is within reservation window?

`reservation.startTime - 1 day <= now <= reservation.endTime + 1 day`

#### Is vehicle trip fetch due?

No fetch has succeeded since startup, or `now - last successful fetch >= JLR_FETCH_INTERVAL_HOURS (default 12)`. The time
of the last success is kept in memory. A failed fetch does not count, so the next pass retries.

## Calendar outbox (reservation changes to Google Calendar)

Google Calendar is a one-way notification: the app owns the reservations and never reads the calendar back. A reservation
write (create, change of the times, delete) adds a row to `calendar_outbox` in the same transaction; a background task
pushes the rows to Google. A reservation write never waits for Google, and a Google outage never fails a write.

### Data flow

```mermaid
flowchart LR
    user["Admin / family member<br/>(Cloudflare Access)"] -->|"POST / PUT / DELETE<br/>/api/reservations"| api["Reservation routes<br/>+ ReservationService"]

    subgraph tx["One SQLite write transaction"]
        direction TB
        res[("reservation")]
        outbox[("calendar_outbox<br/>operation INSERT / UPDATE / DELETE<br/>attempts, last_error, next_attempt_time")]
    end
    api -->|"write + enqueue"| tx
    api -.->|"times changed: clear check-in/out and trips,<br/>derived again by the check-in/out job"| res

    subgraph bg["Background task, started with the sync jobs"]
        drain["CalendarOutboxDrain<br/>one run at a time, every 30 s<br/>max 50 due rows per run"]
        pusher["CalendarEventPusher<br/>decides insert / patch / restore / delete"]
        gateway["GoogleCalendarGateway<br/>client created on first use"]
        drain --> pusher --> gateway
    end
    outbox -->|"due rows, oldest first,<br/>grouped per reservation"| drain
    drain -->|"success: delete the pushed rows only<br/>failure: attempts + 1, last_error, backoff"| outbox

    gateway -->|"event id = reservation id<br/>timed, Europe/Oslo, no notifications"| google["Google Calendar"]
    google -->|"status + reason"| gateway

    drain -->|"calendar_outbox_pending<br/>calendar_outbox_oldest_age_seconds"| prom["/metrics (Prometheus)"]
    drain -->|"CALENDAR_PUSH_FAILED, CALENDAR_OUTBOX_STUCK,<br/>CALENDAR_EVENT_LOST, CALENDAR_EVENT_NOT_CREATABLE"| issues["TechnicalNotifier<br/>(log + notification table)"]
```

### One push, step by step

```mermaid
sequenceDiagram
    participant DB as SQLite (calendar_outbox)
    participant Drain as CalendarOutboxDrain
    participant Pusher as CalendarEventPusher
    participant Google as Google Calendar
    loop every drain interval (30 s)
        Drain->>DB: read due rows (next_attempt_time <= now), max batch size
        Note over Drain: group per reservation, the last row decides:<br/>DELETE means delete, anything else means upsert with the current times
        Drain->>Pusher: upsert(reservation) or delete(reservation)
        alt first operation was INSERT
            Pusher->>Google: insert (id = reservation id)
            opt 409, id already exists (e.g. deleted earlier)
                Pusher->>Google: patch with status confirmed (restore)
            end
        else UPDATE
            Pusher->>Google: patch start + end (date cleared, all-day becomes timed)
            opt 404 / 410, event is gone
                Pusher->>Google: patch with status confirmed (restore)
                opt still 404 / 410
                    Pusher->>Google: insert
                end
            end
        else DELETE
            Pusher->>Google: delete (404 / 410 counts as success)
        end
        Google-->>Pusher: result
        alt pushed (or terminal and dropped)
            Drain->>DB: delete the pushed row ids only (a change written meanwhile keeps its own row)
        else failed
            Drain->>DB: attempts + 1, last_error, next_attempt_time = now + backoff
        end
    end
```

### What happens on failure

| Result from Google | Action | Reported as | Wait before next try |
|--------------------|--------|-------------|----------------------|
| Network error, timeout, 5xx, 429, 403 rate limit | Retry, WARN log | Not reported (temporary) | `start x factor^(attempts-1)`, at most the cap (default 30 s, x2, 1 h) |
| 403 `quotaExceeded` | Keep the row | `CALENDAR_PUSH_FAILED` (ERROR) | The cap |
| 401, other 403, other 4xx (credentials, sharing, bad request) | Keep the row | `CALENDAR_PUSH_FAILED` (ERROR) | Backoff |
| 400 on insert, 409 after a failed restore | Terminal: the row is dropped | `CALENDAR_EVENT_LOST` (ERROR): the calendar differs from the reservation | None |
| Legacy reservation id (not `a-v0-9`, 5+ chars, e.g. starts with `_`) | Never inserted, the row is dropped | `CALENDAR_EVENT_NOT_CREATABLE` (WARN) | None |

All notifications are keyed by reservation id, except `CALENDAR_OUTBOX_STUCK` (one for the whole outbox). When the oldest row has
waited longer than the stuck threshold (default 60 min), the drain reports `CALENDAR_OUTBOX_STUCK` on every run.

A notification resolves itself: `CALENDAR_PUSH_FAILED` when a push of the reservation ends (pushed or given up, a give-up then
carries its own notification), `CALENDAR_EVENT_LOST` and `CALENDAR_EVENT_NOT_CREATABLE` when the calendar matches the reservation
again (a later push or delete succeeds, or the reservation is gone), `CALENDAR_OUTBOX_STUCK` when the oldest row is below
the threshold. See "Notifications (technical problems for admins)".
See "Google Calendar notifications (outbox)" in `DEVELOPER.md` for the settings (`CALENDAR_*`) and operations.

### Metrics

The drain publishes the state of the outbox as two Prometheus gauges on `GET /metrics` (unauthenticated, the Pi is only
reachable through Cloudflare). The drain sets the values after every run, so a scrape never reads the database.

| Metric | Meaning | Healthy value | Act when |
|--------|---------|---------------|----------|
| `calendar_outbox_pending` | Rows in `calendar_outbox`, including rows that wait for a retry | 0, or a few for up to one drain interval after a write | It stays above 0 and grows, or never returns to 0 |
| `calendar_outbox_oldest_age_seconds` | Age of the oldest row, 0 when the outbox is empty | 0, or below the drain interval (30 s) | It passes the stuck threshold (`CALENDAR_OUTBOX_STUCK_THRESHOLD_MINUTES`, default 60 min); the drain also logs an ERROR |

Reading them: a growing `pending` with a small `oldest_age` means the drain works and writes come faster than pushes (not a
problem). A growing `oldest_age` means one or more rows fail, so check `last_error` in `calendar_outbox` and the ERROR logs.
Both values freeze if the drain loop stops, so alert on the metric being absent or constant for a long time as well. The
gauges exist from startup and report 0 until the first drain run.

Example alert rules (Prometheus):

```yaml
- alert: CalendarOutboxStuck
  expr: calendar_outbox_oldest_age_seconds > 3600
  for: 5m
- alert: CalendarOutboxNotDraining
  expr: calendar_outbox_pending > 0 and changes(calendar_outbox_pending[1h]) == 0 and calendar_outbox_oldest_age_seconds > 600
```

The application also exposes the standard JVM, process and Ktor request metrics on the same endpoint.

## Vehicle Trip Service

The `VehicleTripService` manages the storage of vehicle trip data within the application. It provides two main
functions:

1. `insertVehicleTripsFromFile`:
   This function reads vehicle trip data from a specified JSON file (the archive of the retired InControl service), then
   updates the local database by adding new trips, updating changed trips, or skipping unchanged ones.
2. `fetchVehicleTrips`:
   This function reads the journeys of the vehicle from the JLR Data Hub REST API since a saved checkpoint. A journey
   that is an archive trip is linked to it, any other journey is stored as a new trip with a city and an address from
   Kartverket. Trips whose place lookup failed are looked up again at the start of every fetch.

Problems never stop the background loop: they are reported through the `TechnicalNotifier` (see "What happens on failure (vehicle trips)").

### insert vehicle trips from file

```mermaid
sequenceDiagram
    autonumber
    participant Application
    participant VehicleTripService as Vehicle Trip Service
    participant tripsFile as file:vehicleTrips.json
    participant VehicleTripRepository as Vehicle Trip Repository
    participant vehicleTrip as db:vehicle_trip

    Application->>VehicleTripService: insert vehicle trips from file
    activate VehicleTripService
    VehicleTripService->>tripsFile: read vehicle trips from json file
    tripsFile-->>VehicleTripService: vehicle trips
    VehicleTripService->>VehicleTripRepository: add/update vehicle trips
    VehicleTripRepository->>vehicleTrip: add/update vehicle trips
    VehicleTripRepository-->>VehicleTripService: persistence result
    deactivate VehicleTripService
```

### fetch vehicle trips

```mermaid
sequenceDiagram
    autonumber
    participant VehicleTripService as Vehicle Trip Service
    participant TripPlaceService as Trip Place Service
    participant Kartverket as Kartverket (External)
    participant SyncCheckpointService as Sync Checkpoint Service
    participant JlrJourneyClient as Jlr Journey Client
    participant JlrAuthService as Jlr Auth Service
    participant JLR as JLR Data Hub (External)
    participant VehicleTripRepository as Vehicle Trip Repository

    VehicleTripService->>TripPlaceService: look up places of PLACE_MISSING trips again
    TripPlaceService->>Kartverket: place names and address of the missing points
    TripPlaceService->>VehicleTripRepository: update places and data quality

    VehicleTripService->>SyncCheckpointService: checkpoint for vehicle trips
    Note over VehicleTripService: none: start at VEHICLE_TRIP_SYNC_FROM_DATE (full sync)<br/>else start of the checkpoint date, Oslo time

    loop every page of 100 journeys
        VehicleTripService->>JlrJourneyClient: journeys since the start
        JlrJourneyClient->>JlrAuthService: access token
        JlrJourneyClient->>JLR: GET /v1/vehicles/{vin}/journeys (DPoP proof)
        JLR-->>JlrJourneyClient: page of journeys
    end

    loop every journey
        VehicleTripService->>VehicleTripRepository: trips that ended within 2 minutes of the journey
        alt a trip has the journey id already
            Note over VehicleTripService: known, nothing to do
        else an archive trip matches (id within 10 s of the end, distance within 0.1 km)
            VehicleTripService->>VehicleTripRepository: link: journey id and coordinates only
        else new trip
            VehicleTripService->>TripPlaceService: places of start and end
            TripPlaceService->>Kartverket: place names and address (not for home and cabin)
            VehicleTripService->>VehicleTripRepository: add trip, id = end time in epoch milliseconds
        end
    end

    VehicleTripService->>SyncCheckpointService: checkpoint = Oslo date of the latest end time
```

### JLR Data Hub login

`JlrAuthService` gives a valid access token (valid 5 minutes, renewed 60 seconds before it expires). One caller renews at
a time. Both requests to the auth server carry a `private_key_jwt` client assertion, signed with `JLR_PRIVATE_KEY`
(PS256), and the token requests and every API call carry a DPoP proof that binds the token to the same key. Assertions and
proofs are single use, so a retry gets new ones. The refresh token rotates on every use and is stored in `jlr_token`
before anything else happens.

```mermaid
flowchart TD
    start["Access token needed"] --> cached{"Cached token valid<br/>for more than 60 s?"}
    cached -->|yes| done["Use it"]
    cached -->|no| stored{"Refresh token<br/>stored?"}
    stored -->|yes| refresh["Refresh grant"]
    stored -->|no| device["Device login: report JLR_APPROVAL_REQUIRED<br/>with link and code, poll until approved"]
    refresh --> ok{"Accepted?"}
    device --> ok
    ok -->|yes| save["Store the rotated refresh token first,<br/>then cache the access token"]
    save --> done
    ok -->|"invalid_grant"| forget["Forget the refresh token,<br/>JlrAuthException: next call starts a device login"]
    ok -->|"invalid_client, unauthorized_client"| config["JlrAuthException: check client id and key"]
    ok -->|"5xx, network"| retry["JlrRequestException"]
```

The device login is approved by the owner in a browser, once, and again only when the refresh token is rejected. After a
failed or expired device login the next one starts at the earliest one hour later.

### City and address of a trip

The city decides check-in/out (`Oslo` is home, `Ullsåk` is the cabin). The first match wins:

1. **Known place:** the point is within the radius of the home or the cabin (`HOME_*`, `CABIN_*`). The configured city and
   address, no call.
2. **Village:** the approved name of the nearest `Bygdelag (bygd)` within 300 m, from the Kartverket place name search.
3. **Postal town:** of the nearest address within 300 m, from the Kartverket address search.

The address is the nearest address (the configured one for a known place) and does not affect the city. A trip is
`COMPLETE` when it has a start and an end city, otherwise `PLACE_MISSING`. A trip without a city is ignored by the
check-in/out logic until a re-resolve finds one.

### What happens on failure (vehicle trips)

| Failure | Reported as | What happens |
|---------|-------------|--------------|
| No refresh token, or the last one was rejected | `JLR_APPROVAL_REQUIRED` (WARN) with link and code | The fetch waits up to 15 minutes for the approval |
| Login rejected, device login denied or expired | `JLR_AUTH_FAILED` (ERROR) | No journeys are stored and the checkpoint stays (places of `PLACE_MISSING` trips are still looked up again first), the next pass tries again (a new device login at the earliest after one hour) |
| Data Hub down, 429, network, unreadable answer | `JLR_REQUEST_FAILED` (ERROR) | The same, after the retries of the HTTP client (3, with back-off) |
| Kartverket lookup fails for a point | `PLACE_LOOKUP_FAILED` (WARN), then `PLACE_MISSING` (WARN) | The trip is stored without that city, as `PLACE_MISSING`, and looked up again at the next fetch |
| Anything else | `FETCH_FAILED` (ERROR) | The same as for the Data Hub |

## Ski ride stats service

`SkiRideStatsService` reads the drop height of the family from the ski resort app API and stores it per person per resort day in
`ski_ride_day_stat`. It has two parts, run by one loop in one coroutine (`launchSkiRideStatsSync`, every
`SKI_RIDE_STATS_SYNC_FREQ_MINUTES`), so they never move the checkpoint at the same time:

- **Initial load** (`fetchHistory`): the first thing the loop does, once per start, at any time of day. It stores the seasons of the periods
  call (`ski_ride_season`) and walks every listed day of the winter seasons from `SKI_RIDE_STATS_INITIAL_LOAD_FROM_SEASON_ID` after the checkpoint, oldest first,
  also days outside the winter window (an early opening), with a 500 millisecond pause between calls. It is not in the application's initial load, because that blocks the start and takes about 14 minutes. It is tried
  again at every pass until the list has been walked once.
- **Keep-alive** (`keepLoginAlive`): every loop, but it only calls the token endpoint when the refresh token was not used in the last 24 hours (also right after the start).
  It runs at any time of year, outside the reservation and winter window too, so an idle refresh token does not expire.
- **Regular pass** (`fetchSkiRideStats`): only when `shouldFetchSkiRideStats` says so: the sync is on, it is day time, inside the reservation window and
  inside the winter window. Both windows reach 2 days past their end (`FINAL_AFTER_DAYS`, one day more than the other syncs use for the reservation window), so the last days of a stay and of the winter are fetched once more when
  they are final. It walks the days from the checkpoint plus one to today (Oslo date).
  While the initial load fails, no regular pass runs, because both move the same checkpoint: a regular pass would set it to a recent day and the initial load would skip
  the older days. The failure stays open as a notification until the initial load succeeds.

```mermaid
sequenceDiagram
    autonumber
    participant SyncLoop as Sync loop
    participant Service as SkiRideStatsService
    participant Api as Ski resort app API
    participant Db as SQLite

    SyncLoop->>Service: fetch history (first pass only, until it succeeds)
    Service->>Api: periods (seasons, weeks, days)
    Service->>Db: upsert seasons
    loop every day after the checkpoint
        Service->>Api: day
        Service->>Db: upsert the family rows of the day (one transaction)
        Service->>Db: move the checkpoint over final days
    end
    loop every SKI_RIDE_STATS_SYNC_FREQ_MINUTES
        SyncLoop->>Service: fetch ski ride stats (when enabled, day time, in reservation window, in winter window)
        Service->>Api: day (from the day after the checkpoint to today)
    end
```

### Rules

- **Family only.** `SKI_RIDE_STATS_PROFILES` maps the API's profile ids to guests. A friend's entry is dropped when the response is read, and names are never read.
- **Winter window.** A day outside `SKI_RIDE_STATS_WINTER_START`..`SKI_RIDE_STATS_WINTER_END` (Oslo date, wraps over New Year) is final without a call and without
  a row. The walk steps through the summer days in memory, with no calls, in the first pass of the next winter.
- **Final day.** A day is final when it is at least 2 days old, because late-synced rides can still appear. Today and yesterday are fetched again in every pass. The API's own
  `frozen` and `isPrivate` fields are not used. A family member gets a row when the response has an entry with a value for the profile, otherwise nothing is stored.
- **Checkpoint** (`sync_checkpoint` id `ski_ride_stats`, a date): every day up to and including it is final, which is stronger than the vehicle trip checkpoint. It moves over
  the longest run of final days and stops at the first day that is not final. Later days are still fetched and stored in the same pass, but a day behind an open day is
  fetched again by the next pass. It moves after every fetched day, so a restart resumes where it stopped.
- **One day, one transaction.** All family rows of a day are written by one `upsertDay`. A refetch of an unchanged day is `NO_ACTION` and keeps the version.
- **Seasons.** When a stored row refers to a season id that is not in `ski_ride_season`, the pass calls the periods endpoint once and stores the seasons. The day rows are
  written first. A failing periods call is logged and the pass goes on, the season is looked up again in the next pass. A season that the list does not have is not
  asked for again until a restart.
- **Login.** A refresh token grant of a public client. The access token is cached in memory, the refresh token is stored in `ski_ride_token` before the access token is used.
  `invalid_grant` deletes the row, blocks the sync until restart and reports `SKI_RIDE_STATS_AUTH_FAILED`.

### What happens on failure (ski ride stats)

| Failure | Reported as | What happens |
|---------|-------------|--------------|
| Login rejected, `invalid_grant`, no refresh token, a renewed token refused with `401` | `SKI_RIDE_STATS_AUTH_FAILED` (ERROR) | The pass stops. After `invalid_grant` the sync is blocked until the application restarts with a new `SKI_RIDE_STATS_REFRESH_TOKEN` |
| API down, 429, network, unexpected status, an unreadable answer, an answer for another day | `SKI_RIDE_STATS_REQUEST_FAILED` (ERROR) | The pass stops, the checkpoint stays before the failing day, the next pass tries again (after 3 retries with back-off in the HTTP client) |
| Any other exception (for example a database failure) | `SKI_RIDE_STATS_FETCH_FAILED` (ERROR) | The same |
| The periods call for an unknown season fails | `SKI_RIDE_STATS_SEASONS_FAILED` (WARN) | The pass goes on, the season is looked up again in the next pass. Resolved by the next successful periods call |
| A family guest is deleted | `SKI_RIDE_STATS_FETCH_FAILED` (ERROR) | The stored days of the guest go with it (`on delete cascade`), and every day upsert then fails on the foreign key until `SKI_RIDE_STATS_PROFILES` is changed |

These resolve after a pass that succeeds. A private profile gives no value, so no row is stored; it is not an error.

## Check In/Out Sensor Service

The `CheckInOutSensorService` manages the retrieval and storage of check-in and check-out sensor data, primarily for
tracking occupancy and usage over time. It connects to an InfluxDB time-series database, running queries within specific
time ranges to fetch sensor state changes (such as "checked in" or "checked out").
The service supports both full and incremental synchronization based on a checkpoint system, ensuring only new or
unprocessed sensor records are fetched and persisted. After fetching the data, it adds or updates records in the
internal database and updates the checkpoint to the newest processed event, maintaining efficient and accurate
synchronization with the external sensor data source.

```mermaid
sequenceDiagram
    autonumber
    participant Application
    participant CheckInOutSensorService as Check In/Out Sensor Service
    participant SyncCheckpointService as Sync Checkpoint Service
    participant SyncCheckpointRepository as Sync Checkpoint Repository
    participant sync_checkpoint as db:sync_checkpoint
    participant InfluxDb as Influx DB (external)
    participant CheckInOutSensorRepository as Check In/Out Sensor Repository
    participant check_in_out_sensor as db:check_in_out_sensor
    
    Application->>CheckInOutSensorService: fetch check on/out
    activate CheckInOutSensorService
    
    CheckInOutSensorService->>SyncCheckpointService: checkpoint for check in/out sensor
    SyncCheckpointService->>SyncCheckpointRepository: checkpoint by id
    SyncCheckpointRepository->>sync_checkpoint: checkpoint by id
    sync_checkpoint-->>SyncCheckpointRepository: checkpoint
    SyncCheckpointRepository-->>SyncCheckpointService: checkpoint
    SyncCheckpointService-->>CheckInOutSensorService: checkpoint
    
    alt is checkpoint null
        CheckInOutSensorService->>InfluxDb: read all check in/out sensor data (full sync)
        InfluxDb-->>CheckInOutSensorService: all check in/out sensor data
    else
        CheckInOutSensorService->>InfluxDb: read new check in/out sensor data (incremental sync)
        InfluxDb-->>CheckInOutSensorService: new check in/out sensor data
    end
    
    CheckInOutSensorService->>CheckInOutSensorRepository: add/update check in/out sensor data
    CheckInOutSensorRepository->>check_in_out_sensor: add/update check in/out sensor data
    CheckInOutSensorRepository-->>CheckInOutSensorService: persistence result
    
    CheckInOutSensorService->>SyncCheckpointService: add/update checkpoint for InfluxDB check in/out sensor data
    SyncCheckpointService->>SyncCheckpointRepository: add/update checkpoint
    SyncCheckpointRepository->>sync_checkpoint: add/update checkpoint
    SyncCheckpointRepository-->>SyncCheckpointService: persistence result
    
    deactivate CheckInOutSensorService
```

### What happens on failure (sensor)

A fetch that fails (InfluxDB down, bad query, storing fails) is reported as `SENSOR_FETCH_FAILED` (ERROR, key `sensor`)
and does not escape: the background loop goes on, the checkpoint stays, and the next pass tries again. A fetch that works
resolves the notification. A cancellation is not a failure and is not reported.

## Check In/Out Service

The `CheckInOutService` orchestrates the detection and recording of guests’ check-in and check-out times for cabin
reservations. It integrates data from reservations, check in/out sensor data, and vehicle trips to determine the most
accurate check-in and check-out events for each reservation.

The function `updateCheckInOutStatusForAllReservations` updates the check-in and check-out status for all reservations
by:

- Fetching all existing reservations, check in/out sensor data (by date), and relevant vehicle trips.
- For each reservation, attempt to determine check-in and check-out times through the following data sources (in
  priority order):
    1. vehicle trip
    2. check in/out sensor data, and
    3. reservation calendar times
- Persisting any new or updated check-in/out details with the reservation record.

By systematically synthesizing information from multiple sources, the service aims to ensure reservation records have
the most accurate and up-to-date check-in and check-out statuses possible.

```mermaid
sequenceDiagram
    autonumber
    participant Application
    participant CheckInOutService as Check In/Out Service
    participant ReservationSystemService as Reservation System Service
    participant CheckInOutSensorQueryService as Check In/Out Sensor Query Service
    participant VehicleTripQueryService as Vehicle Trip Query Service
    participant CabinVehicleTrip as Cabin Vehicle Trip
    
    Application->>CheckInOutService: update check in/out status for all reservations
    activate CheckInOutService
    
    CheckInOutService->>ReservationSystemService: all reservations
    ReservationSystemService-->>CheckInOutService: reservations
    
    CheckInOutService->>CheckInOutSensorQueryService: all check in/outs
    CheckInOutSensorQueryService-->>CheckInOutService: all check in/outs
    
    CheckInOutService->>VehicleTripQueryService: all vehicle trips
    VehicleTripQueryService-->>CheckInOutService: all vehicle trips
    
    CheckInOutService->>CabinVehicleTrip: find cabin trips with extra stops
    CabinVehicleTrip-->>CheckInOutService: vehicle trips
    
    loop every reservation
        CheckInOutService->>CheckInOutService: create check in
        CheckInOutService->>ReservationSystemService: set check in
        ReservationSystemService-->>CheckInOutService: persistence result
        
        CheckInOutService->>CheckInOutService: create check out
        CheckInOutService->>ReservationSystemService: set check out
        ReservationSystemService-->>CheckInOutService: persistence result
    end
    
    deactivate CheckInOutService
```

### Rules

#### Check-In Time Determination Logic

When automatically determining the check-in time for a reservation, the system follows a priority order based on
available data sources:

1. **Vehicle Trip Data**:
   If there is a vehicle trip record that likely represents the guest's arrival at the cabin, and the trip's end time is
   available, this time is used as the check-in time. The source is recorded as "Vehicle Trip".
2. **Check-In Sensor Data**:
   If no suitable vehicle trip is found, but there is a check-in sensor event matching the reservation
   and providing a check-in timestamp, this is used as the check-in time. The source is recorded as "Check-In Sensor".
3. **Reservation Start Time**:
   If neither a relevant vehicle trip nor a sensor event is available, the check-in time defaults to the reservation's
   scheduled start time. The source is indicated as "Calendar Event".

This order ensures that the system uses the **most precise and reliable check-in information available**, falling back
on the calendar when primary sources are missing.

#### Check-Out Time Determination Logic

When automatically determining the check-out time for a reservation, the system follows a prioritized set of rules to
choose the most accurate and relevant timestamp:

1. **Vehicle Trip Data**:
   If there is a vehicle trip that likely corresponds to the guest's departure from the cabin, and the trip's start time
   is available, this time is used as the check-out time. The source is labeled as "Vehicle Trip".
2. **Check-Out Sensor Data**:
   If no suitable vehicle trip is found, but a check-out sensor event provides a check-out time for the
   reservation, this timestamp is selected as the check-out time. The source is labeled as "Check-Our Sensor".
3. **Reservation End Time**:
   If neither a relevant vehicle trip nor a matching sensor event is available, the system defaults to using the
   reservation's scheduled end time as the check-out time. The source is indicated as "Calendar Event".

This logic ensures that the system always records the check-out time using the **best available evidence**, giving
priority to real-world events and falling back on the original reservation details when necessary.

### What happens on failure (check-in/out)

A reservation whose check-in/out can not be derived or stored is reported as `CHECK_IN_OUT_FAILED` (WARN, key
reservation id, with the type of the exception as cause) and the loop goes on with the other reservations. The notification
resolves when the reservation succeeds on a later pass, or when it no longer exists. A cancellation is not reported.

## Notifications (technical problems for admins)

Problems that need an admin (a login to approve, a place that could not be found, a calendar event that differs from the
reservation) are reported through `TechnicalNotifier`, not only logged. `PersistingTechnicalNotifier` logs the problem
first and then stores it as a `TECHNICAL` notification for every admin at that time, so a caller never logs the same event
itself. Storing never fails the caller. The same tables carry `FUNCTIONAL` messages to chosen users, published through
`FunctionalNotifier` (see below). The cabin-app shows them as one inbox with a read state per user.

```mermaid
flowchart LR
    services["Services and background jobs"] -->|"report / resolve<br/>(code, key, message, cause)"| reporter["PersistingTechnicalNotifier"]
    reporter -->|"log"| logs["Application log"]
    reporter -->|"record / resolve<br/>(recipients = admins)"| table[("notification<br/>notification_recipient")]
    table --> service["NotificationService"]
    service --> routes["GET /api/notifications<br/>GET /api/notifications/unread-count<br/>GET /api/notifications/{id}<br/>PUT /api/notifications/{id}<br/>POST /api/notifications/mark-all-read"]
    routes -->|"every role, own recipient rows only"| app["cabin-app notifications"]
```

There is one `notification` row per (`code`, `key`): the code says what kind of problem it is, the key what it is about (a
trip id, a reservation id, or a fixed key for a problem that has no object). The recipients are fixed when the row is
created: one `notification_recipient` row per admin, each with its own `readTime` and `version`. An admin added later does not
see older notifications, and a repeat of an open problem adds no recipients. The message is Norwegian text for humans and
never holds a response body, a URL, a token or a key (the JLR device approval link and code are the one exception). Only
the type of the exception is stored, as `causeType`.

Each response also has a nullable `target` (`type`: `VEHICLE_TRIPS`, `RESERVATIONS` or `SKI_RIDE_STATS`, and an optional `id`)
so a client can link to the object without parsing the key. It is derived from the code and key when the response is built
(`Notification.target()`), is not stored, and is `null` for a problem that has no object.

```mermaid
stateDiagram-v2
    [*] --> OPEN_UNREAD: report
    OPEN_UNREAD --> OPEN_UNREAD: report again (count + 1, new message and last time)
    OPEN_UNREAD --> OPEN_READ: PUT read = true
    OPEN_READ --> OPEN_UNREAD: PUT read = false
    OPEN_READ --> OPEN_READ: report again (stays read)
    OPEN_UNREAD --> RESOLVED: resolve
    OPEN_READ --> RESOLVED: resolve (keeps readTime)
    RESOLVED --> OPEN_UNREAD: report again (reopened, every recipient's readTime cleared)
```

A functional message is published through `PersistingFunctionalNotifier.publish(code, key, message, recipients)`, which logs it
and stores it for the guests that `recipients` (`Family`, `AllGuests`, `Guests(ids)`, `Admins`) stand for at that time, resolved
through `GuestQueryService`. It has status `OPEN`, count 1 and no cause. A publish for a code and key that already exist does
nothing, so a repeated sync does not notify twice, and the recipients are not changed. A publish whose recipients resolve to
nobody stores nothing, so the key stays free for a later publish. Each notifier rejects a code of the
other category. No producer publishes functional messages yet.

The diagram shows one recipient. The recipient `version` goes up when that recipient's read state changes (mark read or
unread, `mark-all-read`, or a reopen that clears it), not when the problem repeats or is resolved, so `PUT
/api/notifications/{id}` with an old `version` gives 412. A resolved notification can still be unread; only `OPEN` unread
notifications count in `GET /api/notifications/unread-count`. A resolved technical notification is deleted 30 days after it
was resolved, whether it was read or not, and a functional one 30 days after it was created.

| Code | Severity | Key | Reported when |
|------|----------|-----|---------------|
| `JLR_APPROVAL_REQUIRED` | WARN | `JLR_APPROVAL_REQUIRED` | The JLR login needs the owner to approve a device login (link and code in the message) |
| `JLR_AUTH_FAILED` | ERROR | `JLR_AUTH_FAILED` | The JLR login was rejected, or the device login was denied or expired |
| `JLR_REQUEST_FAILED` | ERROR | `JLR_REQUEST_FAILED` | The Data Hub is down, answers 429 or something unreadable |
| `FETCH_FAILED` | ERROR | `FETCH_FAILED` | Any other failure while fetching vehicle trips |
| `PLACE_LOOKUP_FAILED` | WARN | `PLACE_LOOKUP_FAILED:<tripId>` | The Kartverket lookup failed for a point of a trip |
| `PLACE_MISSING` | WARN | `PLACE_MISSING:<tripId>` | A trip has no city for its start or end |
| `CALENDAR_PUSH_FAILED` | ERROR | reservation id | A calendar push fails in a way that needs attention (see the calendar failure table) |
| `CALENDAR_EVENT_LOST` | ERROR | reservation id | The push was given up, so the calendar event differs from the reservation |
| `CALENDAR_EVENT_NOT_CREATABLE` | WARN | reservation id | The reservation id is not accepted by Google Calendar |
| `CALENDAR_OUTBOX_STUCK` | ERROR | `outbox` | The oldest outbox row has waited longer than the stuck threshold |
| `SENSOR_FETCH_FAILED` | ERROR | `sensor` | Fetching the check-in/out sensor data fails |
| `CHECK_IN_OUT_FAILED` | WARN | reservation id | Check-in/out can not be derived or stored for a reservation |

`NotificationCleanup` runs once an hour, around the clock, as a separate background task (like the calendar drain):

- It resolves an `OPEN` `JLR_APPROVAL_REQUIRED` notification that was last reported more than 15 minutes ago.
  `JlrAuthService` resolves it when the login ends, this is the fallback for a login that was cut off, for example by a
  restart.
- It deletes a `RESOLVED` technical notification 30 days after `resolvedTime`, read or not: a read after the resolve does
  not extend it. An `OPEN` technical notification is never deleted. It deletes a functional notification 30 days after it
  was created, read or not. The recipient rows are deleted in the same transaction.

The severity is read from `NotificationCode` and is not stored. Code names are stored in the `notification` table, so a
name can not be changed without a data migration. See "Notifications in the app" in `DEVELOPER.md` for what a message may
hold.

## Reservation period vs guest stay

A guest can stay only part of a reservation (`reservation_guest.from_date` / `to_date`, null = follows the
reservation). The statistics therefore use two bases:

- **Reservation period:** `Reservation.startDate`..`endDate` (UTC dates, both inclusive). About the cabin.
- **Guest stay:** `GuestStay` (`Reservation.stays`): the guest's own dates, each end falling back to the reservation's.
  About the guest. A guest's visit counts in the period of the guest's **own arrival date**.

| Statistic | Basis |
|---|---|
| Guest lists in `/api/stats/years/{year}` and `/months/{month}` (`guests`, `newGuests`, `topGuestByDays`): visits, days | Guest stay |
| `/api/stats/guests`: `totalVisits`, `totalDays` | Guest stay |
| `/api/stats/guests/{guestId}`: `visits` (dates, days, nights, status), `GuestStats` (visits, days, nights, ranks, first/last visit, years visited), fun facts about the guest | Guest stay |
| Live stats: `GuestStats` of the guests of the current and next reservation (visits, days, nights, ranks, first visit) | Guest stay |
| Live stats: which guests are listed (every linked guest, each with `stayStartDate`/`stayEndDate` so a client can tell who is at the cabin today), current/next reservation, remaining and upcoming nights | Reservation period |
| Cabin occupancy, occupied days/nights, visits and nights per reservation, monthly/yearly totals | Reservation period |
| `avgGroupSize` (head count of linked guests), unique guests, companions ("together with") | Reservation period |
| Check-in/out, vehicle trips and driving statistics | Reservation period |

A visit is **ongoing** for a guest between the guest's own arrival and departure, so a guest who arrives later in a
started reservation has an upcoming visit until their own arrival date.

## Vehicle trips per reservation (`GET /api/reservations/vehicle-trips`)

One call per UTC year (the year of `reservation.startDate`) gives the "Kjøring" screens: a year summary and one visit per reservation that has trips. `ReservationService.vehicleTripsByYear` reads the reservations and the pure mapper `toVehicleTripsResponse` builds the answer. Every derived value is computed on the server:

- **Groups:** `toCabin`, `atCabin` and `fromCabin`, from the trip links (`TO_CABIN`, `AT_CABIN`, `FROM_CABIN`). A group is `null` when the visit has no trips of that type. `tripCount` counts every linked leg, including `AT_CABIN`.
- **Stop:** the gap between two consecutive legs of a to/from group, no threshold. City is the end city of the earlier leg, minutes is the start of the next leg minus the end of the earlier, never below 0.
- **Totals:** summed from unrounded values and rounded once (distance one decimal, driving time in whole minutes), so a group's minutes can differ by 1 from the visit total.
- **Average speed:** the mean of the stored leg speeds, not distance divided by driving time (the vendor speed differs by about 3 km/h from that for archive trips).
- **Year averages:** `avgToCabinMinutes` and `avgFromCabinMinutes` in the summary are the mean of the visits' `toCabin` / `fromCabin` `drivingMinutes`, over the visits that have such a group, in whole minutes (decimals dropped) and `null` when no visit has one.
- **`reservationOrderInYear`:** the same number as in `GET /api/reservations`, from a `ReservationTimeline` over all reservations, including those outside the year and those without trips (the service reads the year window, then all reservations, like the reservation list).
- **`visitCount`** only counts visits with trips, so it can be lower than the number of stays in `/api/stats`.
