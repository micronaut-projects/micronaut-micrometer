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
package io.micronaut.micrometer.benchmarks;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micronaut.context.ApplicationContext;
import io.micronaut.core.reflect.ClassUtils;
import io.micronaut.http.HttpMethod;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.micrometer.observation.http.client.ObservationClientFilter;
import io.micronaut.micrometer.observation.http.server.ObservationServerFilter;
import io.micronaut.web.router.RouteAttributes;
import io.micronaut.web.router.Router;
import io.micronaut.web.router.UriRouteMatch;

import java.time.Duration;
import java.util.Map;

/**
 * Starts the application contexts of the benchmarks and checks that each mode wires what it claims to.
 */
public final class Contexts {

    private static final String SERVER_METRICS_FILTER = "io.micronaut.configuration.metrics.binder.web.ServerMetricsFilter";
    private static final String CLIENT_METRICS_FILTER = "io.micronaut.configuration.metrics.binder.web.ClientMetricsFilter";

    private Contexts() {
    }

    /**
     * @param mode the mode
     * @return a started context (the embedded server is not started)
     */
    public static ApplicationContext start(MetricsMode mode) {
        return start(mode, Map.of());
    }

    /**
     * @param mode  the mode
     * @param extra additional properties
     * @return a started context (the embedded server is not started)
     */
    public static ApplicationContext start(MetricsMode mode, Map<String, Object> extra) {
        Map<String, Object> props = mode.properties();
        props.putAll(extra);
        ApplicationContext context = ApplicationContext.builder()
            .deduceEnvironment(false)
            .banner(false)
            .properties(props)
            .start();
        expect(context, MeterRegistry.class.getName(), mode.metricsEnabled(), mode);
        return context;
    }

    /**
     * Fails unless exactly the server filters of the mode are present.
     *
     * @param context the context
     * @param mode    the mode
     */
    public static void assertServerFilters(ApplicationContext context, MetricsMode mode) {
        expect(context, SERVER_METRICS_FILTER, mode.httpMetricsFilters(), mode);
        expect(context, ObservationServerFilter.class.getName(), mode.httpObservationFilters(), mode);
    }

    /**
     * Fails unless exactly the client filters of the mode are present.
     *
     * @param context the context
     * @param mode    the mode
     */
    public static void assertClientFilters(ApplicationContext context, MetricsMode mode) {
        expect(context, CLIENT_METRICS_FILTER, mode.httpMetricsFilters(), mode);
        expect(context, ObservationClientFilter.class.getName(), mode.httpObservationFilters(), mode);
    }

    /**
     * Fails unless the meter has been registered (or not) as expected for the mode.
     *
     * @param context the context
     * @param name    the meter name
     * @param mode    the mode
     */
    public static void assertMeter(ApplicationContext context, String name, MetricsMode mode) {
        boolean expected = mode.httpMetricsFilters() || mode.observationMeters();
        boolean present = context.findBean(MeterRegistry.class)
            .map(r -> r.find(name).meter() != null)
            .orElse(false);
        if (present != expected) {
            throw new IllegalStateException("Meter " + name + " present=" + present + " for " + mode);
        }
    }

    /**
     * Runs the call and fails unless it increased the count of the timers named {@code name} exactly when the mode
     * records them. Unlike {@link #assertMeter}, this tells apart several callers recording the same meter.
     *
     * @param context the context
     * @param name    the timer name
     * @param mode    the mode
     * @param call    the call to check
     */
    public static void assertRecorded(ApplicationContext context, String name, MetricsMode mode, Runnable call) {
        long before = timerCount(context, name);
        call.run();
        long after = timerCount(context, name);
        boolean expected = mode.httpMetricsFilters() || mode.observationMeters();
        if ((after > before) != expected) {
            throw new IllegalStateException("Timer " + name + " count went from " + before + " to " + after + " for " + mode);
        }
    }

    /**
     * Fails unless the timers named {@code name} with the tag {@code tagKey=tagValue} are recorded exactly when
     * the mode records them. In a recording mode, waits up to {@code timeout} for a positive count, since the server
     * can record the request after the client received the response. This tells apart the routes that record the
     * same meter.
     *
     * @param context  the context
     * @param name     the timer name
     * @param mode     the mode
     * @param tagKey   the key of the tag
     * @param tagValue the value of the tag
     * @param timeout  how long to wait for the timer to be recorded
     * @throws InterruptedException if interrupted while waiting
     */
    public static void awaitRecorded(ApplicationContext context,
                                     String name,
                                     MetricsMode mode,
                                     String tagKey,
                                     String tagValue,
                                     Duration timeout) throws InterruptedException {
        boolean expected = mode.httpMetricsFilters() || mode.observationMeters();
        long deadline = System.nanoTime() + timeout.toNanos();
        long count = timerCount(context, name, tagKey, tagValue);
        while (expected && count == 0 && System.nanoTime() - deadline < 0) {
            Thread.sleep(10);
            count = timerCount(context, name, tagKey, tagValue);
        }
        if ((count > 0) != expected) {
            throw new IllegalStateException("Timer " + name + " with " + tagKey + "=" + tagValue + " has count "
                + count + " for " + mode);
        }
    }

    private static long timerCount(ApplicationContext context, String name, String tagKey, String tagValue) {
        return context.findBean(MeterRegistry.class)
            .map(r -> r.find(name).tag(tagKey, tagValue).timers().stream().mapToLong(Timer::count).sum())
            .orElse(0L);
    }

    private static long timerCount(ApplicationContext context, String name) {
        return context.findBean(MeterRegistry.class)
            .map(r -> r.find(name).timers().stream().mapToLong(Timer::count).sum())
            .orElse(0L);
    }

    /**
     * A request outside of the server, with the route match and route info attributes set as the server
     * sets them before the filters run.
     *
     * @param context the context (with {@link BenchController})
     * @param path    the request path
     * @return the request
     */
    @SuppressWarnings("unchecked")
    public static MutableHttpRequest<?> routedRequest(ApplicationContext context, String path) {
        MutableHttpRequest<?> request = HttpRequest.GET(path);
        UriRouteMatch<Object, Object> match = context.getBean(Router.class)
            .find(HttpMethod.GET, path, request)
            .findFirst()
            .map(m -> (UriRouteMatch<Object, Object>) m)
            .orElseThrow(() -> new IllegalStateException("No route for " + path));
        RouteAttributes.setRouteMatch(request, match);
        RouteAttributes.setRouteInfo(request, match.getRouteInfo());
        return request;
    }

    private static void expect(ApplicationContext context, String className, boolean expected, MetricsMode mode) {
        Class<?> type = ClassUtils.forName(className, Contexts.class.getClassLoader())
            .orElseThrow(() -> new IllegalStateException("Missing class " + className));
        boolean present = context.containsBean(type);
        if (present != expected) {
            throw new IllegalStateException("Unexpected presence " + present + " of " + className + " for " + mode);
        }
    }
}
