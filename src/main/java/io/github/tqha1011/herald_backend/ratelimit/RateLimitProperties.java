package io.github.tqha1011.herald_backend.ratelimit;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("herald.ratelimit")
public record RateLimitProperties(double otpReserve) {

    // Compact constructor to validate the otpReserve value
    // otpReserve must be above 0 and below 1, both ends excluded. It is the share of the bucket only OTP may use.
    public RateLimitProperties {
        if (otpReserve <= 0 || otpReserve >= 1) {
            throw new IllegalArgumentException("otpReserve must be between 0 and 1");
        }
    }
}
