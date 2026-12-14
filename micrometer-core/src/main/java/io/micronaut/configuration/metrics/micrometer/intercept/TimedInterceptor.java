/*
 * Copyright 2017-2019 original authors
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
package io.micronaut.configuration.metrics.micrometer.intercept;

import io.micrometer.core.annotation.Timed;
import io.micrometer.core.annotation.TimedSet;
import io.micrometer.core.aop.MeterTag;
import io.micrometer.core.aop.TimedAspect;
import io.micrometer.core.instrument.Clock;
import io.micrometer.core.instrument.LongTaskTimer;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.Timer;
import io.micronaut.aop.InterceptPhase;
import io.micronaut.aop.InterceptedMethod;
import io.micronaut.aop.InterceptorBean;
import io.micronaut.aop.MethodInterceptor;
import io.micronaut.aop.MethodInvocationContext;
import io.micronaut.configuration.metrics.aggregator.AbstractMethodTagger;
import io.micronaut.configuration.metrics.annotation.MetricOptions;
import io.micronaut.configuration.metrics.annotation.RequiresMetrics;
import io.micronaut.configuration.metrics.util.MetricOptionsUtil;
import io.micronaut.context.BeanContext;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.annotation.TypeHint;
import io.micronaut.core.async.publisher.Publishers;
import io.micronaut.core.convert.ConversionService;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.HdrHistogram.ConcurrentHistogram;
import org.HdrHistogram.Histogram;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.CoreSubscriber;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;
import java.util.function.BiConsumer;

import static io.micronaut.core.annotation.AnnotationMetadata.VALUE_MEMBER;

/**
 * Implements support for {@link io.micrometer.core.annotation.Timed} as AOP advice.
 *
 * <p>Synchronous methods are timed from invocation until they return or throw. {@link CompletionStage} methods
 * (including Kotlin suspend functions) are timed until the stage completes. Reactive methods are timed from
 * subscription until the publisher completes, errors or is cancelled, which is recorded with the
 * {@code CancellationException} exception tag. With {@code longTask = true} a {@link LongTaskTimer} is used instead
 * of a {@link Timer}.</p>
 *
 * @author graemerocher
 * @since 1.1.0
 */
@Singleton
@RequiresMetrics
@TypeHint(value = {Histogram.class, ConcurrentHistogram.class})
@InterceptorBean(Timed.class)
public class TimedInterceptor implements MethodInterceptor<Object, Object> {

    /**
     * Default metric name.
     *
     * @since 1.1.0
     */
    public static final String DEFAULT_METRIC_NAME = TimedAspect.DEFAULT_METRIC_NAME;

    /**
     * Tag key for an exception.
     *
     * @since 1.1.0
     */
    public static final String EXCEPTION_TAG = TimedAspect.EXCEPTION_TAG;

    private static final Logger LOGGER = LoggerFactory.getLogger(TimedInterceptor.class);
    private static final TimerSettings[] NO_TIMERS = new TimerSettings[0];

    private final MeterRegistry meterRegistry;
    private final ConversionService conversionService;
    private final List<AbstractMethodTagger> methodTaggers;
    private final Clock clock;
    private final @Nullable BeanContext beanContext;
    private final MethodMetricsCache<TimedMethod> timedMethods = new MethodMetricsCache<>();

    /**
     * @param meterRegistry The meter registry
     * @param conversionService The conversion service
     * @param methodTaggers Additional tag builders
     * @param beanContext The bean context used to look up the resolvers of {@link MeterTag} annotations
     * @since 6.2.0
     */
    @Inject
    protected TimedInterceptor(MeterRegistry meterRegistry,
                               ConversionService conversionService,
                               List<AbstractMethodTagger> methodTaggers,
                               BeanContext beanContext) {
        this.meterRegistry = meterRegistry;
        this.conversionService = conversionService;
        this.methodTaggers = Objects.requireNonNullElse(methodTaggers, Collections.emptyList());
        this.clock = meterRegistry.config().clock();
        this.beanContext = beanContext;
    }

