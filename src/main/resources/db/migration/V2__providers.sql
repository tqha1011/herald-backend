-- Herald V2: provider simulator config. See docs/specs/01-architecture.md (Provider sim).
-- One row per fake provider; PUT /sim/providers/{name} updates the row at runtime.
-- delivery_attempts.provider references providers(name). notifications.last_provider stays
-- plain text (informational only, no FK).

create table providers (
    name                text             primary key,          -- 'primary' | 'secondary'
    channel             text             not null,
    enabled             boolean          not null default true,

    -- Simulator knobs
    latency_ms          integer          not null default 50,
    error_rate          double precision not null default 0,   -- 0..1, share of calls answered with ERROR
    timeout_rate        double precision not null default 0,   -- 0..1, share of calls that never answer
    rate_limit_per_sec  integer          not null default 1000,
    dedupe              boolean          not null default false,

    created_at          timestamptz      not null default now(),
    updated_at          timestamptz      not null default now(),

    constraint ck_providers_channel   check (channel in ('SMS', 'EMAIL', 'PUSH')),
    constraint ck_providers_latency   check (latency_ms >= 0),
    constraint ck_providers_error     check (error_rate   between 0 and 1),
    constraint ck_providers_timeout   check (timeout_rate between 0 and 1),
    constraint ck_providers_rate      check (rate_limit_per_sec > 0)
);

insert into providers (name, channel) values
    ('primary',   'SMS'),
    ('secondary', 'SMS');

-- Every attempt must point at a known provider (RESTRICT: a provider with history can't be deleted;
-- disable it with enabled = false instead). Seed rows above must exist before the constraint is added.
alter table delivery_attempts
    add constraint fk_attempts_provider foreign key (provider) references providers (name);

create index idx_attempts_provider on delivery_attempts (provider);
