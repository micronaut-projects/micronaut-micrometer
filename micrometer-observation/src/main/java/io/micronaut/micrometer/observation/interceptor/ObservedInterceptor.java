/*
 * Copyright 2017-2023 original authors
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

import io.micrometer.common.KeyValues;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.annotation.Observed;
import io.micronaut.aop.InterceptedMethod;
import io.micronaut.aop.InterceptorBean;
import io.micronaut.aop.MethodInterceptor;
import io.micronaut.aop.MethodInvocationContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.async.publisher.Publishers;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.inject.ExecutableMethod;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;

/**
 * Implements observation logic for {@link Observed} annotation using the Micrometer Observation API.
 *
 * <p>Synchronous methods are observed until they return or throw and {@link CompletionStage} methods until the
 * stage completes. Reactive methods are observed for each subscription, from subscription until the publisher
 * completes, errors or is cancelled. The observation is added to the Reactor context of the subscription.</p>
 *
 * <p>When the {@link ObservationRegistry} is a no-op (it has no handler), every observation would be the no-op
 * one, so synchronous and {@link CompletionStage} methods proceed without one. Reactive results are still wrapped:
 * a handler can be registered before the publisher is subscribed, and the propagated context of the assembly is
 * carried to the upstream. A subscription made while the registry is a no-op, of a publisher assembled outside a
 * propagated context, is passed to the publisher as it is.</p>
 */
@Internal
@Singleton
@Requires(beans = ObservationRegistry.class)
@InterceptorBean(Observed.class)
final class ObservedInterceptor implements MethodInterceptor<Object, Object> {

    private static final String DEFAULT_NAME = "method.observed";
    private static final int MAX_CACHED_METHODS = 10_000;
    private static final BiConsumer<Object, Throwable> NO_OP = (_, _) -> { };
    /**
     * Cached for the methods whose annotation contains expressions, which are evaluated for each invocation.
     */
    private static final ObservedMethod DYNAMIC = new ObservedMethod(InterceptedMethod.ResultType.SYNCHRONOUS, false, true,
        DEFAULT_NAME, DEFAULT_NAME, KeyValues.empty());

    private final ObservationRegistry observationRegistry;
    private final ConversionService conversionService;
    @SuppressWarnings("java:S3077") // copy-on-write: a published map is never mutated
    private volatile Map<ExecutableMethod<?, ?>, ObservedMethod> observedMethods = new IdentityHashMap<>();

    public ObservedInterceptor(ObservationRegistry observationRegistry, ConversionService conversionService) {
        this.observationRegistry = observationRegistry;
        this.conversionService = conversionService;
    }

    @Override
    public @Nullable Object intercept(MethodInvocationContext<Object, Object> context) {
        final ObservedMethod observedMethod = observedMethod(context);
        if (observedMethod == null) {
            return context.proceed();
        }
        if (observedMethod.resultType != InterceptedMethod.ResultType.PUBLISHER && observationRegistry.isNoop()) {
            // nothing observes (e.g. no handler): every observation would be the no-op one. A publisher is
            // observed when it is subscribed, which checks the registry again
            return proceedUnobserved(context, observedMethod);
        }
        try (var _ = PropagatedContext.getOrEmpty().propagate()) {
            return switch (observedMethod.resultType) {
                case SYNCHRONOUS -> interceptSynchronous(context, observedMethod);
                case PUBLISHER -> interceptPublisher(context, observedMethod);
                case COMPLETION_STAGE -> interceptCompletionStage(context, observedMethod);
            };
        }
    }

