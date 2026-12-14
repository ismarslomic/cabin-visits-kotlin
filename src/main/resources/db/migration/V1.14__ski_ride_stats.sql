-- One row per family member per resort day with the dropheight in metres. A day without rides has no row.
create table ski_ride_day_stat
(
    id                  VARCHAR(50)        not null primary key, -- surrogate, a UUID without dashes
    created_time        TEXT               not null,
    updated_time        TEXT,
    created_by          TEXT               not null,
    updated_by          TEXT,
    version             SMALLINT default 1 not null,
    guest_id            VARCHAR(50)        not null
        constraint fk_ski_ride_day_stat_guest_id__id references guest on update restrict on delete cascade,
    date                TEXT               not null, -- resort date as returned, yyyy-MM-dd, no conversion
    dropheight          INTEGER            not null, -- metres
    season_id           INTEGER            not null, -- as returned, odd = winter
    source_updated_time TEXT               not null, -- updatedAtUtc from the response
    constraint chk_ski_ride_day_stat_signed_short_version check (version BETWEEN -32768 AND 32767)
);

create unique index uq_ski_ride_day_stat_guest_id_date on ski_ride_day_stat (guest_id, date);

-- The seasons known from the periods call. Day rows refer to a season by id, without a foreign key, because a season is
-- stored after the first day of it is seen. Only winter days are stored, but all seasons of the list are kept.
create table ski_ride_season
(
    created_time TEXT               not null,
    updated_time TEXT,
    created_by   TEXT               not null,
    updated_by   TEXT,
    version      SMALLINT default 1 not null,
    id           INTEGER            not null primary key, -- as returned
    name         TEXT               not null,             -- for example 2026/2027
    type         TEXT               not null,             -- Winter or Summer, as returned
    constraint chk_ski_ride_season_signed_short_version check (version BETWEEN -32768 AND 32767)
);

-- The refresh token of the ski API login. It may rotate on every use, so the new one is stored before the old one is
-- forgotten. A single row (id = 1), plain text like jlr_token. The access token stays in memory.
create table ski_ride_token
(
    id            INTEGER not null primary key,
    refresh_token TEXT    not null,
    updated_time  TEXT    not null,
    constraint chk_ski_ride_token_single_row check (id = 1)
);
