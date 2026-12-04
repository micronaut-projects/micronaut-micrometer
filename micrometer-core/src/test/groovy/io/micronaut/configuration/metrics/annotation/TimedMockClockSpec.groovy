package io.micronaut.configuration.metrics.annotation

import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.MockClock
import io.micronaut.context.ApplicationContext
import reactor.core.publisher.Sinks
import spock.lang.AutoCleanup
import spock.lang.Specification

import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger

import static java.util.concurrent.TimeUnit.MILLISECONDS
import static java.util.concurrent.TimeUnit.SECONDS

class TimedMockClockSpec extends Specification {

    @AutoCleanup
    ApplicationContext ctx = ApplicationContext.run(['spec.name': 'TimedMockClockSpec'])
    TimedMockClockTarget target = ctx.getBean(TimedMockClockTarget)
    MeterRegistry registry = ctx.getBean(MeterRegistry)
    MockClock clock = ctx.getBean(MockClock)

    void "a Mono is timed from its subscription, not from the invocation of the method"() {
        given:
        Sinks.One<Integer> sink = Sinks.one()

        when:
        def mono = target.mono(sink)
        clock.add(Duration.ofMillis(300))
        def result = mono.toFuture()
        clock.add(Duration.ofMillis(40))
        sink.tryEmitValue(1)

        then:
        result.get(5, SECONDS) == 1
        def timer = registry.get("timed.mock.clock.mono").tags("exception", "none").timer()
        timer.count() == 1
        timer.totalTime(MILLISECONDS) == 40
    }

    void "the work of a deferred supplier is included in the duration"() {
        given:
        Sinks.One<Integer> sink = Sinks.one()

        when:
        def mono = target.deferred(sink, Duration.ofMillis(100))
        clock.add(Duration.ofMillis(300))
        def result = mono.toFuture()
        clock.add(Duration.ofMillis(50))
        sink.tryEmitValue(1)

        then:
        result.get(5, SECONDS) == 1
        def timer = registry.get("timed.mock.clock.deferred").tags("exception", "none").timer()
        timer.count() == 1
        timer.totalTime(MILLISECONDS) == 150
    }

    void "a long task is active while a deferred supplier runs"() {
        given:
        AtomicInteger activeInSupplier = new AtomicInteger(-1)

        when:
        Integer value = target.deferredLongTask(activeInSupplier).block()

        then:
        value == 1
        activeInSupplier.get() == 1
        registry.get(TimedMockClockTarget.LONG_TASK).longTaskTimer().activeTasks() == 0
    }
}
