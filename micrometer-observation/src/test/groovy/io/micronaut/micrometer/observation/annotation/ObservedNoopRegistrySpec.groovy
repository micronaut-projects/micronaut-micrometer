package io.micronaut.micrometer.observation.annotation

import io.micrometer.observation.ObservationRegistry
import io.micronaut.context.ApplicationContext
import io.micronaut.core.propagation.PropagatedContext
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import spock.lang.AutoCleanup
import spock.lang.Specification

import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

class ObservedNoopRegistrySpec extends Specification {

    @AutoCleanup
    ApplicationContext ctx = ApplicationContext.run(['spec.name': 'ObservedNoopRegistrySpec'])
    ObservedLifecycleTarget target = ctx.getBean(ObservedLifecycleTarget)

    void "the registry has no handler"() {
        expect:
        ctx.getBean(ObservationRegistry).isNoop()
    }

    void "reactive results have no observation in their context"() {
        given:
        Mono<Integer> mono = Mono.just(1)
        Flux<Integer> flux = Flux.just(1, 2)

        expect:
        target.mono(mono).block() == 1
        target.flux(flux).collectList().block() == [1, 2]
        // through both lookups
        target.observationFromContext().block() == [Optional.empty(), Optional.empty()]
    }

    void "a publisher assembled before the first handler is registered is observed when it is subscribed"() {
        given:
        ObservationRegistry registry = ctx.getBean(ObservationRegistry)
        ObservedLifecycleSpec.RecordingHandler handler = new ObservedLifecycleSpec.RecordingHandler()

        when: 'the publishers are assembled while the registry is a no-op'
        Mono<Integer> mono = target.mono(Mono.just(1))
        Flux<Integer> flux = target.flux(Flux.just(1, 2))
        registry.observationConfig().observationHandler(handler)

        then:
        !registry.isNoop()
        handler.events("observed.lifecycle.mono").isEmpty()

        when:
        mono.block()
        flux.collectList().block()

        then:
        handler.events("observed.lifecycle.mono") == ["start", "stop"]
        handler.events("observed.lifecycle.flux") == ["start", "stop"]
    }

    void "a publisher subscribed after the scope of its assembly is closed sees the propagated context of the assembly"() {
        when: 'the method is called within a propagated context, and subscribed after it is closed'
        Mono<Optional<ObservedLifecycleTarget.Marker>> mono
        try (PropagatedContext.Scope scope = PropagatedContext.getOrEmpty().plus(new ObservedLifecycleTarget.Marker("assembly")).propagate()) {
            mono = target.markerFromContext()
        }
        // a plain subscriber, whose Reactor context has no propagated context, unlike block()
        CompletableFuture<Optional<ObservedLifecycleTarget.Marker>> marker = new CompletableFuture<>()
        mono.subscribe({ marker.complete(it) }, { marker.completeExceptionally(it) })

        then:
        marker.get(5, TimeUnit.SECONDS).get().value() == "assembly"
    }

    void "a reactive method that returns null returns an empty publisher"() {
        when:
        Mono<Integer> mono = target.monoNull()

        then:
        mono != null
        mono.hasElement().block() == false
    }

    void "a synchronous method that throws throws"() {
        when:
        target.syncThrow()

        then:
        thrown(IllegalStateException)
    }

    void "a reactive method that throws synchronously returns a failed publisher"() {
        when:
        Mono<Integer> mono = target.monoSyncThrow()

        then:
        noExceptionThrown()

        when:
        mono.block()

        then:
        thrown(IllegalStateException)
    }

    void "a CompletionStage method that throws synchronously returns a failed stage"() {
        when:
        CompletableFuture<Integer> future = target.futureSyncThrow()

        then:
        noExceptionThrown()

        when:
        future.get()

        then:
        ExecutionException e = thrown()
        e.cause instanceof IllegalStateException
    }

    void "cancelling the returned stage does not cancel the stage of the method"() {
        given:
        CompletableFuture<Integer> source = new CompletableFuture<>()

        when:
        CompletableFuture<Integer> returned = target.future(source)
        returned.cancel(true)

        then:
        returned.isCancelled()
        !source.isDone()

        when:
        source.complete(1)

        then:
        source.get() == 1
    }

    void "a CompletionStage method that fails asynchronously returns its failed stage"() {
        when:
        target.futureAsyncError().get()

        then:
        ExecutionException e = thrown()
        e.cause instanceof IllegalStateException
    }
}