    /**
     * @param meterRegistry The meter registry
     * @param conversionService The conversion service
     * @param methodTaggers Additional tag builders
     * @deprecated Use {@link #TimedInterceptor(MeterRegistry, ConversionService, List, BeanContext)} instead. Without
     * the bean context, a {@link MeterTag#resolver()} must be annotated with
     * {@link io.micronaut.core.annotation.Introspected} and have a public no-argument constructor, it is instantiated
     * from its generated introspection and never by reflection, otherwise its tag value is empty.
     * {@link MeterTag#expression()} only supports {@code #{...}} expressions.
     */
    @Deprecated(since = "6.2.0", forRemoval = true)
    protected TimedInterceptor(MeterRegistry meterRegistry, ConversionService conversionService, List<AbstractMethodTagger> methodTaggers) {
        this.meterRegistry = meterRegistry;
        this.conversionService = conversionService;
        this.methodTaggers = Objects.requireNonNullElse(methodTaggers, Collections.emptyList());
        this.clock = meterRegistry.config().clock();
        this.beanContext = null;
    }

    @Override
    public int getOrder() {
        return InterceptPhase.TRACE.getPosition();
    }

    @Override
    public @Nullable Object intercept(MethodInvocationContext<Object, Object> context) {
        final TimedMethod timedMethod;
        try {
            timedMethod = timedMethod(context);
        } catch (RuntimeException e) {
            // a failing annotation value, such as an expression, must not prevent the method from running
            LOGGER.error("Error resolving the @Timed settings of method {}", context.getExecutableMethod(), e);
            return context.proceed();
        }
        if (timedMethod == null || timedMethod.timers.length == 0) {
            return context.proceed();
        }
        return switch (timedMethod.resultType) {
            case SYNCHRONOUS -> interceptSynchronous(context, timedMethod);
            case PUBLISHER -> interceptPublisher(context, timedMethod);
            case COMPLETION_STAGE -> interceptCompletionStage(context, timedMethod);
        };
    }

    // a failure, also an Error, is recorded and then rethrown or returned as the failed result
    @SuppressWarnings("java:S1181")
    private @Nullable Object interceptSynchronous(MethodInvocationContext<Object, Object> context, TimedMethod timedMethod) {
        final long start = clock.monotonicTime();
        final LongTaskTimer.@Nullable Sample[] longTasks = startLongTasks(context, timedMethod);
        String exception = MethodMetricsSupport.NONE;
        Object result = null;
        try {
            result = context.proceed();
            return result;
        } catch (Throwable e) {
            exception = MethodMetricsSupport.exceptionTag(e);
            throw e;
        } finally {
            stop(context, timedMethod, start, longTasks, exception, result);
        }
    }

    // a failure, also an Error, is recorded and then rethrown or returned as the failed result
    @SuppressWarnings("java:S1181")
    private @Nullable Object interceptPublisher(MethodInvocationContext<Object, Object> context, TimedMethod timedMethod) {
        final long start = clock.monotonicTime();
        final Object result;
        try {
            result = context.proceed();
        } catch (Exception e) {
            // nothing was subscribed, so record the synchronous failure of the method itself
            stop(context, timedMethod, start, null, MethodMetricsSupport.exceptionTag(e), null);
            return InterceptedMethod.of(context, conversionService).handleException(e);
        } catch (Error e) {
            // recorded as for an exception, and rethrown unchanged
            stop(context, timedMethod, start, null, MethodMetricsSupport.exceptionTag(e), null);
            throw e;
        }
        if (result == null) {
            return null;
        }
        final TimedInvocation invocation = new TimedInvocation(context, timedMethod);
        final Publisher<?> publisher = Publishers.convertPublisher(conversionService, result, Publisher.class);
        final Publisher<?> instrumented = timedMethod.singleResult
            ? InstrumentedSubscriber.instrument(Mono.from(publisher), invocation)
            : InstrumentedSubscriber.instrument(Flux.from(publisher), invocation);
        return Publishers.convertPublisher(conversionService, instrumented, context.getReturnType().getType());
    }

    // a failure, also an Error, is recorded and then rethrown or returned as the failed result
    @SuppressWarnings("java:S1181")
    private @Nullable Object interceptCompletionStage(MethodInvocationContext<Object, Object> context, TimedMethod timedMethod) {
        final InterceptedMethod interceptedMethod = InterceptedMethod.of(context, conversionService);
        final TimedInvocation invocation = new TimedInvocation(context, timedMethod);
        invocation.start();
        try {
            final CompletionStage<?> completionStage = interceptedMethod.interceptResultAsCompletionStage();
            // the stage that finishes the invocation is not returned: cancelling the returned stage does not
            // cancel it, and the caller sees the result only once the timer is recorded
            final CompletionStage<?> finished = completionStage.whenComplete(invocation);
            return interceptedMethod.handleResult(finished.thenApply(value -> value));
        } catch (Exception e) {
            invocation.finish(MethodMetricsSupport.exceptionTag(e), null);
            return interceptedMethod.handleException(e);
        } catch (Error e) {
            // the long task sample was started
            invocation.finish(MethodMetricsSupport.exceptionTag(e), null);
            throw e;
        }
    }

