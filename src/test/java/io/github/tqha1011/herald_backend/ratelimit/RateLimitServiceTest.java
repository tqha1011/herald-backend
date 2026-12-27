package io.github.tqha1011.herald_backend.ratelimit;


import io.github.tqha1011.herald_backend.TestcontainersConfiguration;
import io.github.tqha1011.herald_backend.provider.ProviderChannel;
import io.github.tqha1011.herald_backend.queue.StreamName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.*;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
public class RateLimitServiceTest {

    @Autowired
    RateLimitService rateLimitService;


    @Test
    void marketingStopAtReserveAndOtpCanStillSend(){
        ProviderChannel channel = ProviderChannel.builder()
                .id(ThreadLocalRandom.current().nextLong(1_000_000, Long.MAX_VALUE))
                .rateLimitPerSec(10)
                .build();

        for(int i = 0; i < 8; i++){
            assertThat(rateLimitService.tryAcquireToken(channel, StreamName.MARKETING)).isTrue();
        }

        // The next attempt should fail because we have reached the reserve limit for MARKETING
        assertThat(rateLimitService.tryAcquireToken(channel, StreamName.MARKETING)).isFalse();
        assertThat(rateLimitService.tryAcquireToken(channel, StreamName.OTP)).isTrue();
    }
}
