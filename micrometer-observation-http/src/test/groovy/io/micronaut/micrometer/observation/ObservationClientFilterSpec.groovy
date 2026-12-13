package io.micronaut.micrometer.observation

import io.micrometer.observation.Observation
import io.micrometer.observation.ObservationHandler
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpResponseProvider
import io.micronaut.http.filter.FilterContinuation
import io.micronaut.core.propagation.PropagatedContext
import io.micronaut.core.propagation.PropagatedContextElement
import io.micronaut.micrometer.observation.http.client.ObservationClientFilter
import jakarta.inject.Singleton
import spock.lang.AutoCleanup
import spock.lang.Specification

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Calls the client observation filter directly, to control when the downstream completes.
 */
class ObservationClientFilterSpec extends Specification {

    static final String SPEC_NAME = 'ObservationClientFilterSpec'

    @AutoCleanup
    ApplicationContext context = ApplicationContext.run(['spec.name': SPEC_NAME])
    ObservationClientFilter filter = context.getBean(ObservationClientFilter)
    BlockingHandler handler = context.getBean(BlockingHandler)

    void 'a cancellation while the observation is being stopped fails, and the response completes the returned stage'() {
        given:
        CompletableFuture<HttpResponse<?>> downstream = new CompletableFuture<>()
        CompletableFuture<HttpResponse<?>> returned = filter.request(HttpRequest.GET('http://localhost/client-observation'), new FixedContinuation(downstream)).toCompletableFuture()
        handler.armed.set(true)

        when: 'the response is received and the stop of the observation is held'
        Thread completer = Thread.start { downstream.complete(HttpResponse.ok()) }
        assert handler.entered.await(10, TimeUnit.SECONDS)
        boolean cancelled = returned.cancel(true)
        handler.release.countDown()
        completer.join(10_000)

        then: 'the response decided the outcome of both the caller and the observation'
        !cancelled
        returned.get(10, TimeUnit.SECONDS).code() == 200
        handler.stopped.size() == 1
        handler.stopped.peek().getLowCardinalityKeyValue('status').value == '200'
    }

    void 'a cancelled request stops its observation before the dependents of the returned stage run'() {
        given:
        CompletableFuture<HttpResponse<?>> downstream = new CompletableFuture<>()
        CompletableFuture<HttpResponse<?>> returned = filter.request(HttpRequest.GET('http://localhost/client-observation'), new FixedContinuation(downstream)).toCompletableFuture()
        List<Integer> stoppedWhenCancelled = []
        returned.whenComplete { response, error -> stoppedWhenCancelled << handler.stopped.size() }

        when:
        boolean cancelled = returned.cancel(true)

        then:
        cancelled
        returned.cancelled
        downstream.cancelled
        stoppedWhenCancelled == [1]
        handler.stopped.size() == 1
        handler.stopped.peek().getLowCardinalityKeyValue('status').value == 'CLIENT_ERROR'
    }

    void 'a failure whose response cannot be read still completes the returned stage with the failure'() {
        given:
        CompletableFuture<HttpResponse<?>> downstream = new CompletableFuture<>()
        CompletableFuture<HttpResponse<?>> returned = filter.request(HttpRequest.GET('http://localhost/client-observation'), new FixedContinuation(downstream)).toCompletableFuture()
        BrokenResponseException failure = new BrokenResponseException()

        when:
        downstream.completeExceptionally(failure)
        returned.get(10, TimeUnit.SECONDS)

        then:
        ExecutionException e = thrown()
        e.cause.is(failure)
        handler.stopped.size() == 1
        handler.stopped.peek().error.is(failure)
    }

    void 'a request cancelled from another thread completes the returned stage with the context of the caller'() {
        given:
        CompletableFuture<HttpResponse<?>> downstream = new CompletableFuture<>()
        CompletableFuture<HttpResponse<?>> returned
        try (PropagatedContext.Scope ignored = PropagatedContext.getOrEmpty().plus(new Marker('caller')).propagate()) {
            returned = filter.request(HttpRequest.GET('http://localhost/client-observation'), new FixedContinuation(downstream)).toCompletableFuture()
        }
        List<Object> seen = []
        returned.whenComplete { response, error -> seen << PropagatedContext.getOrEmpty().find(Marker).map { it.name }.orElse(null) }

        when:
        boolean cancelled = false
        Thread canceller = Thread.start {
            try (PropagatedContext.Scope ignored = PropagatedContext.getOrEmpty().plus(new Marker('canceller')).propagate()) {
                cancelled = returned.cancel(true)
            }
        }
        canceller.join(10_000)

        then:
        cancelled
        seen == ['caller']
        handler.stopped.size() == 1
    }

    void 'a failing error handler does not keep the observation of a failed request running'() {
        given:
        CompletableFuture<HttpResponse<?>> downstream = new CompletableFuture<>()
        CompletableFuture<HttpResponse<?>> returned = filter.request(HttpRequest.GET('http://localhost/client-observation'), new FixedContinuation(downstream)).toCompletableFuture()
        IllegalStateException failure = new IllegalStateException('downstream failure')
        handler.failOnError.set(true)

        when:
        downstream.completeExceptionally(failure)
        returned.get(10, TimeUnit.SECONDS)

        then:
        ExecutionException e = thrown()
        e.cause.is(failure)
        handler.stopped.size() == 1
    }

    /**
     * Marks the propagated context of a thread.
     */
    static final class Marker implements PropagatedContextElement {
        final String name

        Marker(String name) {
            this.name = name
        }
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
     * Records the stopped observations, holds the first stop once armed, and fails on errors when asked to.
     */
    @Singleton
    @Requires(property = 'spec.name', value = SPEC_NAME)
    static class BlockingHandler implements ObservationHandler<Observation.Context> {
        final AtomicBoolean armed = new AtomicBoolean()
        final CountDownLatch entered = new CountDownLatch(1)
        final CountDownLatch release = new CountDownLatch(1)
        final Queue<Observation.Context> stopped = new ConcurrentLinkedQueue<>()
        final AtomicBoolean failOnError = new AtomicBoolean()

        @Override
        void onError(Observation.Context context) {
            if (failOnError.get()) {
                throw new IllegalStateException('error handler failure')
            }
        }

        @Override
        void onStop(Observation.Context context) {
            if (armed.compareAndSet(true, false)) {
                entered.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
            stopped.add(context)
        }

        @Override
        boolean supportsContext(Observation.Context context) {
            true
        }
    }
}
