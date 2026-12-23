-- Each relay lane reads only its own stream, so the stream leads the index. Otherwise the OTP lane
-- would walk past every unpublished marketing row to find its own.
drop index idx_outbox_unpublished;

create index idx_outbox_unpublished
    on outbox (stream, id)
    where published_at is null;