    /**
     * Proceeds without an observation, keeping how the observed paths behave: a {@link CompletionStage} method that
     * throws returns a failed stage, and the returned stage depends on the stage of the method, so that a caller that
     * cancels it does not cancel the stage of the method, which other callers may share.
     *
     * @param context        The invocation
     * @param observedMethod The settings of the method
     * @return The result of the method
     */
    private @Nullable Object proceedUnobserved(MethodInvocationContext<Object, Object> context, ObservedMethod observedMethod) {
        return switch (observedMethod.resultType) {
            // a publisher is always observed when it is subscribed
            case SYNCHRONOUS, PUBLISHER -> context.proceed();
            case COMPLETION_STAGE -> {
                final InterceptedMethod interceptedMethod = InterceptedMethod.of(context, conversionService);
                try {
                    yield interceptedMethod.handleResult(interceptedMethod.interceptResultAsCompletionStage().whenComplete(NO_OP));
                } catch (Exception e) {
                    yield interceptedMethod.handleException(e);
                }
            }
        };
    }

    // any failure, also an Error or an undeclared checked exception, is recorded on the observation and rethrown
    @SuppressWarnings("java:S1181")
    private @Nullable Object interceptSynchronous(MethodInvocationContext<Object, Object> context, ObservedMethod observedMethod) {
        final Observation observation = observedMethod.start(observationRegistry);
        try (var _ = observation.openScope()) {
            return context.proceed();
        } catch (Throwable e) {
            observation.error(e);
            throw e;
        } finally {
            observation.stop();
        }
    }

    private @Nullable Object interceptPublisher(MethodInvocationContext<Object, Object> context, ObservedMethod observedMethod) {
        final Object result;
        try {
            // the method only assembles the publisher, the observation starts when it is subscribed
            result = context.proceed();
        } catch (Exception e) {
            final Observation observation = observedMethod.start(observationRegistry);
            observation.error(e);
            observation.stop();
            return InterceptedMethod.of(context, conversionService).handleException(e);
        }
        final InterceptedMethod interceptedMethod = InterceptedMethod.of(context, conversionService);
        // a null result is an empty publisher, as for InterceptedMethod.interceptResultAsPublisher()
        final Publisher<?> publisher = result == null
            ? Publishers.empty()
            : Publishers.convertPublisher(conversionService, result, Publisher.class);
        // the propagated context of the assembly, which the upstream sees as Micronaut would
        // propagate it, while the parent of the observation is that of the subscriber
        final PropagatedContext assemblyContext = PropagatedContext.getOrEmpty();
        final Publisher<?> observed = observedMethod.singleResult
            ? ObservedSubscriber.observe(Mono.from(publisher), observedMethod, observationRegistry, assemblyContext)
            : ObservedSubscriber.observe(Flux.from(publisher), observedMethod, observationRegistry, assemblyContext);
        if (context.getReturnType().getType().isInstance(observed)) {
            // returned as is: the conversion of a Mono or Flux result writes the propagated context
            // of the assembly over the context of the subscriber, and with it its observation
            return observed;
        }
        return interceptedMethod.handleResult(observed);
    }

    // an Error is recorded on the started observation and rethrown
    @SuppressWarnings("java:S1181")
    private @Nullable Object interceptCompletionStage(MethodInvocationContext<Object, Object> context, ObservedMethod observedMethod) {
        final InterceptedMethod interceptedMethod = InterceptedMethod.of(context, conversionService);
        final Observation observation = observedMethod.start(observationRegistry);
        final CompletionStage<?> completionStage;
        try (var _ = observation.openScope()) {
            completionStage = interceptedMethod.interceptResultAsCompletionStage();
        } catch (Exception e) {
            observation.error(e);
            observation.stop();
            return interceptedMethod.handleException(e);
        } catch (Error e) {
            // the observation was started
            observation.error(e);
            observation.stop();
            throw e;
        }
        final StopObservation stop = new StopObservation(observation);
        // a caller that cancels the returned stage must not prevent the observation from stopping
        // when the stage of the method completes
        completionStage.whenComplete(stop);
        return interceptedMethod.handleResult(completionStage.whenComplete(stop));
    }

    private @Nullable ObservedMethod observedMethod(MethodInvocationContext<Object, Object> context) {
        final ExecutableMethod<Object, Object> method = context.getExecutableMethod();
        final ObservedMethod cached = observedMethods.get(method);
        if (cached != null) {
            // annotation values containing expressions are evaluated against each invocation
            return cached == DYNAMIC ? resolveObservedMethod(context) : cached;
        }
        final ObservedMethod resolved = resolveObservedMethod(context);
        if (resolved != null) {
            // the values evaluated for one invocation are not kept: only that the method needs evaluation
            cache(method, resolved.dynamic ? DYNAMIC : resolved);
        }
        return resolved;
    }

