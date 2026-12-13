package io.micronaut.micrometer.observation.annotation

import io.micrometer.observation.Observation
import io.micrometer.observation.ObservationHandler
import io.micrometer.observation.ObservationPredicate
import io.micrometer.observation.ObservationRegistry
import io.micronaut.core.async.propagation.ReactorPropagation
import io.micronaut.core.propagation.PropagatedContext
import io.micronaut.micrometer.observation.ObservationPropagationContext
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import jakarta.inject.Singleton
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import reactor.core.publisher.Sinks
import reactor.core.scheduler.Schedulers
import reactor.util.context.Context
import spock.lang.Unroll
import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import java.util.concurrent.ExecutionException

class ObservedLifecycleSpec extends Specification {

    @AutoCleanup
    ApplicationContext ctx = ApplicationContext.run(['spec.name': 'ObservedLifecycleSpec'])
    ObservedLifecycleTarget target = ctx.getBean(ObservedLifecycleTarget)
    RecordingHandler handler = ctx.getBean(RecordingHandler)
    PollingConditions conditions = new PollingConditions(timeout: 5)

    void "a Mono that is never subscribed does not start an observation"() {
        when:
        target.mono(Mono.just(1))

        then:
        handler.events("observed.lifecycle.mono").isEmpty()
    }

    void "a cancelled Mono stops the observation once"() {
        when:
        def disposable = target.mono(Mono.never()).subscribe()

        then:
        handler.events("observed.lifecycle.mono") == ["start"]

        when:
        disposable.dispose()
        disposable.dispose()

        then:
        handler.events("observed.lifecycle.mono") == ["start", "stop"]
    }

    void "a cancelled Flux, for example by a timeout, stops the observation"() {
        when:
        target.flux(Flux.never()).timeout(Duration.ofMillis(20)).collectList().block()

        then:
        thrown(Exception)
        conditions.eventually {
            assert handler.events("observed.lifecycle.flux") == ["start", "stop"]
        }
    }

    void "a Flux observation is stopped on completion rather than on the first element"() {
        given:
        Sinks.Many<Integer> sink = Sinks.many().unicast().onBackpressureBuffer()
        List<Integer> received = []

        when:
        target.flux(sink.asFlux()).subscribe({ received << it })
        sink.tryEmitNext(1)
        sink.tryEmitNext(2)

        then:
        received == [1, 2]
        handler.events("observed.lifecycle.flux") == ["start"]

        when:
        sink.tryEmitComplete()

        then:
        handler.events("observed.lifecycle.flux") == ["start", "stop"]
    }

    void "an erroring Flux records the error once and stops the observation"() {
        when:
        target.flux(Flux.concat(Flux.just(1), Flux.error(new IllegalStateException("boom")))).collectList().block()

        then:
        thrown(IllegalStateException)
        handler.events("observed.lifecycle.flux") == ["start", "error:IllegalStateException", "stop"]
    }

    void "the observation starts on subscribe and each subscription is observed"() {
        when:
        def mono = target.mono(Mono.just(1))

        then:
        handler.events("observed.lifecycle.mono").isEmpty()

        when:
        mono.block()
        mono.block()

        then:
        handler.events("observed.lifecycle.mono") == ["start", "stop", "start", "stop"]
    }

    void "a Mono consumed with next() is not treated as cancelled before it emits"() {
        when:
        Integer value = Flux.from(target.mono(Mono.just(1))).next().block()

        then:
        value == 1
        handler.events("observed.lifecycle.mono") == ["start", "stop"]
    }

    void "a Mono that emits its value before it completes is observed until it completes"() {
        given:
        Sinks.Many<Integer> sink = Sinks.many().unicast().onBackpressureBuffer()
        List<Integer> received = []
        boolean completed = false

        when:
        // a Mono lambda subscriber completes on the value, Flux.from passes the signals through as they are
        Flux.from(target.mono(Mono.fromDirect(sink.asFlux()))).subscribe({ received << it }, null, { completed = true })
        sink.tryEmitNext(1)

        then:
        received == [1]
        !completed
        handler.events("observed.lifecycle.mono") == ["start"]

        when:
        sink.tryEmitComplete()

        then:
        completed
        handler.events("observed.lifecycle.mono") == ["start", "stop"]
    }

    void "a reactive method that returns null returns an empty publisher that is observed"() {
        when:
        Mono<Integer> mono = target.monoNull()

        then:
        mono != null

        when:
        boolean completed = false
        mono.subscribe(null, null, { completed = true })

        then:
        completed
        handler.events("observed.lifecycle.mono.null") == ["start", "stop"]
    }

