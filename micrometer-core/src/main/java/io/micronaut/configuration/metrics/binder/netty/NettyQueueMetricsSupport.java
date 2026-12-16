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
package io.micronaut.configuration.metrics.binder.netty;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.Timer;
import io.micronaut.context.annotation.BootstrapContextCompatible;
import io.micronaut.core.annotation.Internal;
import io.netty.util.internal.PlatformDependent;
import jakarta.inject.Singleton;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import static io.micronaut.configuration.metrics.binder.netty.NettyMetrics.COUNT;
import static io.micronaut.configuration.metrics.binder.netty.NettyMetrics.ELEMENT;
import static io.micronaut.configuration.metrics.binder.netty.NettyMetrics.EXECUTION_TIME;
import static io.micronaut.configuration.metrics.binder.netty.NettyMetrics.GLOBAL;
import static io.micronaut.configuration.metrics.binder.netty.NettyMetrics.GROUP;
import static io.micronaut.configuration.metrics.binder.netty.NettyMetrics.NETTY;
import static io.micronaut.configuration.metrics.binder.netty.NettyMetrics.PARENT;
import static io.micronaut.configuration.metrics.binder.netty.NettyMetrics.QUEUE;
import static io.micronaut.configuration.metrics.binder.netty.NettyMetrics.WAIT_TIME;
import static io.micronaut.configuration.metrics.binder.netty.NettyMetrics.WORKER;
import static io.micronaut.configuration.metrics.binder.netty.NettyMetrics.dot;

/**
 * Shared metrics registration and queue wrapping support for Netty task queues.
 *
 * @author nmikic
 * @since 5.0
 */
@Singleton
@BootstrapContextCompatible
@Internal
@NullMarked
final class NettyQueueMetricsSupport {

    private final ConcurrentMap<String, GroupMetrics> groupMetrics = new ConcurrentHashMap<>();
    private final Map<String, Integer> groupCounters = new HashMap<>();
    private final List<PendingQueue> pendingQueues = new ArrayList<>();
    private @Nullable MeterRegistry registry;

    Queue<Runnable> newTaskQueue(String kind, int maxCapacity) {
        Queue<Runnable> queue = maxCapacity == Integer.MAX_VALUE
                ? PlatformDependent.<Runnable>newMpscQueue()
                : PlatformDependent.<Runnable>newMpscQueue(maxCapacity);
        return wrapTaskQueue(kind, queue);
    }

    Queue<Runnable> wrapTaskQueue(String kind, Queue<Runnable> queue) {
        MonitoredQueue monitored = new MonitoredQueue(queue);
        MeterRegistry current;
        int index;
        synchronized (pendingQueues) {
            index = groupCounters.merge(kind, 1, Integer::sum) - 1;
            current = registry;
            if (current == null) {
                pendingQueues.add(new PendingQueue(kind, index, monitored));
                return monitored;
            }
        }
        bind(current, kind, index, monitored);
        return monitored;
    }

    /**
     * Attach meters to existing queues and bind subsequent queues as they are created.
     * Register meters outside the lock so registry callbacks can create other queues.
     */
    void bindTo(MeterRegistry current) {
        List<PendingQueue> queues;
        synchronized (pendingQueues) {
            registry = current;
            queues = List.copyOf(pendingQueues);
            pendingQueues.clear();
        }
        for (PendingQueue pending : queues) {
            bind(current, pending.kind, pending.index, pending.queue);
        }
    }

    private void bind(MeterRegistry current, String kind, int index, MonitoredQueue queue) {
        GroupMetrics metrics = groupMetrics.computeIfAbsent(kind, name -> createGroupMetrics(current, name));
        queue.bind(index, Tag.of(GROUP, kind), metrics);
    }

    private static GroupMetrics createGroupMetrics(MeterRegistry registry, String kind) {
        Counter taskCounter = Counter.builder(dot(NETTY, QUEUE, GLOBAL, ELEMENT, COUNT))
                .tag(GROUP, kind)
                .register(registry);
        Timer waitTimeTimer = Timer.builder(dot(NETTY, QUEUE, GLOBAL, WAIT_TIME))
                .description(waitTimeDescription(kind))
                .tag(GROUP, kind)
                .publishPercentileHistogram()
                .register(registry);
        Timer executionTimer = Timer.builder(dot(NETTY, QUEUE, GLOBAL, EXECUTION_TIME))
                .description(executionTimeDescription(kind))
                .tag(GROUP, kind)
                .publishPercentileHistogram()
                .register(registry);
        return new GroupMetrics(registry, taskCounter, waitTimeTimer, executionTimer);
    }

    private static String waitTimeDescription(String kind) {
        if (PARENT.equals(kind)) {
            return "Global wait time spent in the parent queues.";
        }
        if (WORKER.equals(kind)) {
            return "Global wait time spent in the worker queues.";
        }
        return "Global wait time spent in the event loop queues.";
    }

    private static String executionTimeDescription(String kind) {
        if (PARENT.equals(kind)) {
            return "Global runnable execution time for the parent queues.";
        }
        if (WORKER.equals(kind)) {
            return "Global runnable execution time for the worker queues.";
        }
        return "Global runnable execution time for the event loop queues.";
    }

    private record PendingQueue(String kind, int index, MonitoredQueue queue) {
    }

    record GroupMetrics(MeterRegistry meterRegistry,
                        Counter taskCounter,
                        Timer globalWaitTimeTimer,
                        Timer globalExecutionTimer) {
    }
}
