-- Dispatch latency per step and lane of one k6/ramp.js run:
--   psql -v run=r1 -f k6/ramp.sql
-- Run it again once "unfinished" is 0: until then the slowest messages are not in the percentiles.
\pset footer off
with n as (
	select id, priority, status, created_at, sent_at,
	       substr(split_part(idempotency_key, ':', 2), 2)::int as rate,
	       extract(epoch from sent_at - created_at) * 1000 as ms
	from notifications
	where client_id = 'k6-ramp' and idempotency_key like :'run' || ':r%'
)
select rate, priority, count(*) as accepted,
       round(percentile_cont(0.5) within group (order by ms)) as p50_ms,
       round(percentile_cont(0.95) within group (order by ms)) as p95_ms,
       round(percentile_cont(0.99) within group (order by ms)) as p99_ms,
       count(*) filter (where status in ('EXPIRED', 'DEAD')) as dead_or_expired,
       count(*) filter (where status not in ('SENT', 'EXPIRED', 'DEAD')) as unfinished
from n
group by rate, priority
order by rate, array_position(array['OTP', 'TXN', 'MARKETING'], priority);

-- What left each lane while the steps ran, warm-up included.
select priority, date_trunc('second', sent_at) as second, count(*) as sent
into temp per_second
from notifications
where client_id = 'k6-ramp' and idempotency_key like :'run' || ':%' and sent_at is not null
group by 1, 2;
select priority, round(percentile_cont(0.5) within group (order by sent)) as sent_per_second_median, max(sent) as sent_per_second_max
from per_second group by 1 order by 1;

-- The provider accepted these more than once, as far as our own records show.
select count(*) as sent_more_than_once
from (
	select a.notification_id
	from delivery_attempts a join notifications n on n.id = a.notification_id
	where n.client_id = 'k6-ramp' and n.idempotency_key like :'run' || ':%' and a.outcome = 'OK'
	group by 1 having count(*) > 1
) t;