    void "cancelling the returned stage before the stage of the method completes still stops the observation"() {
        given:
        CompletableFuture<Integer> source = new CompletableFuture<>()

        when:
        CompletableFuture<Integer> returned = target.future(source)
        returned.cancel(true)

        then:
        handler.events("observed.lifecycle.future") == ["start"]

        when:
        source.complete(1)

        then:
        handler.events("observed.lifecycle.future") == ["start", "stop"]
    }

    @Unroll
    void "the parent observation in the Reactor context #location is the parent across a scheduler switch"() {
        given:
        ObservationRegistry registry = ctx.getBean(ObservationRegistry)
        Observation parent = Observation.start("observed.lifecycle.parent", registry)

        when: 'the subscription happens on a thread with no observation in scope'
        List<Optional<Observation>> observations = target.observationFromContext()
            .subscribeOn(Schedulers.boundedElastic())
            .contextWrite(addParent.curry(parent))
            .block()

        then: 'the upstream sees the child through both lookups'
        Observation child = observations[0].get()
        !child.is(parent)
        child.context.parentObservation.is(parent)
        observations[1].get().is(child)

        cleanup:
        parent?.stop()

        where:
        location                            | addParent
        "as a Micronaut propagated context" | { Observation p, Context c -> ReactorPropagation.addContextElement(c, new ObservationPropagationContext(p)) }
        "under the Micrometer key"          | { Observation p, Context c -> c.put("micrometer.observation", p) }
    }

    @Unroll
    void "a publisher assembled under one observation and subscribed under another #location has the observation of the subscriber as its parent"() {
        given:
        ObservationRegistry registry = ctx.getBean(ObservationRegistry)
        Observation assembly = Observation.start("observed.lifecycle.assembly", registry)
        Observation parent = Observation.start("observed.lifecycle.parent", registry)

        when: 'the method is called with the assembly observation propagated, and subscribed on another thread with the parent'
        Mono<List<Optional<Observation>>> mono
        try (PropagatedContext.Scope scope = PropagatedContext.getOrEmpty().plus(new ObservationPropagationContext(assembly)).propagate()) {
            mono = target.observationFromContext()
        }
        List<Optional<Observation>> observations = mono
            .subscribeOn(Schedulers.boundedElastic())
            .contextWrite(addParent.curry(parent))
            .block()

        then: 'the child belongs to the subscriber, and the upstream sees it'
        Observation child = observations[0].get()
        child.context.parentObservation.is(parent)
        observations[1].get().is(child)

        cleanup:
        parent?.stop()
        assembly?.stop()

        where:
        location                            | addParent
        "as a Micronaut propagated context" | { Observation p, Context c -> ReactorPropagation.addContextElement(c, new ObservationPropagationContext(p)) }
        "under the Micrometer key"          | { Observation p, Context c -> c.put("micrometer.observation", p) }
    }

    void "a publisher assembled outside a propagated context sees the propagated context of the subscribing thread"() {
        when: 'the method is called with no propagated context, and subscribed within one'
        Mono<Optional<ObservedLifecycleTarget.Marker>> mono = target.markerFromContext()
        // a plain subscriber, whose Reactor context has no propagated context, unlike block()
        CompletableFuture<Optional<ObservedLifecycleTarget.Marker>> marker = new CompletableFuture<>()
        try (PropagatedContext.Scope scope = PropagatedContext.getOrEmpty().plus(new ObservedLifecycleTarget.Marker("subscriber")).propagate()) {
            mono.subscribe({ marker.complete(it) }, { marker.completeExceptionally(it) })
        }

        then:
        marker.get(5, TimeUnit.SECONDS).get().value() == "subscriber"
        handler.events("observed.lifecycle.marker") == ["start", "stop"]
    }

    @Unroll
    void "a method that a predicate does not observe keeps the observation of the subscriber #location"() {
        given:
        ObservationRegistry registry = ctx.getBean(ObservationRegistry)
        Observation assembly = Observation.start("observed.lifecycle.assembly", registry)
        Observation parent = Observation.start("observed.lifecycle.parent", registry)

        when: 'the method is called with the assembly observation propagated, and subscribed on another thread with the parent'
        Mono<List<Optional<Observation>>> mono
        try (PropagatedContext.Scope scope = PropagatedContext.getOrEmpty().plus(new ObservationPropagationContext(assembly)).propagate()) {
            mono = target.skippedObservationFromContext()
        }
        List<Optional<Observation>> observations = mono
            .subscribeOn(Schedulers.boundedElastic())
            .contextWrite(addParent.curry(parent))
            .block()

        then: 'the upstream sees the observation of the subscriber through both lookups'
        handler.events("observed.lifecycle.skipped").isEmpty()
        observations[0].get().is(parent)
        // the Micrometer key must reach the upstream; a Micronaut propagated context may leave it unset
        micrometerKey ? observations[1].get().is(parent) : observations[1].orElse(parent).is(parent)

        cleanup:
        parent?.stop()
        assembly?.stop()

        where:
        location                            | micrometerKey | addParent
        "as a Micronaut propagated context" | false         | { Observation p, Context c -> ReactorPropagation.addContextElement(c, new ObservationPropagationContext(p)) }
        "under the Micrometer key"          | true          | { Observation p, Context c -> c.put("micrometer.observation", p) }
    }

