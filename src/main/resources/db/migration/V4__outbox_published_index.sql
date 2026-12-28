-- The cleanup job looks for old published rows. Without this it would scan the whole table each time.
create index idx_outbox_published
    on outbox (published_at)
    where published_at is not null;
