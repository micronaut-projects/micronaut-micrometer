package io.micronaut.configuration.metrics.annotation;

import io.micrometer.core.annotation.Timed;
import io.micrometer.core.instrument.LongTaskTimer;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.MockClock;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

@Singleton
@Requires(property = "spec.name", value = "TimedMockClockSpec")
class TimedMockClockTarget {

    static final String LONG_TASK = "timed.mock.clock.deferred.long.task";

    private final MockClock clock;
    private final MeterRegistry registry;

    TimedMockClockTarget(MockClock clock, MeterRegistry registry) {
        this.clock = clock;
        this.registry = registry;
    }

    @Timed("timed.mock.clock.mono")
    Mono<Integer> mono(Sinks.One<Integer> sink) {
        return sink.asMono();
    }

    @Timed("timed.mock.clock.deferred")
    Mono<Integer> deferred(Sinks.One<Integer> sink, Duration supplierTime) {
        return Mono.defer(() -> {
            clock.add(supplierTime);
            return sink.asMono();
        });
    }

    @Timed(value = LONG_TASK, longTask = true)
    Mono<Integer> deferredLongTask(AtomicInteger activeInSupplier) {
        return Mono.defer(() -> {
            LongTaskTimer timer = registry.find(LONG_TASK).longTaskTimer();
            activeInSupplier.set(timer == null ? 0 : timer.activeTasks());
            return Mono.just(1);
        });
    }
}
