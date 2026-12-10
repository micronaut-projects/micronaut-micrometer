/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.micrometer.observation.interceptor;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micronaut.core.async.propagation.ReactorPropagation;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.micrometer.observation.ObservationPropagationContext;
import io.micronaut.micrometer.observation.utils.ObservedReactorPropagation;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Subscription;
import reactor.core.CoreSubscriber;
import reactor.core.Scannable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.FluxOperator;
import reactor.core.publisher.Mono;
import reactor.core.publisher.MonoOperator;
import reactor.core.publisher.Operators;
import reactor.util.context.Context;
import reactor.util.context.ContextView;

import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;

/**
 * Observes a single subscription of a reactive result: the observation is started when the publisher is subscribed
 * and stopped exactly once when it completes, errors or is cancelled, also for a {@link Mono}, which can emit its
 * value before it completes. The parent of the observation is the observation in the Reactor context of the
 * subscriber, if any, so that it does not depend on the thread that subscribes.
 *
 * @param <T> The element type
 */
final class ObservedSubscriber<T> implements CoreSubscriber<T>, Subscription, Scannable {

    @SuppressWarnings("rawtypes")
    private static final AtomicIntegerFieldUpdater<ObservedSubscriber> STOPPED_UPDATER =
        AtomicIntegerFieldUpdater.newUpdater(ObservedSubscriber.class, "stopped");

    /**
     * The key of the current observation in a Reactor context, {@code ObservationThreadLocalAccessor.KEY}, which is
     * not referenced so that Micrometer context propagation stays optional.
     */
    private static final String OBSERVATION_CONTEXT_KEY = "micrometer.observation";

    private final CoreSubscriber<? super T> actual;
    private final Observation observation;
    private final Context context;
    private @Nullable Subscription upstream;
    @SuppressWarnings("java:S1068") // accessed through STOPPED_UPDATER
    private volatile int stopped;

    private ObservedSubscriber(CoreSubscriber<? super T> actual,
                               Context actualContext,
                               PropagatedContext assemblyContext,
                               @Nullable Observation parent,
                               Observation observation) {
        this.actual = actual;
        this.observation = observation;
        // the upstream sees the propagated context of the assembly, as Micronaut propagates it to
        // a reactive result, and the observation through both lookups of the parent. Without one, it sees
        // the context of the subscriber, or else the context active on the subscribing thread, as
        // ReactorPropagation.addContextElement does
        PropagatedContext upstreamContext = assemblyContext.isEmpty()
            ? ReactorPropagation.findPropagatedContext(actualContext).orElseGet(PropagatedContext::getOrEmpty)
            : assemblyContext;
        if (observation.isNoop()) {
            if (assemblyContext.isEmpty()) {
                this.context = actualContext;
            } else {
                // an observation of the assembly must not replace that of the subscriber, which stays
                // under the Micrometer key
                this.context = ReactorPropagation.addPropagatedContext(actualContext,
                    parent == null ? upstreamContext : upstreamContext.plus(new ObservationPropagationContext(parent)));
            }
            return;
        }
        this.context = ReactorPropagation.addPropagatedContext(actualContext, upstreamContext.plus(new ObservationPropagationContext(observation)))
                .put(OBSERVATION_CONTEXT_KEY, observation);
    }

    /**
     * Observes each subscription of a {@link Mono}.
     *
     * @param source The source
     * @param observedMethod The observed method
     * @param registry The registry
     * @param <T> The element type
     * @return The observed mono
     */
    static <T> Mono<T> observe(Mono<T> source,
                               ObservedInterceptor.ObservedMethod observedMethod,
                               ObservationRegistry registry,
                               PropagatedContext assemblyContext) {
        return ObservedMono.create(source, observedMethod, registry, assemblyContext);
    }

    /**
     * Observes each subscription of a {@link Flux}.
     *
     * @param source The source
     * @param observedMethod The observed method
     * @param registry The registry
     * @param <T> The element type
     * @return The observed flux
     */
    static <T> Flux<T> observe(Flux<T> source,
                               ObservedInterceptor.ObservedMethod observedMethod,
                               ObservationRegistry registry,
                               PropagatedContext assemblyContext) {
        return ObservedFlux.create(source, observedMethod, registry, assemblyContext);
    }

    /**
     * Starts the observation of a subscription.
     *
     * @param actual The downstream subscriber
     * @param observedMethod The observed method
     * @param registry The registry
     * @param assemblyContext The propagated context of the assembly
     * @param <T> The element type
     * @return The subscriber
     */
    private static <T> ObservedSubscriber<T> start(CoreSubscriber<? super T> actual,
                                                   ObservedInterceptor.ObservedMethod observedMethod,
                                                   ObservationRegistry registry,
                                                   PropagatedContext assemblyContext) {
        Context actualContext = actual.currentContext();
        // the parent is the observation of the subscriber, not that of the assembly
        Observation parent = parent(actualContext);
        return new ObservedSubscriber<>(actual, actualContext, assemblyContext, parent, observedMethod.start(registry, parent));
    }

