package io.micronaut.configuration.metrics.annotation

import io.micrometer.core.instrument.Meter
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.config.MeterFilter
import io.micrometer.core.instrument.distribution.DistributionStatisticConfig
import io.micronaut.context.ApplicationContext
import reactor.core.Disposable
import reactor.core.publisher.Flux
import reactor.core.publisher.Sinks
import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

import static java.util.concurrent.TimeUnit.MILLISECONDS

class TimedLifecycleSpec extends Specification {

    @AutoCleanup
    ApplicationContext ctx = ApplicationContext.run()
    TimedLifecycleTarget target = ctx.getBean(TimedLifecycleTarget)
    MeterRegistry registry = ctx.getBean(MeterRegistry)
    PollingConditions conditions = new PollingConditions(timeout: 5)

    void "an erroring Flux records the timer once with the exception tag"() {
        when:
        target.fluxError().collectList().block()

        then:
        thrown(IllegalStateException)
        registry.get("timed.lifecycle.flux.error").tags("exception", "IllegalStateException").timer().count() == 1
        registry.find("timed.lifecycle.flux.error").timers().size() == 1
    }

    void "a cancelled Flux records the timer once with a CancellationException tag"() {
        when:
        Disposable disposable = target.fluxNever().subscribe()
        disposable.dispose()
        disposable.dispose()

        then:
        registry.get("timed.lifecycle.flux.never").tags("exception", "CancellationException").timer().count() == 1
        registry.find("timed.lifecycle.flux.never").timers().size() == 1
    }

    void "a Flux timer starts on subscribe and is not restarted by request batches"() {
        when:
        List<Integer> values = target.fluxSlow(50, 4).limitRate(5).collectList().block()

        then:
        values.size() == 50
        def timer = registry.get("timed.lifecycle.flux.slow").tags("exception", "none").timer()
        timer.count() == 1
        // 50 elements delayed by 4ms each; restarting the sample on every request(n) would record only the tail
        timer.totalTime(MILLISECONDS) >= 150
    }

    void "a Mono that is cancelled downstream after emitting is recorded as a success"() {
        when:
        Integer value = Flux.from(target.mono()).next().block()

        then:
        value == 1
        registry.get("timed.lifecycle.mono").tags("exception", "none").timer().count() == 1
        registry.find("timed.lifecycle.mono").timers().size() == 1
    }

    void "a Mono that is never subscribed records nothing"() {
        when:
        target.mono()

        then:
        registry.find("timed.lifecycle.mono").timer() == null
    }

    void "a reactive method that throws synchronously is recorded"() {
        when:
        target.monoSyncThrow().block()

        then:
        thrown(IllegalStateException)
        registry.get("timed.lifecycle.mono.sync.throw").tags("exception", "IllegalStateException").timer().count() == 1
    }

    void "a CompletionStage method that throws synchronously is recorded"() {
        when:
        target.futureSyncThrow().get()

        then:
        def e = thrown(ExecutionException)
        e.cause instanceof IllegalStateException
        registry.get("timed.lifecycle.future.sync.throw").tags("exception", "IllegalStateException").timer().count() == 1
    }

    void "a CompletionStage method that throws an Error before returning its stage stops the long task"() {
        when:
        target.longTaskFutureError()

        then:
        def e = thrown(AssertionError)
        e.message == 'direct'
        registry.get("timed.lifecycle.long.task.future.error").longTaskTimer().activeTasks() == 0
    }

    void "cancelling the returned stage before the stage of the method completes still stops the long task"() {
        given:
        CompletableFuture<Integer> source = new CompletableFuture<>()

        when:
        CompletableFuture<Integer> returned = target.longTaskFuture(source)

        then:
        registry.get("timed.lifecycle.long.task.future").longTaskTimer().activeTasks() == 1

        when:
        returned.cancel(false)
        source.complete(1)

        then:
        registry.get("timed.lifecycle.long.task.future").longTaskTimer().activeTasks() == 0
    }

    void "a reactive method that throws an Error before returning its publisher is recorded"() {
        when:
        target.monoSyncError()

        then:
        def e = thrown(AssertionError)
        e.message == 'direct'
        registry.get("timed.lifecycle.mono.sync.error").tags("exception", "AssertionError").timer().count() == 1
    }

    void "a tag expression that throws does not prevent the method from running"() {
        expect:
        target.tagExpressionError(null) == 42
        registry.find("timed.lifecycle.tag.expression.error").timer() == null
    }

    void "a tag expression that throws leaves out the timer of its annotation only"() {
        when:
        int result = target.healthyAndFailingTimers(null)

        then: 'the other timer of the method is recorded once'
        result == 7
        registry.get("timed.lifecycle.healthy").timer().count() == 1
        registry.find("timed.lifecycle.failing.tags").timer() == null

        when: 'the expression succeeds for the next invocation'
        target.healthyAndFailingTimers("abc")

        then:
        registry.get("timed.lifecycle.healthy").timer().count() == 2
        registry.get("timed.lifecycle.failing.tags").tags("length", "3").timer().count() == 1
    }

