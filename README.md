# cabin-visits-kotlin

[![Code coverage](https://codecov.io/gh/ismarslomic/cabin-visits-kotlin/branch/main/graph/badge.svg)](https://codecov.io/gh/ismarslomic/cabin-visits-kotlin)

Kotlin app using Ktor server application with GraalVM to create HTTP endpoints to receive data from different sources to
collect all data belonging to a visit at Slomic Smarthytte and store it to a database.

## Licensing Information

This project uses Oracle GraalVM Native Image, which is subject to
the [Oracle GraalVM Free Terms and Conditions (GFTC)](https://www.oracle.com/downloads/licenses/graal-free-license.html).

Place names and addresses of vehicle trips come from the open APIs of Kartverket:
© [Kartverket](https://www.kartverket.no/), licensed under
[CC BY 4.0](https://creativecommons.org/licenses/by/4.0/).

## Run in Docker

The changes to this app are automatically published to Docker Hub, and you can always find the latest release at
[ismarslomic/cabin-visits-kotlin](https://hub.docker.com/r/ismarslomic/cabin-visits-kotlin)

Set the following environment variables, either by using the `.env` file and the `--env-file` option or by setting them
with the `-e` option:

| Variable                                     | Required | Default                | Description                                                                                                                                                                                                                                |
|----------------------------------------------|----------|------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `GOOGLE_CREDENTIALS_FILE_PATH`               | Yes      | N/A                    | The path to the Google Service Account credentials, inside the container.                                                                                                                                                                  |
| `GOOGLE_CALENDAR_ID`                         | Yes      | N/A                    | The id of the Google Calendar that receives one event per reservation (written by the app, never read back). Share it with the service account at "Make changes to events" level. |
| `CALENDAR_EVENT_TITLE`                       | No       | `Hyttebesøk`           | Title of the calendar event the app creates for a reservation. Existing events keep their title. |
| `CALENDAR_OUTBOX_BATCH_SIZE`                 | No       | `50`                   | The most pending calendar changes one push reads. |
| `CALENDAR_OUTBOX_DRAIN_INTERVAL_SECONDS`     | No       | `30`                   | Seconds between two pushes of the calendar outbox. |
| `CALENDAR_OUTBOX_BACKOFF_START_SECONDS`      | No       | `30`                   | Seconds to wait after the first failed push of a change. |
| `CALENDAR_OUTBOX_BACKOFF_FACTOR`             | No       | `2.0`                  | Each further failure waits this many times longer. |
| `CALENDAR_OUTBOX_BACKOFF_CAP_SECONDS`        | No       | `3600`                 | The longest wait between two pushes of a change. |
| `CALENDAR_OUTBOX_STUCK_THRESHOLD_MINUTES`    | No       | `60`                   | A change that waits longer is logged as stuck (gauges `calendar_outbox_pending` and `calendar_outbox_oldest_age_seconds` on `/metrics`). |
| `STATISTICS_DATA_START_DATE`                 | Yes      | N/A                    | First date visits are registered (format: `YYYY-MM-DD`), used in fun facts about the cabin.                                                                                                                                                |
| `CLOUDFLARE_ACCESS_TEAM_DOMAIN`              | No       | N/A                    | Team domain of Cloudflare Access (e.g., `myteam.cloudflareaccess.com`). Needed together with `CLOUDFLARE_ACCESS_AUD` for endpoints that require authentication, see [docs/authentication.md](docs/authentication.md).                      |
| `API_KEYS`                                   | No       | N/A                    | Comma separated `name:sha256` entries, the hex SHA-256 of the API key of each service (MagicMirror). Without it no service can call the API; see [docs/authentication.md](docs/authentication.md#api-key-for-a-service-magicmirror).       |
| `CLOUDFLARE_ACCESS_AUD`                      | No       | N/A                    | `AUD` tag of the Cloudflare Access application that protects the API. When missing, endpoints that require authentication respond `503`; all other endpoints are unaffected.                                                               |
| `BOOTSTRAP_ADMIN_EMAIL`                      | No       | N/A                    | Email of the first admin, created at startup only if no guest has the `ADMIN` role. Set all five `BOOTSTRAP_ADMIN_*` or none; see [docs/authentication.md](docs/authentication.md#granting-access).                                                  |
| `BOOTSTRAP_ADMIN_FIRST_NAME`                 | No       | N/A                    | First name of the first admin (1-20 characters).                                                                                                                                                                                           |
| `BOOTSTRAP_ADMIN_LAST_NAME`                  | No       | N/A                    | Last name of the first admin (1-20 characters).                                                                                                                                                                                            |
| `BOOTSTRAP_ADMIN_BIRTH_YEAR`                 | No       | N/A                    | Year of birth of the first admin.                                                                                                                                                                                                          |
| `BOOTSTRAP_ADMIN_GENDER`                     | No       | N/A                    | `MALE` or `FEMALE`.                                                                                                                                                                                                                        |
| `INFLUXDB_URL`                               | Yes      | N/A                    | Url to the InfluxDb database (e.g., `http://192.0.0.1:8086`).                                                                                                                                                                              |
| `INFLUXDB_TOKEN`                             | Yes      | N/A                    | Access Token for InfluxDb authentication.                                                                                                                                                                                                  |
| `INFLUXDB_ORG`                               | Yes      | N/A                    | InfluxDb organization.                                                                                                                                                                                                                     |
| `INFLUXDB_BUCKET`                            | Yes      | N/A                    | InfluxDb bucket name.                                                                                                                                                                                                                      |
| `INFLUXDB_CHECK_IN_MEASUREMENT`              | Yes      | N/A                    | InfluxDb measurement for check-in sensor.                                                                                                                                                                                                  |
| `INFLUXDB_CHECK_IN_RANGE_START`              | Yes      | N/A                    | Earliest date for check-in sync (RFC3339 datetime, with time zone).                                                                                                                                                                        |
| `INFLUXDB_CHECK_IN_RANGE_STOP`               | No       | now                    | Latest date for check-in sync (RFC3339 datetime, or `now`).                                                                                                                                                                                |
| `INFLUXDB_CHECK_IN_SYNC_ENABLED`             | No       | `true`                 | Enable or disable check-in sync from InfluxDb. When `false`, no sync is performed (also not the initial load).                                                                                                                             |
| `INFLUXDB_CHECK_IN_SYNC_FREQ_MINUTES`        | No       | 10                     | Frequency (in minutes) for check-in and vehicle trip sync (they share the same background task).                                                                                                                                           |
| `VEHICLE_TRIP_FILE_PATH`                     | Yes      | N/A                    | The path to the JSON file defining vehicle trips, inside the container.                                                                                                                                                                    |
| `VEHICLE_TRIP_SYNC_ENABLED`                  | No       | `true`                 | Enable or disable syncing of vehicle trips from the JLR Data Hub. When `false`, no sync is performed.                                                                                                                                               |
| `VEHICLE_TRIP_SYNC_FROM_DATE`                | Yes      | N/A                    | Lower bound for vehicle trip start date in full vehicle trip sync (format: `YYYY-MM-DD`).                                                                                                                                                  |
| `JLR_CLIENT_ID`                              | Yes      | N/A                    | Client id of the Data Access Credential in the JLR Data Hub portal (https://data.jlr.com). |
| `JLR_VIN`                                    | Yes      | N/A                    | VIN of the vehicle to read trips for. |
| `JLR_PRIVATE_KEY`                            | Yes      | N/A                    | Unencrypted RSA private key (PEM, PKCS#8 or PKCS#1, at least 2048 bits) of the credential. A literal `\n` can replace the line breaks. A secret. It is read at startup, so it must be a valid key also when `VEHICLE_TRIP_SYNC_ENABLED` is `false`. |
| `JLR_FETCH_INTERVAL_HOURS`                   | No       | 12                     | Outside the reservation window, vehicle trips are fetched when the last fetch is this many hours old. |
| `SKI_RIDE_STATS_SYNC_ENABLED`                | No       | `false`                | Enable the sync of the drop height per day of the family from the ski resort app API, and its initial load. See [DEVELOPER.md](DEVELOPER.md#ski-ride-stats-drop-height-per-day). |
| `SKI_RIDE_STATS_SYNC_FREQ_MINUTES`           | No       | `15`                   | Minutes between two passes of the ski ride stats sync. |
| `SKI_RIDE_STATS_API_BASE_URL`, `SKI_RIDE_STATS_AUTH_BASE_URL` | No | N/A          | Hosts of the ski resort app API and of its auth server. |
| `SKI_RIDE_STATS_TOKEN_PATH`, `SKI_RIDE_STATS_DAY_PATH`, `SKI_RIDE_STATS_PERIODS_PATH` | No | N/A | Paths of the token endpoint, the day leaderboard (with `{date}`) and the list of periods. |
| `SKI_RIDE_STATS_CLIENT_ID`                   | No       | N/A                    | OAuth client id (a public client). |
| `SKI_RIDE_STATS_REFRESH_TOKEN`               | No       | N/A                    | First refresh token, read only while the table `ski_ride_token` is empty. A secret. |
| `SKI_RIDE_STATS_SCOPE`                       | No       | N/A                    | Scope the app sends with a token refresh, space separated. Left out when empty. |
| `SKI_RIDE_STATS_INSTANCE_ID`                 | No       | N/A                    | App instance id header. A secret. |
| `SKI_RIDE_STATS_USER_AGENT`, `SKI_RIDE_STATS_APP_VERSION` | No | N/A             | App headers (a header that is empty is left out). |
| `SKI_RIDE_STATS_PROFILES`                    | No       | N/A                    | `profileId:guestId,...` of the family. Only these profiles are stored, friends never. Required when the sync is on, together with the hosts, paths and client id. |
| `SKI_RIDE_STATS_WINTER_START`, `SKI_RIDE_STATS_WINTER_END` | No | `11-01`, `05-31` | The winter window as `MM-dd`. It wraps over New Year when the start is after the end; start equal to end is rejected. Days outside it are not fetched by the regular sync. |
| `SKI_RIDE_STATS_INITIAL_LOAD_FROM_SEASON_ID` | No       | `17`                   | First season of the initial load (17 is winter 2019/2020). |
| `HOME_LATITUDE`, `HOME_LONGITUDE`            | Yes      | N/A                    | Position of the home. A trip start or end within `HOME_RADIUS_METERS` of it is the city `Oslo`, without a place lookup. |
| `HOME_ADDRESS`                               | Yes      | N/A                    | Address stored for trips at the home, e.g. `Street 1, 0123 Oslo, Norge`. |
| `HOME_RADIUS_METERS`                         | No       | 200                    | Radius around the home. |
| `CABIN_LATITUDE`, `CABIN_LONGITUDE`          | Yes      | N/A                    | Position of the cabin. Within `CABIN_RADIUS_METERS` of it is the city `Ullsåk`, without a place lookup. |
| `CABIN_ADDRESS`                              | Yes      | N/A                    | Address stored for trips at the cabin. |
| `CABIN_RADIUS_METERS`                        | No       | 200                    | Radius around the cabin. |

On the first start the app asks you to approve a login to the JLR Data Hub: look for `JLR_APPROVAL_REQUIRED` in the log, open the link
and approve (see [DEVELOPER.md](DEVELOPER.md#jlr-data-hub-vehicle-trips)).

Run the app with Docker:

```bash
docker run --rm -p 8079:8079 --env-file .env ismarslomic/cabin-visits-kotlin:1.0.0
```

Or use Docker Compose:

Note: make sure the folder /data and the sqlite db file on the host is writable

```yaml
services:
  cabin-visits:
    container_name: cabin-visits
    image: ismarslomic/cabin-visits-kotlin:1.0.0
    ports:
      - "8079:8079" # port for REST API
    volumes:
      - ./config:/config # the google credentials file
      - ./data:/data # sqlite db file and the vehicle trips file
    env_file:
      - .env
    restart: unless-stopped
```

```bash
docker compose up  -d
```

## HTTP API

```bash
curl http://localhost:8079
```

The API contract is committed as [`openapi/cabin-visits.json`](openapi/cabin-visits.json) and served at `/openapi.json`.
Overview of the endpoints:

| Endpoint                                     | Description                                                                                                                                    |
|----------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------|
| `GET /api/stats`                             | Live status: current and next reservation with guest statistics, all-time totals and fun facts about the guests, the cabin and the next visit. |
| `GET /api/stats/current-year`                | Quick summary of the current year.                                                                                                             |
| `GET /api/stats/years`                       | Years with reservations.                                                                                                                       |
| `GET /api/stats/years/{year}`                | Full statistics for a year, including a monthly breakdown.                                                                                     |
| `GET /api/stats/years/{year}/months/{month}` | Statistics for a month.                                                                                                                        |
| `GET /api/stats/guests`                      | Statistics for all guests: top lists, gender and age groups.                                                                                   |
| `GET /api/stats/guests/{guestId}`            | Profile of one guest: statistics, all visits (completed, ongoing and upcoming) and fun facts. See [Guest profile](#guest-profile).             |
| `GET /api/guests/{guestId}/avatar`           | The guest's avatar image (JPEG), see `avatarUrl` in the guest statistics.                                                                      |
| `GET /api/notifications`                     | The notifications of the caller, technical problems (admins only) and functional messages (filters `read`, `status`, `category`, `limit`). Also `GET /api/notifications/unread-count`, `GET /api/notifications/{id}` for one notification (a direct link), `PUT /api/notifications/{id}` to mark one read or unread and `POST /api/notifications/mark-all-read`. |
| `GET /metrics`                               | Application metrics, see [Metrics](#metrics).                                                                                                  |

# Cabin Usage Metrics

All statistics only include visits that have **started** (arrival date is today or earlier, in UTC). Future bookings
are excluded, while an ongoing visit is included. The exceptions are the next upcoming visit shown by the live
endpoint (`/api/stats`) and the upcoming visits listed in a [guest profile](#guest-profile) (marked as `UPCOMING`).

## Visits

**Definition**  
The number of distinct cabin visits. A visit starts at the arrival time and ends at the departure time.

**Source**  
Each stay is counted **once**, based on its **arrival date**.

**Example**

- 2026-03-27 18:00 → 2026-04-06 15:00

Result:

- March: **1 visit**
- April: **0 visits**

---

## Days

**Definition**  
The number of **calendar days** during which the cabin was occupied **within a specified period** (e.g. a month,
quarter, or year). Both the arrival day and departure day are included.

**Source**  
Count all calendar dates within the selected period that overlap the stay.

**Example**

Stay:

- 2026-03-27 18:00 → 2026-04-06 15:00

Result:

- March: **5 days** (27–31)
- April: **6 days** (1–6)
- Total: **11 days**

---

## Nights

**Definition**  
The number of nights spent at the cabin **within a specified period** (e.g. a month, quarter, or year).

**Source**  
Count all nights within the selected period. A night belongs to the calendar date on which it begins.

**Example**

Stay:

- 2026-03-27 18:00 → 2026-04-06 15:00

Result:

- March: **5 nights**
- April: **5 nights**
- Total: **10 nights**

---

## Occupancy

**Definition**  
The percentage of calendar days that the cabin was occupied during a given period.

**Source**  
Calculated from **Days**.

Formula:

```
Occupancy = Days / Total calendar days in period × 100
```

**Example**

Year:

- Days: **94**
- Total days: **365**

Result:

```
Occupancy = 94 / 365 × 100 = 25.8%
```

---

## Stay

**Definition**  
The duration of a single cabin visit, measured in **calendar days**. A stay always represents the **full duration of a
visit** and is **not split across reporting periods**. For period-based statistics, a stay is attributed to the period
in which the **visit started** (arrival date).

**Source**  
Calculated from the total number of **Days** for a single visit. The complete stay is always associated with the arrival
period. The same rule applies when a stay is measured in **Nights**.

A stay is the whole reservation. A guest can stay only part of it, see [Guests](#guests): the guest's own part is the
**guest stay**, and it follows the same rules with the guest's own arrival and departure date. "Longest stay" and
"Average stay" are about reservations and always use the reservation's dates.

**Example**

Stay:

- 2026-03-27 18:00 → 2026-04-06 15:00

Result:

- Duration: **11-day stay** (**10 nights**)
- Arrival month: **March**

Examples of period-based statistics:

- March:
    - Longest stay: **11 days** (**10 nights**)
    - Average stay: **11 days** (**10 nights**)
- April:
    - Longest stay: **—**
    - Average stay: **—**

---

## Guests

**Definition**  
Visits, days and nights per guest within a specified period (e.g. a month or year).

**Guest stay**  
A guest normally stays for the whole reservation. A guest who arrives later or leaves earlier has own dates
(`fromDate` and `toDate` on the guest in a reservation request, both inclusive, null means the guest follows the
reservation on that end; the reservation response always gives the stay as `stayStartDate` and `stayEndDate`). The **guest stay** is the guest's own dates, with the reservation's dates where the guest has
none. All numbers per guest below use the guest stay, so a guest without own dates gets the same numbers as the
reservation.

**Source**  
Guest **visits** follow the **Visits** definition: each guest stay is counted once, based on the guest's own **arrival
date**. Guest **days** follow the **Days** definition: all calendar dates within the selected period that overlap the
guest stay.

**Example**

Stay with guest A:

- 2026-03-27 18:00 → 2026-04-06 15:00

Result:

- March: guest A has **1 visit** and **5 days**
- April: guest A has **0 visits** and **6 days**

Same reservation, but guest B arrives on 2026-04-02 (own `fromDate`) and leaves with the group:

- March: guest B has **0 visits** and **0 days**
- April: guest B has **1 visit** and **5 days** (2–6)

Guest **nights** follow the **Stay** definition: the full nights of every guest stay that started in the period (also
for a stay that is still ongoing).

**Reservation period or guest stay**  
Only the numbers per guest use the guest stay. Everything about the cabin uses the reservation: occupancy, visits and
nights per reservation, longest and average stay, average group size, unique guests, who is listed in the live
statistics (every guest of the current and next reservation, each with `stayStartDate` and `stayEndDate`, so a guest
who has not arrived yet or has left can be told apart), check-in/out and driving. The full table is in
[docs/solution_architecture.md](docs/solution_architecture.md#reservation-period-vs-guest-stay).

**Ranks**  
Guests are ranked by visits and by days (1 = most, tied guests share a rank and the next rank is skipped). The ranking
is given both among all guests and among guests only, with the family excluded (`null` for family members).

## Guest profile

`GET /api/stats/guests/{guestId}` returns the profile of one guest as of today, for example for a guest page on a smart
mirror. It answers `404` if the guest does not exist.

- **guest**: the guest's statistics (visits, days, nights, ranks, first and last visit date, avatar url). If the guest
  is at the cabin right now, the last visit date is the last visit **before** the current one.
- **visits**: all visits of the guest, oldest first, each with `startDate`, `endDate`, `days`, `nights` and a `status`,
  all of the [guest stay](#guests): `COMPLETED` (the guest has left), `ONGOING` (the guest is at the cabin) or `UPCOMING`
  (the guest has not arrived yet, also when the reservation has started; not counted in the statistics).
- **funFacts**: ready-to-display fun facts in Norwegian, written about the guest by first name and sorted by priority
  (highest first). The list is **not capped**, so pick the facts to show. A fact is only included when its threshold
  holds, so the list is short for guests with few visits. Driving statistics are not part of the profile.

Fun facts are calculated by the backend, the same way as the fun facts in `/api/stats`.

## Metrics

```bash
curl http://localhost:8079/metrics
```

Besides the JVM, process and HTTP request metrics, the app exposes the state of the Google Calendar outbox:

| Metric | Meaning |
|--------|---------|
| `calendar_outbox_pending` | Calendar changes that are not pushed yet (includes changes that wait for a retry). Normally 0. |
| `calendar_outbox_oldest_age_seconds` | Seconds the oldest unpushed change has waited, 0 when none. A value above `CALENDAR_OUTBOX_STUCK_THRESHOLD_MINUTES` also logs an ERROR. |

See "Metrics" in [docs/solution_architecture.md](docs/solution_architecture.md) for how to read them.
