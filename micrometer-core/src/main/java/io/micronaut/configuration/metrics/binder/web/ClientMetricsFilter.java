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
package io.micronaut.configuration.metrics.binder.web;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import io.micronaut.configuration.metrics.annotation.RequiresMetrics;
import io.micronaut.configuration.metrics.binder.web.config.HttpClientMeterConfig;
import io.micronaut.configuration.metrics.binder.web.config.HttpMetricsConfig;
import io.micronaut.configuration.metrics.binder.web.config.HttpMetricsExclusionsConfig;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.util.SupplierUtil;
import io.micronaut.http.BasicHttpAttributes;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpResponseProvider;
import io.micronaut.http.annotation.ClientFilter;
import io.micronaut.http.annotation.RequestFilter;
import io.micronaut.http.filter.FilterContinuation;
import io.micronaut.http.filter.HttpClientFilter;
import jakarta.inject.Provider;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

import static io.micronaut.core.util.StringUtils.FALSE;

/**
 * A {@link HttpClientFilter} that produces metrics under the key {@code http.client.requests}.
 *
 * <p>An around filter: the timer of the request is recorded exactly once, when the response or
 * the failure is received (the response of an error status is taken from the
 * {@link HttpResponseProvider} failure), or when the request is cancelled. The outcome that
 * completes the returned stage is the outcome that is recorded.</p>
 *
 * @author Denis Stepanov
 * @since 5.7
 */
@ClientFilter("${micronaut.metrics.http.client.path:/**}")
@RequiresMetrics
@Requires(property = HttpMetricsConfig.ENABLED, notEquals = FALSE)
@Requires(condition = WebMetricsClientCondition.class)
@Internal
final class ClientMetricsFilter {

    private static final Logger LOG = LoggerFactory.getLogger(ClientMetricsFilter.class);
    private static final String EMBEDDED_SERVER = "embedded-server";

    // resolved lazily: the registry may depend on beans that use the HTTP client or server
    private final Supplier<MeterRegistry> meterRegistry;
    @Nullable
    private final Predicate<String> exclusions;
    private final HttpMetricsTagProvider[] tagProviders;

    /**
     * @param meterRegistryProvider the meter registry provider
     * @param exclusionsConfig      the paths not to record
     * @param tagProviders          the providers of custom tags
     */
    public ClientMetricsFilter(Provider<MeterRegistry> meterRegistryProvider,
                               HttpMetricsExclusionsConfig.Client exclusionsConfig,
                               List<HttpMetricsTagProvider> tagProviders) {
        this.meterRegistry = SupplierUtil.memoized(meterRegistryProvider::get);
        this.exclusions = HttpPathExclusions.of(exclusionsConfig.exclusions());
        this.tagProviders = WebMetricsHelper.tagProviders(tagProviders);
    }

    /**
     * Times the request.
     *
     * @param request      The request
     * @param continuation The continuation
     * @return The response stage
     */
    @RequestFilter
    CompletionStage<HttpResponse<?>> filter(HttpRequest<?> request,
                                            FilterContinuation<CompletionStage<HttpResponse<?>>> continuation) {
        Predicate<String> pathExclusions = this.exclusions;
        if (pathExclusions != null && pathExclusions.test(request.getPath())) {
            return continuation.proceed();
        }
        return new RequestMetrics(this, request).recordOnCompletion(continuation.proceed());
    }

