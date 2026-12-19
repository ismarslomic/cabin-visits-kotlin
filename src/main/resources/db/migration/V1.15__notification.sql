-- One inbox for technical problems and functional messages. The content and lifecycle are in notification (one row per
-- code and notification_key), who gets it and who has read it is in notification_recipient. The severity is not stored,
-- it comes from the code. `key` is a SQL keyword, hence notification_key. category is TECHNICAL or FUNCTIONAL.
-- A functional row has status OPEN, occurrence_count 1 and no cause_type.
-- notification.version changes when the status changes. notification_recipient.version changes when read_time changes.
create table notification
(
    id                  INTEGER      not null primary key autoincrement,
    category            VARCHAR(10)  not null,
    code                VARCHAR(50)  not null,
    notification_key    VARCHAR(255) not null,
    status              VARCHAR(10)  not null default 'OPEN',
    message             TEXT         not null,
    cause_type          VARCHAR(255),
    occurrence_count    INTEGER      not null default 1,
    first_occurred_time TEXT         not null,
    last_occurred_time  TEXT         not null,
    resolved_time       TEXT,
    created_time        TEXT         not null,
    created_by          TEXT         not null,
    updated_time        TEXT,
    updated_by          TEXT,
    version             SMALLINT     not null default 1,
    constraint chk_notification_category check (category in ('TECHNICAL', 'FUNCTIONAL')),
    constraint chk_notification_status check (status in ('OPEN', 'RESOLVED')),
    constraint chk_notification_signed_short_version check (version BETWEEN -32768 AND 32767)
);

create unique index uq_notification_code_key on notification (code, notification_key);

-- Retention deletes by category, status and time
create index idx_notification_status_resolved_time on notification (status, resolved_time);

-- read_time null means unread. updated_by is the guest who marked it, created_by is always the system.
create table notification_recipient
(
    notification_id INTEGER     not null
        constraint fk_notification_recipient_notification_id__id
            references notification on update restrict on delete cascade,
    guest_id        VARCHAR(50) not null
        constraint fk_notification_recipient_guest_id__id
            references guest on update restrict on delete cascade,
    read_time       TEXT,
    created_time    TEXT        not null,
    created_by      TEXT        not null,
    updated_time    TEXT,
    updated_by      TEXT,
    version         SMALLINT    not null default 1,
    constraint pk_notification_recipient primary key (notification_id, guest_id),
    constraint chk_notification_recipient_signed_short_version check (version BETWEEN -32768 AND 32767)
);

-- The list and the unread count read the rows of one guest by read state
create index idx_notification_recipient_guest_read_time on notification_recipient (guest_id, read_time);

-- Carry the issues of V1.13 with their ids, so the id sequence continues after the highest one
insert into notification (id, category, code, notification_key, status, message, cause_type, occurrence_count,
                          first_occurred_time, last_occurred_time, resolved_time, created_time, created_by,
                          updated_time, updated_by, version)
select id, 'TECHNICAL', code, issue_key, status, message, cause_type, occurrence_count,
       first_occurred_time, last_occurred_time, resolved_time, created_time, created_by,
       updated_time, updated_by, version
from issue;

-- Technical notifications go to the admins. Each admin gets the old read state. A database without admins gets none.
insert into notification_recipient (notification_id, guest_id, read_time, created_time, created_by)
select i.id, g.id, i.read_time, i.created_time, 'system'
from issue i
         cross join guest g
where g.role = 'ADMIN';

drop table issue;
