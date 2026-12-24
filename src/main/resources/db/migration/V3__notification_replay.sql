-- Replaying a dead notification gives it a fresh retry budget. attempt_count cannot go back to 0,
-- attempt numbers are unique per notification, so remember where the current budget started.
alter table notifications
    add column replayed_at_attempt integer not null default 0;

-- The DLQ listing reads only dead rows, newest first.
create index idx_notifications_dead
    on notifications (updated_at desc, id desc)
    where status = 'DEAD';
