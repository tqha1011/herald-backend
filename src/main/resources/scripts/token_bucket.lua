local key = KEYS[1]
local capacity = tonumber(ARGV[1])
local reserve = tonumber(ARGV[2])

local t = redis.call('TIME')
local now = t[1] * 1000 + math.floor(t[2] / 1000)

local b = redis.call('HMGET', key, 'tokens', 'last_used')

local tokens = tonumber(b[1]) or capacity
local last_used = tonumber(b[2]) or now

tokens = math.min(capacity, tokens + math.max(0, now - last_used) * capacity / 1000)

local allowed = 0 -- 0 = not allowed to proceed, 1 = allowed to proceed

if tokens - 1 >= reserve then
    allowed = 1
    tokens = tokens - 1
end

redis.call('HSET', key, 'tokens', tokens, 'last_used', now)
redis.call('PEXPIRE', key, 2000) -- Set the expiration time to 2 seconds to avoid stale keys

return allowed