package io.micronaut.configuration.metrics.binder.web

import io.micrometer.core.instrument.Meter
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Timer
import io.micrometer.core.instrument.config.MeterFilter
import io.micronaut.configuration.metrics.binder.web.config.HttpClientMeterConfig
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.http.HttpMethod
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpResponseProvider
import io.micronaut.http.filter.FilterContinuation
import jakarta.inject.Singleton
import spock.lang.AutoCleanup
import spock.lang.Specification

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Calls the client metrics filter directly, to control when the downstream completes.
 */
class ClientMetricsFilterSpec extends Specification {

    static final String SPEC_NAME = 'ClientMetricsFilterSpec'

    @AutoCleanup
    ApplicationContext context = ApplicationContext.run(['spec.name': SPEC_NAME])
    ClientMetricsFilter filter = context.getBean(ClientMetricsFilter)
    MeterRegistry registry = context.getBean(MeterRegistry)
    BlockingMeterFilter blocking = context.getBean(BlockingMeterFilter)

    void 'a cancellation while the response is being recorded fails, and the response completes the returned stage'() {
        given:
        CompletableFuture<HttpResponse<?>> downstream = new CompletableFuture<>()
        CompletableFuture<HttpResponse<?>> returned = filter.filter(HttpRequest.GET('http://localhost/client-metrics'), new FixedContinuation(downstream)).toCompletableFuture()
        blocking.armed.set(true)

        when: 'the response is received and its recording is held'
        Thread completer = Thread.start { downstream.complete(HttpResponse.ok()) }
        assert blocking.entered.await(10, TimeUnit.SECONDS)
        boolean cancelled = returned.cancel(true)
        blocking.release.countDown()
        completer.join(10_000)

        then: 'the response decided the outcome of both the caller and the timer'
        !cancelled
        returned.get(10, TimeUnit.SECONDS).code() == 200
        Timer timer = registry.get(HttpClientMeterConfig.REQUESTS_METRIC).timer()
        timer.count() == 1
        timer.id.getTag('status') == '200'
    }

    void 'a cancellation before the response is received is what is recorded'() {
        given:
        CompletableFuture<HttpResponse<?>> downstream = new CompletableFuture<>()
        CompletableFuture<HttpResponse<?>> returned = filter.filter(HttpRequest.GET('http://localhost/client-metrics'), new FixedContinuation(downstream)).toCompletableFuture()

        when:
        boolean cancelled = returned.cancel(true)
        downstream.complete(HttpResponse.ok())

        then:
        cancelled
        returned.isCancelled()
        // the cancellation reached the downstream before it could complete
        downstream.isCancelled()
        Timer timer = registry.get(HttpClientMeterConfig.REQUESTS_METRIC).timer()
        timer.count() == 1
        timer.id.getTag('exception') == 'CancellationException'
    }

    void 'a downstream whose cancellation fails still leaves the returned stage cancelled'() {
        given:
        CompletableFuture<HttpResponse<?>> downstream = new ThrowingCancelFuture()
        CompletableFuture<HttpResponse<?>> returned = filter.filter(HttpRequest.GET('http://localhost/client-metrics'), new FixedContinuation(downstream)).toCompletableFuture()

        when:
        boolean cancelled = returned.cancel(true)

        then:
        cancelled
        returned.isCancelled()
        downstream.isCancelled()
        Timer timer = registry.get(HttpClientMeterConfig.REQUESTS_METRIC).timer()
        timer.count() == 1
        timer.id.getTag('exception') == 'CancellationException'
    }

    void 'a failure whose response cannot be read still completes the returned stage with the failure'() {
        given:
        CompletableFuture<HttpResponse<?>> downstream = new CompletableFuture<>()
        CompletableFuture<HttpResponse<?>> returned = filter.filter(HttpRequest.GET('http://localhost/client-metrics'), new FixedContinuation(downstream)).toCompletableFuture()
        BrokenResponseException failure = new BrokenResponseException()

        when:
        downstream.completeExceptionally(failure)
        returned.get(10, TimeUnit.SECONDS)

        then:
        ExecutionException e = thrown()
        e.cause.is(failure)
        registry.get(HttpClientMeterConfig.REQUESTS_METRIC).timer().count() == 1
    }

    void 'the method tag of a method that is not a standard one is CUSTOM'() {
        given:
        CompletableFuture<HttpResponse<?>> downstream = CompletableFuture.completedFuture(HttpResponse.ok())

        when:
        filter.filter(HttpRequest.create(HttpMethod.CUSTOM, 'http://localhost/client-metrics', 'PURGE-ALL-THE-THINGS'), new FixedContinuation(downstream))
            .toCompletableFuture().get(10, TimeUnit.SECONDS)

        then:
        registry.get(HttpClientMeterConfig.REQUESTS_METRIC).timer().id.getTag('method') == 'CUSTOM'
    }

    /**
     * A failure that provides a response, but fails to.
     */
    static final class BrokenResponseException extends RuntimeException implements HttpResponseProvider {
        BrokenResponseException() {
            super('downstream failure')
        }

        @Override
        HttpResponse<?> getResponse() {
            throw new IllegalStateException('no response')
        }
    }

    /**
     * Proceeds with a fixed stage.
     */
    static final class FixedContinuation implements FilterContinuation<CompletionStage<HttpResponse<?>>> {
        private final CompletionStage<HttpResponse<?>> stage

        FixedContinuation(CompletionStage<HttpResponse<?>> stage) {
            this.stage = stage
        }

        @Override
        FilterContinuation<CompletionStage<HttpResponse<?>>> request(HttpRequest<?> request) {
            this
        }

        @Override
        CompletionStage<HttpResponse<?>> proceed() {
            stage
        }
    }

    /**
     * A downstream whose cancellation hook fails.
     */
    static class ThrowingCancelFuture extends CompletableFuture<HttpResponse<?>> {
        @Override
        boolean cancel(boolean mayInterruptIfRunning) {
            super.cancel(mayInterruptIfRunning)
            throw new IllegalStateException('cancellation hook failed')
        }
    }

    /**
     * Holds the first registration of the client timer once armed, to hold the recording.
     */
    @Singleton
    @Requires(property = 'spec.name', value = SPEC_NAME)
    static class BlockingMeterFilter implements MeterFilter {
        final AtomicBoolean armed = new AtomicBoolean()
        final CountDownLatch entered = new CountDownLatch(1)
        final CountDownLatch release = new CountDownLatch(1)

        @Override
        Meter.Id map(Meter.Id id) {
            if (id.name == HttpClientMeterConfig.REQUESTS_METRIC && armed.compareAndSet(true, false)) {
                entered.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
            id
        }
    }
}