    void "a synchronous exception is recorded once"() {
        when:
        target.syncThrow()

        then:
        thrown(IllegalStateException)
        handler.events("observed.lifecycle.sync.throw") == ["start", "error:IllegalStateException", "stop"]
    }

    void "a reactive method that throws synchronously records the error once"() {
        when:
        target.monoSyncThrow().block()

        then:
        thrown(IllegalStateException)
        handler.events("observed.lifecycle.mono.sync.throw") == ["start", "error:IllegalStateException", "stop"]
    }

    void "a CompletionStage method that throws synchronously records the error once"() {
        when:
        target.futureSyncThrow().get()

        then:
        thrown(ExecutionException)
        handler.events("observed.lifecycle.future.sync.throw") == ["start", "error:IllegalStateException", "stop"]
    }

    void "a CompletionStage method that throws an Error before returning its stage stops the observation"() {
        when:
        target.futureSyncError()

        then:
        def e = thrown(AssertionError)
        e.message == 'direct'
        handler.events("observed.lifecycle.future.sync.error") == ["start", "error:AssertionError", "stop"]
    }

    void "concurrent first invocations of a method with expressions observe their own evaluated values"() {
        given:
        CyclicBarrier barrier = new CyclicBarrier(2)

        when:
        List<String> results = ['alpha', 'beta'].collect { String arg ->
            CompletableFuture.supplyAsync {
                FirstCallBarrier.arm(barrier)
                target.concurrentExpression(arg)
            }
        }*.get(10, TimeUnit.SECONDS)

        then:
        results == ['alpha', 'beta']
        handler.events("observed.lifecycle.concurrent.alpha") == ["start", "stop"]
        handler.events("observed.lifecycle.concurrent.beta") == ["start", "stop"]
        handler.keyValue("observed.lifecycle.concurrent.alpha", "arg") == "alpha"
        handler.keyValue("observed.lifecycle.concurrent.beta", "arg") == "beta"

        when: 'the cached method is invoked again'
        target.concurrentExpression('gamma')

        then:
        handler.events("observed.lifecycle.concurrent.gamma") == ["start", "stop"]

        and: 'the interceptor keeps none of the evaluated values'
        def interceptor = ctx.getBean(Class.forName('io.micronaut.micrometer.observation.interceptor.ObservedInterceptor'))
        def dynamicMethods = interceptor.@observedMethods.values().findAll { it.dynamic() }
        !dynamicMethods.empty
        dynamicMethods.every { !it.name().startsWith('observed.lifecycle.concurrent.') && it.lowCardinalityKeyValues().stream().noneMatch { it.key == 'arg' } }
    }

    void "the cause of a CompletionException is recorded as the error"() {
        when:
        target.futureAsyncError().get()

        then:
        thrown(ExecutionException)
        conditions.eventually {
            assert handler.events("observed.lifecycle.future.async.error") == ["start", "error:IllegalStateException", "stop"]
        }
    }

    void "the observation is available from the Reactor context of the subscription"() {
        when:
        List<Optional<Observation>> observations = target.observationFromContext().block()

        then: "through both lookups"
        observations[0].get().context.name == "observed.lifecycle.context"
        observations[1].get().is(observations[0].get())
        handler.events("observed.lifecycle.context") == ["start", "stop"]
    }

    @Singleton
    @Requires(property = "spec.name", value = "ObservedLifecycleSpec")
    static class SkippingPredicate implements ObservationPredicate {

        @Override
        boolean test(String name, Observation.Context context) {
            return name != "observed.lifecycle.skipped"
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "ObservedLifecycleSpec")
    static class RecordingHandler implements ObservationHandler<Observation.Context> {

        private final Queue<List<String>> events = new ConcurrentLinkedQueue<>()
        private final Map<String, Observation.Context> started = new ConcurrentHashMap<>()

        String keyValue(String name, String key) {
            started[name]?.getLowCardinalityKeyValue(key)?.value
        }

        List<String> events(String name) {
            events.findAll { it[0] == name }.collect { it[1] }
        }

        @Override
        void onStart(Observation.Context context) {
            started[context.name] = context
            events.add([context.name, "start"])
        }

        @Override
        void onError(Observation.Context context) {
            events.add([context.name, "error:" + context.error.class.simpleName])
        }

        @Override
        void onStop(Observation.Context context) {
            events.add([context.name, "stop"])
        }

        @Override
        boolean supportsContext(Observation.Context context) {
            return true
        }
    }
}
