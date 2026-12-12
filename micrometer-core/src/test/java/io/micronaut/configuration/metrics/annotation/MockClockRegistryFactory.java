package io.micronaut.configuration.metrics.annotation;

import io.micrometer.core.instrument.MockClock;
import io.micrometer.core.instrument.composite.CompositeMeterRegistry;
import io.micrometer.core.instrument.simple.SimpleConfig;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micronaut.configuration.metrics.micrometer.MeterRegistryFactory;
import io.micronaut.context.annotation.Bean;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Primary;
import io.micronaut.context.annotation.Replaces;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;

/**
 * Replaces the meter registry with one whose clock the test advances, so that durations are exact.
 */
@Factory
@Requires(property = "spec.name", value = "TimedMockClockSpec")
class MockClockRegistryFactory {

    @Singleton
    MockClock mockClock() {
        return new MockClock();
    }

    @Primary
    @Singleton
    @Bean(preDestroy = "close")
    @Replaces(bean = CompositeMeterRegistry.class, factory = MeterRegistryFactory.class)
    CompositeMeterRegistry compositeMeterRegistry(MockClock clock) {
        CompositeMeterRegistry registry = new CompositeMeterRegistry(clock);
        registry.add(new SimpleMeterRegistry(SimpleConfig.DEFAULT, clock));
        return registry;
    }
}
