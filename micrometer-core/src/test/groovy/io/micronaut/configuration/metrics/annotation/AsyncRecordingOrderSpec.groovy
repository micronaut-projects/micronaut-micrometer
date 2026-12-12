package io.micronaut.configuration.metrics.annotation

import io.micrometer.core.instrument.Meter
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.config.MeterFilter
import io.micronaut.context.ApplicationContext
import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.lang.Unroll

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The stage returned by a {@code @Timed} or {@code @Counted} method completes only once the
 * metric is recorded, even when the stage of the method completes on another thread while the
 * interceptor registers its callbacks.
 */
class AsyncRecordingOrderSpec extends Specification {

    @AutoCleanup
    ApplicationContext ctx = ApplicationContext.run()
    MeterRegistry registry = ctx.getBean(MeterRegistry)
    CountDownLatch recording = new CountDownLatch(1)
    CountDownLatch release = new CountDownLatch(1)

    @Unroll
    void "the stage returned by a #annotation method stays incomplete while its metric is being recorded"() {
        given: 'the registration of the meter is held'
        AtomicBoolean armed = new AtomicBoolean(true)
        String held = metric
        CountDownLatch started = recording
        CountDownLatch released = release
        registry.config().meterFilter(new MeterFilter() {
            @Override
            Meter.Id map(Meter.Id id) {
                if (id.name == held && armed.compareAndSet(true, false)) {
                    started.countDown()
                    released.await(10, TimeUnit.SECONDS)
                }
                id
            }
        })
        CompletingOnFirstCallbackFuture<Integer> source = new CompletingOnFirstCallbackFuture<>(1, recording)

        when: 'the stage of the method completes on another thread, which holds the recording'
        CompletableFuture<Integer> returned = invoke(ctx, source)

        then:
        !returned.done

        when:
        release.countDown()

        then:
        returned.get(10, TimeUnit.SECONDS) == 1
        registry.find(metric).meters().size() == 1

        cleanup:
        release.countDown()

        where:
        annotation | metric                     | invoke
        '@Timed'   | 'timed.lifecycle.future'   | { ApplicationContext c, CompletableFuture<Integer> s -> c.getBean(TimedLifecycleTarget).future(s) }
        '@Counted' | 'counted.lifecycle.future' | { ApplicationContext c, CompletableFuture<Integer> s -> c.getBean(CountedLifecycleTarget).future(s) }
    }
}
