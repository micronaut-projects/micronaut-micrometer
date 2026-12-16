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
package io.micronaut.configuration.metrics.binder.netty;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.Timer;
import io.micronaut.configuration.metrics.binder.netty.NettyQueueMetricsSupport.GroupMetrics;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.Collection;
import java.util.Iterator;
import java.util.Queue;
import java.util.Spliterator;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Stream;

import static io.micronaut.configuration.metrics.binder.netty.NettyMetrics.EXECUTION_TIME;
import static io.micronaut.configuration.metrics.binder.netty.NettyMetrics.NETTY;
import static io.micronaut.configuration.metrics.binder.netty.NettyMetrics.NUMBER;
import static io.micronaut.configuration.metrics.binder.netty.NettyMetrics.QUEUE;
import static io.micronaut.configuration.metrics.binder.netty.NettyMetrics.SIZE;
import static io.micronaut.configuration.metrics.binder.netty.NettyMetrics.WAIT_TIME;
import static io.micronaut.configuration.metrics.binder.netty.NettyMetrics.dot;
import static java.util.concurrent.TimeUnit.NANOSECONDS;

/**
 * An instrumented Queue.
 *
 * @author croudet
 * @since 2.0
 */
@Internal
@NullMarked
final class MonitoredQueue implements Queue<Runnable> {

    private final Queue<Runnable> delegate;
    // Publish all meters together to threads that may already be submitting tasks.
    private final AtomicReference<@Nullable QueueMetrics> metrics = new AtomicReference<>();

    MonitoredQueue(Queue<Runnable> queue) {
        this.delegate = queue;
    }

    void bind(int index, Tag tag, GroupMetrics group) {
        MeterRegistry meterRegistry = group.meterRegistry();
        Tags tags = Tags.of(tag).and(NUMBER, Integer.toString(index));
        Gauge.builder(dot(NETTY, QUEUE, SIZE), delegate, Queue::size)
                .tags(tags).tag(QUEUE, SIZE)
                .description("The approximate number of tasks that are queued for execution.")
                .register(meterRegistry);
        Timer waitTime = Timer.builder(dot(NETTY, QUEUE, WAIT_TIME))
                .tags(tags).tag(QUEUE, WAIT_TIME)
                .description("Wait time spent in the Queue.")
                .publishPercentileHistogram()
                .register(meterRegistry);
        Timer executionTime = Timer.builder(dot(NETTY, QUEUE, EXECUTION_TIME))
                .tags(tags).tag(QUEUE, EXECUTION_TIME)
                .description("Runnable execution time.")
                .publishPercentileHistogram()
                .register(meterRegistry);
        metrics.set(new QueueMetrics(group, waitTime, executionTime));
    }

    @Override
    public void forEach(Consumer<? super Runnable> action) {
        delegate.forEach(action);
    }

    @Override
    public boolean add(Runnable e) {
        return delegate.add(instrument(e));
    }

    @Override
    public boolean offer(Runnable e) {
        return delegate.offer(instrument(e));
    }

    private Runnable instrument(Runnable task) {
        QueueMetrics current = metrics.get();
        return current == null ? task : current.time(task);
    }

    @Override
    public int size() {
        return delegate.size();
    }

    @Override
    public boolean isEmpty() {
        return delegate.isEmpty();
    }

    @Override
    public boolean contains(@Nullable Object o) {
        return delegate.contains(o);
    }

    @Override
    public Runnable remove() {
        return delegate.remove();
    }

    @Override
    public @Nullable Runnable poll() {
        return delegate.poll();
    }

    @Override
    public Iterator<Runnable> iterator() {
        return delegate.iterator();
    }

    @Override
    public Runnable element() {
        return delegate.element();
    }

    @Override
    public @Nullable Runnable peek() {
        return delegate.peek();
    }

    @Override
    public Object[] toArray() {
        return delegate.toArray();
    }

    @Override
    public <T> T[] toArray(T[] a) {
        return delegate.toArray(a);
    }

    @Override
    public boolean remove(@Nullable Object o) {
        return delegate.remove(o);
    }

    @Override
    public boolean containsAll(Collection<?> c) {
        return delegate.containsAll(c);
    }

    @Override
    public boolean addAll(Collection<? extends Runnable> c) {
        for (Runnable r : c) {
            if (!add(r)) {
                return false;
            }
        }
        return true;
    }

    @Override
    public boolean removeAll(Collection<?> c) {
        return delegate.removeAll(c);
    }

    @Override
    public boolean removeIf(Predicate<? super Runnable> filter) {
        return delegate.removeIf(filter);
    }

    @Override
    public boolean retainAll(Collection<?> c) {
        return delegate.retainAll(c);
    }

    @Override
    public void clear() {
        delegate.clear();
    }

    @Override
    public boolean equals(@Nullable Object o) {
        return delegate.equals(o);
    }

    @Override
    public int hashCode() {
        return delegate.hashCode();
    }

    @Override
    public Spliterator<Runnable> spliterator() {
        return delegate.spliterator();
    }

    @Override
    public Stream<Runnable> stream() {
        return delegate.stream();
    }

    @Override
    public Stream<Runnable> parallelStream() {
        return delegate.parallelStream();
    }

    private record QueueMetrics(GroupMetrics group, Timer waitTime, Timer executionTime) {
        Runnable time(Runnable task) {
            group.taskCounter().increment();
            Timer.Sample idleSample = Timer.start(group.meterRegistry());
            return () -> {
                group.globalWaitTimeTimer().record(idleSample.stop(waitTime), NANOSECONDS);
                Timer.Sample executionSample = Timer.start(group.meterRegistry());
                try {
                    task.run();
                } finally {
                    group.globalExecutionTimer().record(executionSample.stop(executionTime), NANOSECONDS);
                }
            };
        }
    }
}
