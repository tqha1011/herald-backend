package io.github.tqha1011.herald_backend.worker;

import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties = "herald.circuit-breaker.type=resilience4j")
class ResilienceProviderRecoveryTest extends ProviderRecoveryTest {
}