    /**
     * @param context The invocation context
     * @return The settings of the invocation, or {@code null} if the {@link MetricOptions#condition()} is false,
     * which is evaluated before the other annotation values
     */
    private @Nullable TimedMethod timedMethod(MethodInvocationContext<Object, Object> context) {
        final TimedMethod cached = timedMethods.get(context.getExecutableMethod());
        if (cached != null) {
            if (cached.hasCondition && !MetricOptionsUtil.evaluateCondition(context)) {
                return null;
            }
            // annotation values containing expressions are evaluated against each invocation
            return cached.dynamic ? resolveTimedMethod(context, cached) : cached;
        }
        if (context.getAnnotationMetadata().isPresent(MetricOptions.class, MetricOptions.MEMBER_CONDITION)
            && !MetricOptionsUtil.evaluateCondition(context)) {
            // resolved and cached by the first invocation that is enabled
            return null;
        }
        final TimedMethod resolved = resolveTimedMethod(context, null);
        // a concurrent first invocation may have cached its own settings: the evaluated values are
        // those of this invocation
        timedMethods.put(context.getExecutableMethod(), resolved);
        return resolved;
    }

    private TimedMethod resolveTimedMethod(MethodInvocationContext<Object, Object> context, @Nullable TimedMethod cached) {
        final AnnotationMetadata metadata = context.getAnnotationMetadata();
        final AnnotationValue<TimedSet> timedSet = metadata.getAnnotation(TimedSet.class);
        final List<AnnotationValue<Timed>> timedAnnotations = timedSet != null
            ? timedSet.getAnnotations(VALUE_MEMBER, Timed.class)
            : Collections.emptyList();
        final AbstractMethodTagger[] taggers = MethodMetricsSupport.resolveTaggers(methodTaggers, metadata);
        final MeterTagPlan meterTags = cached != null ? cached.meterTags : MeterTagPlan.of(context, beanContext);
        // a tagger or @MeterTag adds tags to each invocation, so the tags cannot be resolved in advance
        final boolean staticTags = taggers.length == 0 && meterTags == null;
        final List<TimerSettings> timers = new ArrayList<>(timedAnnotations.size());
        boolean dynamic = false;
        boolean hasLongTask = false;
        for (AnnotationValue<Timed> timed : timedAnnotations) {
            // resolved again by the next invocation, even if its expressions fail now
            dynamic |= timed.hasEvaluatedExpressions();
            final TimerSettings timer;
            try {
                timer = timerSettings(timed, staticTags);
            } catch (RuntimeException e) {
                // a failing annotation value, such as an expression, leaves out its timer only
                LOGGER.error("Error resolving the @Timed settings {} of method {}", timed, context.getExecutableMethod(), e);
                continue;
            }
            timers.add(timer);
            hasLongTask |= timer.longTask;
        }
        return new TimedMethod(
            InterceptedMethod.of(context, conversionService).resultType(),
            context.getReturnType().isSingleResult(),
            metadata.isPresent(MetricOptions.class, MetricOptions.MEMBER_CONDITION),
            dynamic,
            hasLongTask,
            timers.isEmpty() ? NO_TIMERS : timers.toArray(NO_TIMERS),
            taggers,
            meterTags
        );
    }

    /**
     * @param timed      The annotation
     * @param staticTags Whether the method has no tagger and no {@code @MeterTag}, so the tags of a
     *                   successful invocation can be resolved in advance
     * @return The settings
     */
    private static TimerSettings timerSettings(AnnotationValue<Timed> timed, boolean staticTags) {
        final String[] extraTags = timed.stringValues("extraTags");
        final Tags parsedExtraTags = MethodMetricsSupport.parseTags(extraTags);
        final boolean longTask = timed.isTrue("longTask");
        return new TimerSettings(
            timed.stringValue().orElse(DEFAULT_METRIC_NAME),
            timed.stringValue("description").orElse(null),
            extraTags,
            parsedExtraTags,
            // only a regular timer records the tags of a successful invocation
            parsedExtraTags != null && staticTags && !longTask
                ? parsedExtraTags.and(EXCEPTION_TAG, MethodMetricsSupport.NONE)
                : null,
            timed.doubleValues("percentiles"),
            timed.isTrue("histogram"),
            longTask
        );
    }