    void "a long task timer publishes its histogram when histogram = true"() {
        given: 'the distribution configuration each meter is registered with'
        Map<String, DistributionStatisticConfig> configs = [:]
        registry.config().meterFilter(new MeterFilter() {
            @Override
            DistributionStatisticConfig configure(Meter.Id id, DistributionStatisticConfig config) {
                configs[id.name] = config
                return config
            }
        })

        when:
        target.longTaskHistogram()
        target.longTaskNoHistogram()

        then:
        configs["timed.lifecycle.long.task.histogram"].isPercentileHistogram()
        !configs["timed.lifecycle.long.task.no.histogram"].isPercentileHistogram()
    }

    void "the cause of a CompletionException is used for the exception tag"() {
        when:
        target.futureAsyncError().get()

        then:
        thrown(ExecutionException)
        conditions.eventually {
            assert registry.get("timed.lifecycle.future.async.error").tags("exception", "IllegalStateException").timer().count() == 1
        }
        registry.find("timed.lifecycle.future.async.error").tags("exception", "CompletionException").timer() == null
    }

    void "longTask = true records a LongTaskTimer for a blocking method"() {
        given:
        CountDownLatch started = new CountDownLatch(1)
        CountDownLatch release = new CountDownLatch(1)

        when:
        CompletableFuture<Integer> result = CompletableFuture.supplyAsync { target.longTask(started, release) }
        started.await(5, TimeUnit.SECONDS)

        then:
        def longTaskTimer = registry.get("timed.lifecycle.long.task").tags("kind", "blocking").longTaskTimer()
        longTaskTimer.activeTasks() == 1
        registry.find("timed.lifecycle.long.task").timer() == null

        when:
        release.countDown()

        then:
        result.get(5, TimeUnit.SECONDS) == 1
        longTaskTimer.activeTasks() == 0
    }

    void "longTask = true tracks a reactive method from subscription until it terminates"() {
        given:
        Sinks.One<Integer> sink = Sinks.one()

        when:
        def mono = target.longTaskMono(sink.asMono())

        then: 'nothing is active before subscription'
        (registry.find("timed.lifecycle.long.task.mono").longTaskTimer()?.activeTasks() ?: 0) == 0

        when:
        def disposable = mono.subscribe()

        then:
        registry.get("timed.lifecycle.long.task.mono").longTaskTimer().activeTasks() == 1

        when:
        sink.tryEmitValue(1)

        then:
        registry.get("timed.lifecycle.long.task.mono").longTaskTimer().activeTasks() == 0

        when: 'a second subscription is cancelled'
        Sinks.One<Integer> sink2 = Sinks.one()
        def disposable2 = target.longTaskMono(sink2.asMono()).subscribe()

        then:
        registry.get("timed.lifecycle.long.task.mono").longTaskTimer().activeTasks() == 1

        when:
        disposable2.dispose()

        then:
        registry.get("timed.lifecycle.long.task.mono").longTaskTimer().activeTasks() == 0

        cleanup:
        disposable?.dispose()
    }

    void "longTask = true tracks a CompletionStage method until it completes"() {
        given:
        CompletableFuture<Integer> source = new CompletableFuture<>()

        when:
        def result = target.longTaskFuture(source)

        then:
        registry.get("timed.lifecycle.long.task.future").longTaskTimer().activeTasks() == 1

        when:
        source.complete(1)

        then:
        result.toCompletableFuture().get(5, TimeUnit.SECONDS) == 1
        registry.get("timed.lifecycle.long.task.future").longTaskTimer().activeTasks() == 0
    }

    void "a regular timer and a long task timer can be combined"() {
        when:
        target.timerAndLongTask()

        then:
        registry.get("timed.lifecycle.both.timer").timer().count() == 1
        registry.get("timed.lifecycle.both.long.task").longTaskTimer().activeTasks() == 0
        registry.find("timed.lifecycle.both.long.task").timer() == null
    }

    void "the timer is recorded again for each subscription"() {
        when:
        def mono = target.mono()
        mono.block()
        mono.block()

        then:
        registry.get("timed.lifecycle.mono").tags("exception", "none").timer().count() == 2
    }

    void "a slow Flux consumed with a timeout is recorded once as cancelled"() {
        when:
        target.fluxSlow(10, 500).timeout(Duration.ofMillis(50)).collectList().block()

        then:
        thrown(Exception)
        conditions.eventually {
            assert registry.get("timed.lifecycle.flux.slow").tags("exception", "CancellationException").timer().count() == 1
        }
    }
}
