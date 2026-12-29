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

    private final Map<String, QueueGroup> groups = new HashMap<>();
    private @Nullable MeterRegistry registry;

    Queue<Runnable> newTaskQueue(String kind, int maxCapacity) {
        Queue<Runnable> queue = maxCapacity == Integer.MAX_VALUE
                ? PlatformDependent.<Runnable>newMpscQueue()
                : PlatformDependent.<Runnable>newMpscQueue(maxCapacity);
        return wrapTaskQueue(kind, queue);
    }

    Queue<Runnable> wrapTaskQueue(String kind, Queue<Runnable> queue) {
        MonitoredQueue monitored = new MonitoredQueue(queue);
        QueueGroup group;
        MeterRegistry current;
        GroupMetrics metrics;
        int index;
        synchronized (groups) {
            group = groups.computeIfAbsent(kind, QueueGroup::new);
            index = group.nextIndex++;
            metrics = group.metrics;
            current = registry;
            if (metrics == null) {
                group.pending.add(new PendingQueue(index, monitored));
            }
        }
        if (metrics != null) {
            monitored.bind(index, group.tag, metrics);
        } else if (current != null) {
            bindGroup(current, group);
        }
        return monitored;
    }

    /**
     * Attach meters to existing queues and bind subsequent queues as they are created.
     */
    void bindTo(MeterRegistry current) {
        List<QueueGroup> existing;
        synchronized (groups) {
            registry = current;
            existing = List.copyOf(groups.values());
        }
        for (QueueGroup group : existing) {
            bindGroup(current, group);
        }
    }

    private void bindGroup(MeterRegistry current, QueueGroup group) {
        synchronized (groups) {
            if (group.registering || group.metrics != null) {
                return;
            }
            group.registering = true;
        }
        // Meter registration can call back into wrapTaskQueue. Leave those queues pending
        // until all group meters are available, without holding the lock across callbacks.
        GroupMetrics metrics;
        List<PendingQueue> queues;
        try {
            metrics = createGroupMetrics(current, group.tag.getValue());
        } catch (RuntimeException | Error e) {
            synchronized (groups) {
                group.registering = false;
            }
            throw e;
        }
        synchronized (groups) {
            group.metrics = metrics;
            group.registering = false;
            queues = List.copyOf(group.pending);
            group.pending.clear();
        }
        for (PendingQueue pending : queues) {
            pending.queue.bind(pending.index, group.tag, metrics);
        }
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

    private static final class QueueGroup {
        private final Tag tag;
        private final List<PendingQueue> pending = new ArrayList<>();
        private int nextIndex;
        private boolean registering;
        private @Nullable GroupMetrics metrics;

        QueueGroup(String kind) {
            this.tag = Tag.of(GROUP, kind);
        }
    }

    private record PendingQueue(int index, MonitoredQueue queue) {
    }

    record GroupMetrics(MeterRegistry meterRegistry,
                        Counter taskCounter,
                        Timer globalWaitTimeTimer,
                        Timer globalExecutionTimer) {
    }
}