    /**
     * The stage returned by the filter: it records the timer exactly once, when the downstream
     * completes or when it is cancelled, and then completes with the outcome of the downstream.
     * The first of the two to claim the stage decides both the recorded and the returned outcome:
     * a cancellation that comes while the response is being recorded fails.
     */
    private static final class RequestMetrics extends CompletableFuture<HttpResponse<?>>
        implements BiConsumer<HttpResponse<?>, Throwable> {

        private final ClientMetricsFilter filter;
        private final HttpRequest<?> request;
        private final long start = System.nanoTime();
        // set by the first of the downstream outcome and the cancellation
        private final AtomicBoolean claimed = new AtomicBoolean();
        @Nullable
        private CompletableFuture<HttpResponse<?>> downstream;

        RequestMetrics(ClientMetricsFilter filter, HttpRequest<?> request) {
            this.filter = filter;
            this.request = request;
        }

        CompletionStage<HttpResponse<?>> recordOnCompletion(CompletionStage<HttpResponse<?>> stage) {
            CompletableFuture<HttpResponse<?>> future = stage.toCompletableFuture();
            downstream = future;
            future.whenComplete(this);
            return this;
        }

        @Override
        public void accept(@Nullable HttpResponse<?> response, @Nullable Throwable error) {
            if (claimed.getAndSet(true)) {
                // cancelled: the cancellation was recorded
                return;
            }
            if (error == null) {
                try {
                    recordTimer(response, null);
                } finally {
                    complete(response);
                }
                return;
            }
            Throwable failure = error instanceof CompletionException completion && completion.getCause() != null
                ? completion.getCause()
                : error;
            try {
                recordTimer(responseOf(failure), failure);
            } finally {
                completeExceptionally(failure);
            }
        }

        @Override
        public boolean cancel(boolean mayInterruptIfRunning) {
            if (claimed.getAndSet(true)) {
                // completed, or completing with the outcome of the downstream
                return false;
            }
            // recorded before the caller sees the cancellation, as an outcome of the downstream
            recordTimer(null, new CancellationException());
            // cancelled before the downstream, whose cancellation hooks may fail: the stage is
            // claimed, so nothing else would complete it
            boolean cancelled = super.cancel(mayInterruptIfRunning);
            CompletableFuture<HttpResponse<?>> future = downstream;
            if (future != null) {
                try {
                    // its outcome is ignored: the stage is claimed
                    future.cancel(mayInterruptIfRunning);
                } catch (RuntimeException e) {
                    LOG.warn("Failed to cancel the client request: {}", e.getMessage(), e);
                }
            }
            return cancelled;
        }

        /**
         * @param failure The failure
         * @return The response of an {@link HttpResponseProvider} failure, or {@code null}, also if
         * the failure cannot provide it
         */
        @Nullable
        private static HttpResponse<?> responseOf(Throwable failure) {
            if (!(failure instanceof HttpResponseProvider provider)) {
                return null;
            }
            try {
                return provider.getResponse();
            } catch (RuntimeException e) {
                LOG.warn("Failed to get the response of the failure {}: {}", failure, e.getMessage(), e);
                return null;
            }
        }

        @Nullable
        private static String resolvePath(HttpRequest<?> request) {
            // only include templated paths
            return BasicHttpAttributes.getUriTemplate(request).orElse(null);
        }

        private static String resolveServiceId(HttpRequest<?> request) {
            String serviceId = BasicHttpAttributes.getServiceId(request).orElse(null);
            if (serviceId != null && !serviceId.isEmpty()) {
                return serviceId.charAt(0) == '/' ? EMBEDDED_SERVER : serviceId;
            }
            return WebMetricsHelper.NO_SERVICE_ID;
        }

        /**
         * Records the timer, called once by the outcome that claimed the stage.
         *
         * @param response The response, or {@code null}
         * @param failure  The failure, or {@code null}
         */
        private void recordTimer(@Nullable HttpResponse<?> response, @Nullable Throwable failure) {
            // the request completed: the tag providers do not add to its duration
            long duration = System.nanoTime() - start;
            try {
                HttpMetricsTagProvider[] tagProviders = filter.tagProviders;
                Tags providedTags = tagProviders.length == 0
                    ? null
                    : WebMetricsHelper.providedTags(tagProviders, request, response, failure);
                WebMetricsHelper.recordTimer(
                    filter.meterRegistry.get(),
                    HttpClientMeterConfig.REQUESTS_METRIC,
                    duration,
                    // CUSTOM for a method that is not a standard one, as on the server
                    request.getMethod().toString(),
                    resolvePath(request),
                    resolveServiceId(request),
                    true,
                    response == null ? WebMetricsHelper.NO_STATUS : response.code(),
                    failure,
                    providedTags
                );
            } catch (RuntimeException e) {
                LOG.warn("Failed to record the {} timer: {}", HttpClientMeterConfig.REQUESTS_METRIC, e.getMessage(), e);
            }
        }
    }
}