    private synchronized ObservedMethod cache(ExecutableMethod<?, ?> method, ObservedMethod observedMethod) {
        final Map<ExecutableMethod<?, ?>, ObservedMethod> current = observedMethods;
        final ObservedMethod existing = current.get(method);
        if (existing != null) {
            return existing;
        }
        if (current.size() < MAX_CACHED_METHODS) {
            final Map<ExecutableMethod<?, ?>, ObservedMethod> copy = new IdentityHashMap<>(current);
            copy.put(method, observedMethod);
            observedMethods = copy;
        }
        return observedMethod;
    }

    private @Nullable ObservedMethod resolveObservedMethod(MethodInvocationContext<Object, Object> context) {
        final AnnotationValue<Observed> observed = context.getAnnotation(Observed.class);
        if (observed == null) {
            return null;
        }
        final String className = context.getDeclaringType().getSimpleName();
        final String methodName = context.getMethodName();
        return new ObservedMethod(
            InterceptedMethod.of(context, conversionService).resultType(),
            context.getReturnType().isSingleResult(),
            observed.hasEvaluatedExpressions(),
            observed.stringValue("name").orElse(DEFAULT_NAME),
            observed.stringValue("contextualName").orElse(className + "#" + methodName),
            KeyValues.of("class", className, "method", methodName)
                .and(KeyValues.of(observed.stringValues("lowCardinalityKeyValues")))
        );
    }

    /**
     * @param throwable The exception
     * @return The cause of the {@link CompletionException} and {@link ExecutionException} wrappers
     */
    static Throwable unwrap(Throwable throwable) {
        Throwable t = throwable;
        while ((t instanceof CompletionException || t instanceof ExecutionException) && t.getCause() != null) {
            t = t.getCause();
        }
        return t;
    }

    /**
     * Stops an observation once, when the stage of the method or the stage returned to the caller
     * completes, whichever comes first.
     */
    private static final class StopObservation implements BiConsumer<Object, Throwable> {
        private final Observation observation;
        private final AtomicBoolean stopped = new AtomicBoolean();

        private StopObservation(Observation observation) {
            this.observation = observation;
        }

        @Override
        public void accept(@Nullable Object result, @Nullable Throwable throwable) {
            if (stopped.compareAndSet(false, true)) {
                if (throwable != null) {
                    observation.error(unwrap(throwable));
                }
                observation.stop();
            }
        }
    }

    /**
     * Settings of an observed method resolved once from its annotation.
     *
     * @param resultType The result type
     * @param singleResult Whether a reactive result emits at most one value
     * @param dynamic Whether the annotation contains expressions and has to be resolved for each invocation
     * @param name The observation name
     * @param contextualName The contextual name
     * @param lowCardinalityKeyValues The low cardinality key values
     */
    record ObservedMethod(InterceptedMethod.ResultType resultType,
                          boolean singleResult,
                          boolean dynamic,
                          String name,
                          String contextualName,
                          KeyValues lowCardinalityKeyValues) {

        /**
         * Creates and starts the observation, a child of the current observation of the registry.
         *
         * @param registry The registry
         * @return The started observation
         */
        Observation start(ObservationRegistry registry) {
            return start(registry, null);
        }

        /**
         * Creates and starts the observation.
         *
         * @param registry The registry
         * @param parent The parent observation, or {@code null} for the current observation of the registry
         * @return The started observation
         */
        Observation start(ObservationRegistry registry, @Nullable Observation parent) {
            Observation observation = Observation.createNotStarted(name, registry)
                .contextualName(contextualName)
                .lowCardinalityKeyValues(lowCardinalityKeyValues);
            if (parent != null) {
                observation.parentObservation(parent);
            }
            return observation.start();
        }
    }
}