    /**
     * @param registry The registry
     * @param assemblyContext The propagated context of the assembly
     * @return Whether a subscription is passed to the source as it is: the registry is checked when the publisher is
     * subscribed, since a handler can be registered after the assembly. When it is a no-op the observation would be
     * the no-op one, which only matters to carry the propagated context of the assembly to the upstream
     */
    private static boolean passThrough(ObservationRegistry registry, PropagatedContext assemblyContext) {
        return assemblyContext.isEmpty() && registry.isNoop();
    }

    /**
     * @param context The Reactor context of the subscriber
     * @return The observation of the context, or {@code null} to use the current observation of the registry
     */
    private static @Nullable Observation parent(ContextView context) {
        Observation parent = ObservedReactorPropagation.currentObservation(context);
        if (parent == null && context.getOrDefault(OBSERVATION_CONTEXT_KEY, null) instanceof Observation observation) {
            parent = observation;
        }
        return parent;
    }

    @Override
    public void onSubscribe(Subscription s) {
        if (Operators.validate(upstream, s)) {
            upstream = s;
            actual.onSubscribe(this);
        }
    }

    @Override
    public void onNext(T t) {
        actual.onNext(t);
    }

    @Override
    public void onError(Throwable t) {
        stop(t);
        actual.onError(t);
    }

    @Override
    public void onComplete() {
        stop(null);
        actual.onComplete();
    }

    @Override
    public void request(long n) {
        Subscription s = upstream;
        if (s != null) {
            s.request(n);
        }
    }

    @Override
    public void cancel() {
        stop(null);
        Subscription s = upstream;
        if (s != null) {
            s.cancel();
        }
    }

    @Override
    public Context currentContext() {
        return context;
    }

    @Override
    public @Nullable Object scanUnsafe(Attr key) {
        if (key == Attr.PARENT) {
            return upstream;
        }
        if (key == Attr.ACTUAL) {
            return actual;
        }
        if (key == Attr.RUN_STYLE) {
            return Attr.RunStyle.SYNC;
        }
        return null;
    }

    private void stop(@Nullable Throwable error) {
        if (STOPPED_UPDATER.compareAndSet(this, 0, 1)) {
            if (error != null) {
                observation.error(ObservedInterceptor.unwrap(error));
            }
            observation.stop();
        }
    }

    private static final class ObservedMono<T> extends MonoOperator<T, T> {
        private final ObservedInterceptor.ObservedMethod observedMethod;
        private final ObservationRegistry registry;
        private final PropagatedContext assemblyContext;

        private ObservedMono(Mono<? extends T> source,
                             ObservedInterceptor.ObservedMethod observedMethod,
                             ObservationRegistry registry,
                             PropagatedContext assemblyContext) {
            super(source);
            this.observedMethod = observedMethod;
            this.registry = registry;
            this.assemblyContext = assemblyContext;
        }

        static <T> Mono<T> create(Mono<T> source,
                                  ObservedInterceptor.ObservedMethod observedMethod,
                                  ObservationRegistry registry,
                                  PropagatedContext assemblyContext) {
            return onAssembly(new ObservedMono<>(source, observedMethod, registry, assemblyContext));
        }

        @Override
        public void subscribe(CoreSubscriber<? super T> actual) {
            if (passThrough(registry, assemblyContext)) {
                source.subscribe(actual);
                return;
            }
            ObservedSubscriber<T> subscriber = start(actual, observedMethod, registry, assemblyContext);
            // subscription time work, for example a deferred supplier, runs in the scope of the observation
            try (var _ = subscriber.observation.openScope()) {
                source.subscribe(subscriber);
            }
        }
    }

    private static final class ObservedFlux<T> extends FluxOperator<T, T> {
        private final ObservedInterceptor.ObservedMethod observedMethod;
        private final ObservationRegistry registry;
        private final PropagatedContext assemblyContext;

        private ObservedFlux(Flux<? extends T> source,
                             ObservedInterceptor.ObservedMethod observedMethod,
                             ObservationRegistry registry,
                             PropagatedContext assemblyContext) {
            super(source);
            this.observedMethod = observedMethod;
            this.registry = registry;
            this.assemblyContext = assemblyContext;
        }

        static <T> Flux<T> create(Flux<T> source,
                                  ObservedInterceptor.ObservedMethod observedMethod,
                                  ObservationRegistry registry,
                                  PropagatedContext assemblyContext) {
            return onAssembly(new ObservedFlux<>(source, observedMethod, registry, assemblyContext));
        }

        @Override
        public void subscribe(CoreSubscriber<? super T> actual) {
            if (passThrough(registry, assemblyContext)) {
                source.subscribe(actual);
                return;
            }
            ObservedSubscriber<T> subscriber = start(actual, observedMethod, registry, assemblyContext);
            // subscription time work, for example a deferred supplier, runs in the scope of the observation
            try (var _ = subscriber.observation.openScope()) {
                source.subscribe(subscriber);
            }
        }
    }
}