    private LongTaskTimer.@Nullable Sample @Nullable [] startLongTasks(MethodInvocationContext<Object, Object> context, TimedMethod timedMethod) {
        if (!timedMethod.hasLongTask) {
            return null;
        }
        final TimerSettings[] timers = timedMethod.timers;
        final LongTaskTimer.@Nullable Sample[] samples = new LongTaskTimer.Sample[timers.length];
        for (int i = 0; i < timers.length; i++) {
            final TimerSettings timer = timers[i];
            if (timer.longTask) {
                try {
                    final LongTaskTimer.Builder builder = LongTaskTimer.builder(timer.name)
                        .description(timer.description)
                        .publishPercentileHistogram(timer.histogram)
                        .tags(MethodMetricsSupport.taggerTags(timedMethod.taggers, context));
                    if (timer.parsedExtraTags != null) {
                        builder.tags(timer.parsedExtraTags);
                    } else {
                        builder.tags(timer.extraTags);
                    }
                    if (timedMethod.meterTags != null) {
                        // the result is not known yet, only the parameter tags apply
                        builder.tags(timedMethod.meterTags.parameterTags(context));
                    }
                    samples[i] = builder.register(meterRegistry).start();
                } catch (Exception e) {
                    LOGGER.error("Error registering long task timer in the registry", e);
                }
            }
        }
        return samples;
    }

    private void stop(MethodInvocationContext<Object, Object> context,
                      TimedMethod timedMethod,
                      long start,
                      LongTaskTimer.@Nullable Sample @Nullable [] longTasks,
                      String exception,
                      @Nullable Object result) {
        final long duration = clock.monotonicTime() - start;
        final TimerSettings[] timers = timedMethod.timers;
        List<Tag> meterTags = null;
        for (int i = 0; i < timers.length; i++) {
            final TimerSettings timer = timers[i];
            if (timer.longTask) {
                final LongTaskTimer.Sample sample = longTasks != null ? longTasks[i] : null;
                if (sample != null) {
                    sample.stop();
                }
            } else {
                if (meterTags == null && timedMethod.meterTags != null) {
                    meterTags = meterTags(context, timedMethod.meterTags, result, isResultAvailable(timedMethod, exception));
                }
                recordTimer(context, timedMethod, timer, duration, exception, meterTags);
            }
        }
    }

    private static boolean isResultAvailable(TimedMethod timedMethod, String exception) {
        // a failed or cancelled invocation, or a publisher that can emit several values, has no result
        return MethodMetricsSupport.NONE.equals(exception)
            && (timedMethod.resultType != InterceptedMethod.ResultType.PUBLISHER || timedMethod.singleResult);
    }

    private void recordTimer(MethodInvocationContext<Object, Object> context,
                             TimedMethod timedMethod,
                             TimerSettings timer,
                             long duration,
                             String exception,
                             @Nullable List<Tag> meterTags) {
        try {
            final Timer.Builder builder = Timer.builder(timer.name)
                .description(timer.description);
            if (timer.successTags != null && MethodMetricsSupport.NONE.equals(exception)) {
                // the common case: the tags are known in advance, no need to merge them for each invocation
                builder.tags(timer.successTags);
            } else {
                builder.tags(MethodMetricsSupport.taggerTags(timedMethod.taggers, context));
                if (timer.parsedExtraTags != null) {
                    builder.tags(timer.parsedExtraTags);
                } else {
                    builder.tags(timer.extraTags);
                }
                if (meterTags != null) {
                    builder.tags(meterTags);
                }
                builder.tags(EXCEPTION_TAG, exception);
            }
            builder.publishPercentileHistogram(timer.histogram)
                .publishPercentiles(timer.percentiles)
                .register(meterRegistry)
                .record(duration, TimeUnit.NANOSECONDS);
        } catch (Exception e) {
            LOGGER.error("Error registering timer in the registry", e);
        }
    }

    private static List<Tag> meterTags(MethodInvocationContext<Object, Object> context,
                                       MeterTagPlan plan,
                                       @Nullable Object result,
                                       boolean resultAvailable) {
        try {
            return plan.tags(context, result, resultAvailable);
        } catch (Exception e) {
            LOGGER.error("Error resolving the @MeterTag values", e);
            return Collections.emptyList();
        }
    }

