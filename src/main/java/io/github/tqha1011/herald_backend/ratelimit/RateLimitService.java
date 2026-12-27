package io.github.tqha1011.herald_backend.ratelimit;

import io.github.tqha1011.herald_backend.provider.ProviderChannel;
import io.github.tqha1011.herald_backend.queue.StreamName;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
@RequiredArgsConstructor
public class RateLimitService {
    private final RateLimitProperties rateLimitProperties;
    private final StringRedisTemplate redisTemplate;

    private static final RedisScript<Long> TOKEN_BUCKET_SCRIPT = RedisScript.of(
            new ClassPathResource("scripts/token_bucket.lua"), Long.class
    );


    public boolean tryAcquireToken(ProviderChannel integration, StreamName streamName) {
        int capacity = integration.getRateLimitPerSec();

        // If the stream is OTP, we don't reserve any tokens for it.
        // Otherwise, we reserve a percentage of the capacity for OTP streams.
        int reserve = streamName == StreamName.OTP ? 0 : (int) Math.ceil(capacity * rateLimitProperties.otpReserve());

        Long allowed = redisTemplate.execute(TOKEN_BUCKET_SCRIPT,
                List.of("ratelimit:channel:" + integration.getId()),
                String.valueOf(capacity),
                String.valueOf(reserve));

        return Long.valueOf(1).equals(allowed);
    }
}