    /**
     * Settings of a {@link Timed} annotation.
     *
     * @param name The metric name
     * @param description The description
     * @param extraTags The extra tags as declared
     * @param parsedExtraTags The parsed extra tags or {@code null} if they are invalid
     * @param successTags The parsed extra tags and the {@code exception=none} tag, i.e. all the tags of a
     *                    successful invocation of a method without tagger or {@code @MeterTag}, or {@code null}
     *                    if the extra tags are invalid, the method has a tagger or {@code @MeterTag}, or the
     *                    timer is a long task timer, which do not use them
     * @param percentiles The percentiles
     * @param histogram Whether to publish a histogram
     * @param longTask Whether to use a long task timer
     */
    @SuppressWarnings("java:S6218") // never compared, the method cache looks entries up by method identity
    private record TimerSettings(String name,
                                 @Nullable String description,
                                 String[] extraTags,
                                 @Nullable Tags parsedExtraTags,
                                 @Nullable Tags successTags,
                                 double[] percentiles,
                                 boolean histogram,
                                 boolean longTask) {
    }

    /**
     * Settings of a timed method resolved once from its annotations.
     *
     * @param resultType The result type
     * @param singleResult Whether a reactive result emits at most one value
     * @param hasCondition Whether a {@link MetricOptions#condition()} has to be evaluated for each invocation
     * @param dynamic Whether the annotations contain expressions and have to be resolved for each invocation
     * @param hasLongTask Whether any of the timers is a long task timer
     * @param timers The timers
     * @param taggers The taggers that apply to the method
     * @param meterTags The {@link MeterTag} annotations, or {@code null} if the method has none
     */
    @SuppressWarnings("java:S6218") // never compared, the method cache looks entries up by method identity
    private record TimedMethod(InterceptedMethod.ResultType resultType,
                               boolean singleResult,
                               boolean hasCondition,
                               boolean dynamic,
                               boolean hasLongTask,
                               TimerSettings[] timers,
                               AbstractMethodTagger[] taggers,
                               @Nullable MeterTagPlan meterTags) {
    }

    /**
     * State of an asynchronous invocation, finished exactly once.
     */
    private final class TimedInvocation implements BiConsumer<Object, Throwable>, InstrumentedSubscriber.Factory {

        private static final AtomicIntegerFieldUpdater<TimedInvocation> FINISHED_UPDATER =
            AtomicIntegerFieldUpdater.newUpdater(TimedInvocation.class, "finished");

        private final MethodInvocationContext<Object, Object> context;
        private final TimedMethod timedMethod;
        private long start;
        private LongTaskTimer.@Nullable Sample @Nullable [] longTasks;
        @SuppressWarnings("java:S1068") // accessed through FINISHED_UPDATER
        private volatile int finished;

        TimedInvocation(MethodInvocationContext<Object, Object> context, TimedMethod timedMethod) {
            this.context = context;
            this.timedMethod = timedMethod;
        }

        void start() {
            start = clock.monotonicTime();
            longTasks = startLongTasks(context, timedMethod);
        }

        void finish(String exception, @Nullable Object result) {
            if (FINISHED_UPDATER.compareAndSet(this, 0, 1)) {
                stop(context, timedMethod, start, longTasks, exception, result);
            }
        }

        @Override
        public void accept(@Nullable Object result, @Nullable Throwable throwable) {
            finish(throwable == null ? MethodMetricsSupport.NONE : MethodMetricsSupport.asyncExceptionTag(throwable), result);
        }

        @Override
        public <T> InstrumentedSubscriber<T> create(CoreSubscriber<? super T> actual, boolean singleResult) {
            return new TimedSubscriber<>(actual, singleResult, context, timedMethod);
        }
    }

    /**
     * Times a single subscription.
     *
     * @param <T> The element type
     */
    private final class TimedSubscriber<T> extends InstrumentedSubscriber<T> {

        private final MethodInvocationContext<Object, Object> context;
        private final TimedMethod timedMethod;
        private long start;
        private LongTaskTimer.@Nullable Sample @Nullable [] longTasks;

        TimedSubscriber(CoreSubscriber<? super T> actual,
                        boolean singleResult,
                        MethodInvocationContext<Object, Object> context,
                        TimedMethod timedMethod) {
            super(actual, singleResult);
            this.context = context;
            this.timedMethod = timedMethod;
        }

        @Override
        protected void onStart() {
            start = clock.monotonicTime();
            longTasks = startLongTasks(context, timedMethod);
        }

        @Override
        protected void onFinish(@Nullable Object value, @Nullable Throwable error, boolean cancelled) {
            final String exception;
            if (error != null) {
                exception = MethodMetricsSupport.asyncExceptionTag(error);
            } else if (cancelled) {
                exception = MethodMetricsSupport.CANCELLED;
            } else {
                exception = MethodMetricsSupport.NONE;
            }
            stop(context, timedMethod, start, longTasks, exception, value);
        }
    }
}
